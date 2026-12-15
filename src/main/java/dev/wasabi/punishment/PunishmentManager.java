package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.api.events.WasabiPunishEvent;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.config.PunishmentStep;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.Flag;
import dev.wasabi.player.PlayerData;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Storage;
import dev.wasabi.storage.StorageManager;
import dev.wasabi.util.Text;
import dev.wasabi.violation.FlagEntry;
import dev.wasabi.violation.ViolationRecord;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Executes check punishment ladders with safeguards:
 * <ul>
 *   <li>alerts-only mode and {@code punishments.enabled} gate everything;</li>
 *   <li>flags raised during server lag / unstable latency never punish;</li>
 *   <li>automatic bans additionally require {@code punishments.automatic-bans}, a minimum number of flags of that
 *       check and (optionally) flags from several distinct checks, so one isolated detection can never ban;</li>
 *   <li>each ladder rung runs once until the VL decays below it again; concurrent kicks/bans are de-duplicated.</li>
 * </ul>
 * Main thread only, except {@link #emergencyKick} which may be called from any thread.
 */
public final class PunishmentManager {

    private final Wasabi plugin;
    private final Map<String, Long> suppressedNotice = new HashMap<String, Long>();

    public PunishmentManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public void evaluate(PlayerData d, Check c, ViolationRecord rec, Flag f) {
        WasabiConfig cfg = plugin.getConfiguration();
        if (cfg.alertsOnly() || !cfg.bool("punishments.enabled", true)) return;
        // AutoMod's suspicion score replaces the per-check ladders unless configured otherwise
        if (plugin.getAutoMod().enabled() && cfg.bool("automod.replace-check-ladders", true)) return;
        CheckSettings s = c.getSettings();
        PunishmentStep highest = null;
        List<PunishmentStep> crossed = new ArrayList<PunishmentStep>();
        for (PunishmentStep step : s.punishments) {
            if (rec.vl >= step.getThreshold() && !rec.executedThresholds.contains(step.getThreshold())) {
                crossed.add(step);
                highest = step;
            }
        }
        if (highest == null) return;
        Player p = d.getPlayer();
        if (p == null || !p.isOnline() || d.quit || d.kicking) return;
        if (!f.reliable) {
            suppressed(d, c, "flag was unreliable: " + f.unreliableReason);
            return;
        }
        if (highest.getAction() == PunishmentStep.Action.BAN) {
            String block = banBlocked(d, c, rec);
            if (block != null) {
                // fall back to the most severe non-ban rung, if any
                PunishmentStep fallback = null;
                for (PunishmentStep st : crossed) if (st.getAction() != PunishmentStep.Action.BAN) fallback = st;
                suppressed(d, c, "automatic ban blocked: " + block);
                if (fallback == null) return;
                highest = fallback;
                for (PunishmentStep st : crossed) if (st.getAction() != PunishmentStep.Action.BAN) rec.executedThresholds.add(st.getThreshold());
            } else {
                for (PunishmentStep st : crossed) rec.executedThresholds.add(st.getThreshold());
            }
        } else {
            for (PunishmentStep st : crossed) {
                if (st.getAction() != PunishmentStep.Action.BAN) rec.executedThresholds.add(st.getThreshold());
            }
        }
        execute(d, p, c, highest, rec);
    }

    /** Reliable, punishable flags per player within the flag-limit window (survives relogs until a restart). */
    private final java.util.Map<java.util.UUID, java.util.ArrayDeque<Long>> flagLimit = new java.util.HashMap<java.util.UUID, java.util.ArrayDeque<Long>>();

    /**
     * Flag limit: a player who collects {@code punishments.flag-limit.flags} (150) flags within the window is banned
     * for {@code punishments.flag-limit.duration} (1 day), whatever the individual checks' VLs are. Experimental,
     * silent and lag-affected (unreliable) flags are not counted. Main thread.
     */
    public void countFlag(PlayerData d, Check c, Flag f) {
        WasabiConfig cfg = plugin.getConfiguration();
        if (!cfg.bool("punishments.flag-limit.enabled", true) || !f.reliable) return;
        if (cfg.alertsOnly() && !cfg.bool("punishments.flag-limit.ignore-alerts-only", true)) return;
        int limit = Math.max(1, cfg.integer("punishments.flag-limit.flags", 150));
        long window = Math.max(1, cfg.integer("punishments.flag-limit.window-minutes", 60)) * 60_000L;
        java.util.ArrayDeque<Long> q = flagLimit.get(d.getUuid());
        if (q == null) flagLimit.put(d.getUuid(), q = new java.util.ArrayDeque<Long>());
        long now = System.currentTimeMillis();
        q.addLast(now);
        while (!q.isEmpty() && now - q.peekFirst() > window) q.pollFirst();
        while (q.size() > limit) q.pollFirst();
        if (flagLimit.size() > 2000) flagLimit.clear();
        if (q.size() < limit) return;
        Player p = d.getPlayer();
        if (p == null || !p.isOnline() || d.quit) return;
        if (plugin.getBans().isBanned(d.getUuid()) || plugin.getBanWaves().isQueued(d.getUuid())) return;
        q.clear();
        long duration;
        try {
            duration = dev.wasabi.util.TimeUtil.parseDuration(cfg.str("punishments.flag-limit.duration", "1d"));
        } catch (IllegalArgumentException e) {
            plugin.getLog().config("punishments.flag-limit.duration: " + e.getMessage() + "; using 1d");
            duration = 86_400_000L;
        }
        String reason = cfg.str("punishments.flag-limit.reason", "Unfair Advantage");
        WasabiPunishEvent event = new WasabiPunishEvent(p, c, WasabiPunishEvent.Type.BAN, limit, true);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            plugin.getLog().punishment("Flag-limit ban of " + d.getName() + " cancelled by another plugin");
            return;
        }
        writeEvidence(d, c, "FLAG-LIMIT BAN");
        plugin.getLog().punishment("FLAG-LIMIT " + d.getName() + " reached " + limit + " flags (last: " + c.getName() + ")");
        if (plugin.getBanWaves().enabled()) {
            plugin.getBanWaves().queue(p.getUniqueId(), p.getName(), reason, limit + " flags", duration);
            return;
        }
        plugin.getBans().ban(p.getUniqueId(), p.getName(), reason, duration, cfg.str("ban-message.staff", "Wasabi"), true);
    }

    /** Flags counted towards the flag limit for a player (for panels). */
    public int flagLimitCount(java.util.UUID id) {
        java.util.ArrayDeque<Long> q = flagLimit.get(id);
        if (q == null) return 0;
        long window = Math.max(1, plugin.getConfiguration().integer("punishments.flag-limit.window-minutes", 60)) * 60_000L;
        long now = System.currentTimeMillis();
        int n = 0;
        for (Long t : q) if (now - t <= window) n++;
        return n;
    }

    /** @return null if an automatic ban is allowed, otherwise the reason it is blocked. */
    private String banBlocked(PlayerData d, Check c, ViolationRecord rec) {
        WasabiConfig cfg = plugin.getConfiguration();
        if (!cfg.bool("punishments.automatic-bans", false)) return "punishments.automatic-bans is false";
        int minFlags = cfg.integer("punishments.min-flags-before-ban", 8);
        if (rec.flagsThisSession < minFlags) return "only " + rec.flagsThisSession + "/" + minFlags + " flags this session";
        int minChecks = cfg.integer("punishments.min-distinct-checks-for-ban", 1);
        if (minChecks > 1 && !c.isExploitCheck()) {
            Set<String> distinct = new HashSet<String>();
            for (FlagEntry fe : d.history) if (!fe.experimental) distinct.add(fe.check);
            if (distinct.size() < minChecks) return "only " + distinct.size() + "/" + minChecks + " distinct checks flagged";
        }
        if (plugin.getTps().getTps() < cfg.num("detection.min-tps-for-punishment", 18)) return "server TPS too low";
        return null;
    }

    private void suppressed(PlayerData d, Check c, String why) {
        String key = d.getUuid() + ":" + c.getName();
        long now = System.currentTimeMillis();
        Long last = suppressedNotice.get(key);
        if (last != null && now - last < 30_000) return;
        suppressedNotice.put(key, now);
        if (suppressedNotice.size() > 5000) suppressedNotice.clear();
        plugin.getLog().punishment("Suppressed punishment of " + d.getName() + " for " + c.getName() + ": " + why);
        if (plugin.getConfiguration().bool("punishments.notify-suppressed", true)) {
            plugin.getAlerts().staffMessage(Text.color(plugin.getConfiguration().str("general.prefix", dev.wasabi.config.WasabiConfig.DEFAULT_PREFIX)
                    + "&fPunishment of &f" + d.getName() + " &ffor &f" + c.getName() + " &fsuppressed: &f" + why), false);
        }
    }

    private void execute(PlayerData d, Player p, Check c, PunishmentStep step, ViolationRecord rec) {
        WasabiConfig cfg = plugin.getConfiguration();
        String staff = cfg.str("ban-message.staff", "Wasabi");
        WasabiPunishEvent.Type type = step.getAction() == PunishmentStep.Action.BAN ? WasabiPunishEvent.Type.BAN
                : step.getAction() == PunishmentStep.Action.KICK ? WasabiPunishEvent.Type.KICK : WasabiPunishEvent.Type.COMMAND;
        WasabiPunishEvent event = new WasabiPunishEvent(p, c, type, rec.vl, true);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            plugin.getLog().punishment("Punishment of " + d.getName() + " for " + c.getName() + " cancelled by another plugin");
            return;
        }
        writeEvidence(d, c, step.getAction().name());
        switch (step.getAction()) {
            case KICK: {
                String reason = cfg.str("punishments.kick-reason", "Unfair Advantage").replace("%check%", c.getName());
                kick(p, reason, staff, true, false);
                break;
            }
            case BAN: {
                String reason = cfg.str("punishments.ban-reason", "Unfair Advantage").replace("%check%", c.getName());
                if (plugin.getBanWaves().enabled()) {
                    plugin.getBanWaves().queue(p.getUniqueId(), p.getName(), reason, c.getName(), step.getDurationMs());
                    break;
                }
                plugin.getBans().ban(p.getUniqueId(), p.getName(), reason, step.getDurationMs(), staff, true);
                break;
            }
            case COMMAND: {
                String cmd = step.getCommand().replace("%player%", p.getName()).replace("%check%", c.getName())
                        .replace("%vl%", Text.fmt(rec.vl)).replace("%uuid%", p.getUniqueId().toString());
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                plugin.getLog().punishment("COMMAND for " + p.getName() + " (" + c.getName() + "): " + cmd);
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), cmd);
                break;
            }
            default:
                break;
        }
    }

    /** Kick with animation (unless immediate). Records history, logs and webhooks. Main thread. */
    public boolean kick(Player p, String reason, String staff, boolean automatic, boolean immediate) {
        PlayerData d = plugin.getPlayers().get(p);
        if (d != null && d.kicking) return false;
        if (!plugin.getKicks().kick(p, reason, immediate)) return false;
        if (d != null) d.kicking = true;
        final PunishmentRecord pr = new PunishmentRecord(p.getUniqueId(), p.getName(), "KICK", reason, staff, automatic, System.currentTimeMillis());
        plugin.getStorage().write("record kick", new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertPunishment(pr);
            }
        }, false);
        plugin.getLog().punishment((automatic ? "AUTO-KICK " : "KICK ") + p.getName() + " (" + p.getUniqueId() + ") by " + staff + ": " + reason);
        plugin.getWebhooks().onKick(p.getName(), reason, staff, automatic);
        return true;
    }

    /**
     * Immediate kick for security events (packet floods, crash exploits). Thread-safe; no animation, because
     * emergency actions must not be delayed.
     */
    public void emergencyKick(final PlayerData d, final String reason, final String check) {
        if (d.kicking) return;
        d.kicking = true;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                Player p = d.getPlayer();
                if (p == null || !p.isOnline()) return;
                d.kicking = false;
                writeEvidence(d, plugin.getDetection().getCheck(check), "EMERGENCY_KICK");
                kick(p, plugin.getConfiguration().str("punishments.security-kick-reason", "Invalid packets"),
                        plugin.getConfiguration().str("ban-message.staff", "Wasabi"), true, true);
                plugin.getLog().punishment("Emergency kick of " + d.getName() + ": " + reason);
                plugin.getAlerts().staffMessage(Text.color(plugin.getConfiguration().str("general.prefix", dev.wasabi.config.WasabiConfig.DEFAULT_PREFIX)
                        + "&2" + d.getName() + " &fwas kicked immediately: &f" + reason), false);
            }
        };
        if (plugin.getServer().isPrimaryThread()) r.run();
        else plugin.getServer().getScheduler().runTask(plugin, r);
    }

    /**
     * Evidence snapshot ("replay" data): recent flags and movement samples written to logs/evidence when a player is
     * punished automatically. Written asynchronously.
     */
    public void writeEvidence(PlayerData d, Check c, String action) {
        if (!plugin.getConfiguration().bool("punishments.evidence-snapshots", true)) return;
        writeEvidenceNow(d, c, action);
    }

    /** Writes a snapshot regardless of punishments.evidence-snapshots (manual /wasabi dump). */
    public void writeEvidenceNow(PlayerData d, Check c, String action) {
        final StringBuilder sb = new StringBuilder();
        sb.append("Wasabi evidence snapshot\nPlayer: ").append(d.getName()).append(" (").append(d.getUuid()).append(")\n")
                .append("Action: ").append(action).append(c != null ? " for " + c.getName() : "").append('\n')
                .append("Time: ").append(new Date()).append("\nBrand: ").append(d.brand).append("\nPing: ").append(d.ping())
                .append("ms  TPS: ").append(Text.fmt(plugin.getTps().getTps())).append("\nSensitivity: ")
                .append(d.sensitivity.isResolved() ? Math.round(d.sensitivity.getSensitivity() * 100) + "%" : "unresolved").append("\n\nRecent flags:\n");
        for (FlagEntry fe : d.history) {
            sb.append("  ").append(new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date(fe.time))).append(' ')
                    .append(fe.check).append(" vl=").append(Text.fmt(fe.vl)).append(" ping=").append(fe.ping)
                    .append(" | ").append(fe.info).append('\n');
        }
        sb.append("\nRecent movement (newest last):\n");
        synchronized (d) {
            d.movementLog.dump(sb);
        }
        final File dir = new File(plugin.getDataFolder(), "logs/evidence");
        final String file = d.getName() + "-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".log";
        plugin.getStorage().write("write evidence " + file, new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Cannot create " + dir);
                try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, file)), StandardCharsets.UTF_8)) {
                    w.write(sb.toString());
                }
            }
        }, false);
    }
}
