package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Check;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * AutoMod: one suspicion score per player (0-100%) instead of separate per-check ladders, and staged actions on it.
 * <p>
 * The score adds up every check's violation level relative to its escalated threshold, weighted by how reliable
 * that category is ({@code automod.weights}), and grows when several categories agree. A player caught by the
 * AuraBot test gets {@code automod.aurabot-bonus} on top. Because violation levels decay, the score falls again
 * when the player stops flagging. Actions ({@code automod.actions}, e.g. "40:mitigate", "60:bot-test", "75:kick",
 * "90:ban 3d") fire once when the score climbs past them and re-arm after it drops well below.
 * <p>
 * Safety rails for automatic bans: at least {@code automod.ban-min-checks} different checks must be involved (or
 * the AuraBot test must have caught them), the server must have {@code detection.min-tps-for-punishment} TPS, and the
 * player's ping must be under {@code detection.max-ping-for-punishment}. When a rail blocks a ban, staff are told and
 * the action falls back to a kick. Experimental and silent checks do not count. Main thread only.
 */
public final class AutoMod {

    public static final class Action {
        final double threshold;
        final String type;      // mitigate, bot-test, kick, ban, command
        final String argument;  // ban duration, or the command
        final String raw;

        Action(double threshold, String type, String argument, String raw) {
            this.threshold = threshold;
            this.type = type;
            this.argument = argument;
            this.raw = raw;
        }
    }

    private static final class State {
        double score;
        final Set<String> fired = new HashSet<String>();
    }

    private final Wasabi plugin;
    private final Map<UUID, State> states = new HashMap<UUID, State>();

    public AutoMod(Wasabi plugin) {
        this.plugin = plugin;
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    public boolean enabled() {
        return cfg().bool("automod.enabled", true);
    }

    /** The current suspicion score in percent (0-100). */
    public double score(PlayerData d) {
        Map<String, Double> vls = plugin.getDetection().violationsOf(d);
        double sum = 0;
        Set<String> categories = new HashSet<String>();
        for (Map.Entry<String, Double> e : vls.entrySet()) {
            Check c = plugin.getDetection().getCheck(e.getKey());
            if (c == null) continue;
            CheckSettings s = c.getSettings();
            if (s.experimental || s.silent || !s.enabled) continue;
            double ratio = Math.min(1.5, e.getValue() / Math.max(1.0, s.escalatedThreshold));
            double w = cfg().num("automod.weights." + c.getCategory().name().toLowerCase(Locale.ROOT), defaultWeight(c));
            sum += ratio * w;
            if (ratio >= 0.5) categories.add(c.getCategory().name());
        }
        double mult = 1.0 + Math.max(0, categories.size() - 1) * cfg().num("automod.agreement-bonus", 0.25);
        double score = sum * mult;
        if (auraBotCaught(d)) score += cfg().num("automod.aurabot-bonus", 40);
        return Math.max(0, Math.min(100, score));
    }

    private static double defaultWeight(Check c) {
        switch (c.getCategory()) {
            case COMBAT: return 35;
            case MOVEMENT: return 30;
            case PACKET: return 25;
            case WORLD: return 20;
            case INVENTORY: return 15;
            case AUTOMATION: return 10;
            case PROTECTION: return 10;
            default: return 0;
        }
    }

    private boolean auraBotCaught(PlayerData d) {
        Check c = plugin.getDetection().getCheck("AuraBot");
        if (c == null) return false;
        Double vl = plugin.getDetection().violationsOf(d).get("AuraBot");
        return vl != null && vl >= Math.max(1.0, c.getSettings().alertThreshold);
    }

    /** Checks with a meaningful VL (at least half their alert threshold). */
    private int involvedChecks(PlayerData d) {
        int n = 0;
        for (Map.Entry<String, Double> e : plugin.getDetection().violationsOf(d).entrySet()) {
            Check c = plugin.getDetection().getCheck(e.getKey());
            if (c == null || c.getSettings().experimental || c.getSettings().silent) continue;
            if (e.getValue() >= c.getSettings().alertThreshold * 0.5) n++;
        }
        return n;
    }

    public double cachedScore(UUID id) {
        State s = states.get(id);
        return s == null ? 0 : s.score;
    }

    public List<Action> actions() {
        List<Action> out = new ArrayList<Action>();
        for (String raw : cfg().list("automod.actions")) {
            String[] p = raw.split(":", 2);
            if (p.length < 2) continue;
            try {
                double t = Double.parseDouble(p[0].trim());
                String rest = p[1].trim();
                String type = rest.split(" ", 2)[0].toLowerCase(Locale.ROOT);
                String arg = rest.contains(" ") ? rest.substring(rest.indexOf(' ') + 1).trim() : "";
                out.add(new Action(t, type, arg, raw));
            } catch (NumberFormatException e) {
                plugin.getLog().config("automod.actions: '" + raw + "' does not start with a number");
            }
        }
        return out;
    }

    /** Once a second: update scores and fire actions. */
    public void tick() {
        if (!enabled()) return;
        List<Action> actions = actions();
        for (PlayerData d : plugin.getPlayers().all()) {
            if (d.quit) continue;
            State st = states.get(d.getUuid());
            if (st == null) states.put(d.getUuid(), st = new State());
            st.score = score(d);
            for (Action a : actions) {
                if (st.score >= a.threshold) {
                    if (st.fired.add(a.raw)) fire(d, a, st.score);
                } else if (st.score < a.threshold * cfg().num("automod.rearm-fraction", 0.6)) {
                    st.fired.remove(a.raw);
                }
            }
        }
        if (states.size() > 2000) states.keySet().retainAll(onlineIds());
    }

    private Set<UUID> onlineIds() {
        Set<UUID> s = new HashSet<UUID>();
        for (PlayerData d : plugin.getPlayers().all()) s.add(d.getUuid());
        return s;
    }

    public void forget(UUID id) {
        states.remove(id);
    }

    private void fire(PlayerData d, Action a, double score) {
        Player p = d.getPlayer();
        if (p == null || !p.isOnline() || d.quit) return;
        boolean enforcing = !cfg().alertsOnly() || cfg().bool("automod.ignore-alerts-only", false);
        String pct = Math.round(score) + "%";
        switch (a.type) {
            case "mitigate":
                d.mitigateLevel = cfg().num("mitigation.combat.max-cancel", 0.6);
                d.mitigateUntil = System.currentTimeMillis() + cfg().integer("automod.mitigate-seconds", 60) * 1000L;
                note(d, "mitigating combat", pct);
                return;
            case "bot-test":
                String why = plugin.getBots().start(p, null);
                note(d, why == null ? "started a bot test" : "bot test skipped: " + why, pct);
                return;
            case "kick":
                if (!enforcing) {
                    note(d, "would kick (alerts-only mode)", pct);
                    return;
                }
                note(d, "kicking", pct);
                plugin.getPunishments().writeEvidence(d, null, "AUTOMOD KICK " + pct);
                plugin.getPunishments().kick(p, cfg().str("punishments.kick-reason", "Unfair Advantage"), cfg().str("ban-message.staff", "Wasabi"), true, false);
                return;
            case "ban": {
                if (!enforcing) {
                    note(d, "would ban (alerts-only mode)", pct);
                    return;
                }
                String block = banBlocked(d);
                if (block != null) {
                    note(d, "ban blocked (" + block + "), kicking instead", pct);
                    plugin.getPunishments().kick(p, cfg().str("punishments.kick-reason", "Unfair Advantage"), cfg().str("ban-message.staff", "Wasabi"), true, false);
                    return;
                }
                long duration;
                try {
                    duration = a.argument.isEmpty() || a.argument.toLowerCase(Locale.ROOT).startsWith("perm") ? -1 : TimeUtil.parseDuration(a.argument);
                } catch (IllegalArgumentException e) {
                    plugin.getLog().config("automod.actions: bad duration in '" + a.raw + "'; using 3d");
                    duration = 3 * 86_400_000L;
                }
                note(d, "banning (" + (duration < 0 ? "permanent" : TimeUtil.formatDuration(duration)) + ")", pct);
                plugin.getPunishments().writeEvidence(d, null, "AUTOMOD BAN " + pct);
                String reason = cfg().str("punishments.ban-reason", "Unfair Advantage").replace("%check%", "AutoMod");
                if (plugin.getBanWaves().enabled()) {
                    plugin.getBanWaves().queue(p.getUniqueId(), p.getName(), reason, "AutoMod " + pct, duration);
                } else {
                    plugin.getBans().ban(p.getUniqueId(), p.getName(), reason, duration, cfg().str("ban-message.staff", "Wasabi"), true);
                }
                return;
            }
            case "command": {
                if (!enforcing) {
                    note(d, "would run '" + a.argument + "' (alerts-only mode)", pct);
                    return;
                }
                String cmd = a.argument.replace("%player%", p.getName()).replace("%score%", pct);
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                note(d, "running /" + cmd, pct);
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), cmd);
                return;
            }
            default:
                plugin.getLog().config("automod.actions: unknown action '" + a.type + "' in '" + a.raw + "'");
        }
    }

    private String banBlocked(PlayerData d) {
        int min = cfg().integer("automod.ban-min-checks", 2);
        if (!auraBotCaught(d) && involvedChecks(d) < min) return "fewer than " + min + " checks involved";
        if (plugin.getTps().getTps() < cfg().num("detection.min-tps-for-punishment", 18)) return "server TPS too low";
        if (d.ping() > cfg().integer("detection.max-ping-for-punishment", 400)) return "ping " + d.ping() + "ms";
        return null;
    }

    private void note(PlayerData d, String what, String pct) {
        plugin.getLog().punishment("AUTOMOD " + d.getName() + " at " + pct + ": " + what);
        plugin.getAlerts().staffMessage(Style.fmt(Style.prefix() + "{p}&lAutoMod {m}{arrow} {v}" + d.getName() + " {m}(" + pct
                + ") {t}" + Text.sanitize(what)), false);
    }

    /** "[||||····] 42%" meter for panels. */
    public String meter(double score) {
        return Style.bar(score, 100, 20, 40, 75) + " {v}" + Math.round(score) + "%";
    }
}
