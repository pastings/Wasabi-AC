package dev.wasabi.commands;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.moderation.ReplayManager;
import dev.wasabi.player.PlayerData;
import dev.wasabi.punishment.BanManager;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.storage.Records.FlagRecord;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.util.Chat;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.ViolationRecord;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public final class WasabiCommand implements CommandExecutor, TabCompleter {

    private static final String[] SUBCOMMANDS = {"help", "alerts", "hud", "verbose", "notify", "status", "ping", "spec", "checks",
            "violations", "flags", "history", "clear", "kick", "ban", "unban", "bans", "freeze", "thaw", "warn", "replay",
            "bot", "banwave", "stats", "vanish", "staff", "bypass", "reports", "report", "tp", "hub", "chat", "score", "ml", "evidence", "inspect", "calibrate", "fingerprint",
            "gui", "mode", "profile", "dump", "reload"};

    /** usage, description, permission */
    private static final String[][] HELP = {
            {"alerts [on|off]", "Toggle your cheat alerts", "wasabi.alerts"},
            {"hud", "Toggle the live detection ticker (action bar)", "wasabi.alerts"},
            {"verbose", "Toggle detailed verbose output", "wasabi.verbose"},
            {"notify <message>", "Message all online staff", "wasabi.alerts"},
            {"gui [player]", "Open the staff panel", "wasabi.command.gui"},
            {"status [player]", "Server or player status", "wasabi.command.status"},
            {"ping <player>", "Latency details", "wasabi.command.status"},
            {"violations <player>", "Violation levels with bars", "wasabi.command.status"},
            {"checks [player|check]", "Checks overview, per player or per check", "wasabi.command.status"},
            {"flags <player>", "Recent stored flags", "wasabi.command.status"},
            {"history <player>", "Ban and punishment history", "wasabi.command.status"},
            {"replay <player> [seconds] [speed] [pov] [force]", "Replay their last fight as ghosts only you see", "wasabi.command.replay"},
            {"replay pause|next|back|speed|pov|restart|stop", "Control the replay you are watching", "wasabi.command.replay"},
            {"bot <player>", "KillAura bot test: a hidden fake player behind them", "wasabi.command.bot"},
            {"stats", "Detection, ban and mitigation statistics", "wasabi.command.status"},
            {"spec <player|off>", "Spectate a player (vanished)", "wasabi.command.spec"},
            {"staff", "Staff mode: vanish, fly and a tool hotbar (also /staff)", "wasabi.staffmode"},
            {"reports [all]", "Open player reports (also /reports)", "wasabi.reports"},
            {"report <claim|accept|deny|info> <id>", "Handle a report", "wasabi.reports"},
            {"tp <player>", "Teleport to a player (vanished)", "wasabi.command.tp"},
            {"hub", "Staff hub: suspects, reports, your settings", "wasabi.command.gui"},
            {"chat <all|escalated|none>", "How many alerts reach your chat", "wasabi.alerts"},
            {"score [player]", "AutoMod suspicion scores", "wasabi.command.status"},
            {"ml <status|label|unlabel|train|model|share>", "Learned combat model: label fights, train, network sharing (opt-out)", "wasabi.ml"},
            {"fingerprint <player|WSB-code>", "Cheat signature and accounts sharing it", "wasabi.fingerprint"},
            {"calibrate [apply [reach|cps]]", "This server's legit population and threshold suggestions", "wasabi.calibrate"},
            {"inspect <player|off>", "Live Fight Inspector: aim ray, hitboxes, live stats", "wasabi.inspect"},
            {"evidence <player [seconds]|list|verify id>", "Shareable Evidence File of a fight (3D replay page)", "wasabi.evidence"},
            {"vanish [player]", "Vanish as if you went offline (also /vanish)", "wasabi.vanish"},
            {"bypass", "Turn your own operator bypass off / on (for testing)", "wasabi.admin"},
            {"clear <player> [check]", "Clear violations", "wasabi.command.clear"},
            {"warn <player> <message>", "Warn a player", "wasabi.command.warn"},
            {"freeze <player>", "Freeze for inspection", "wasabi.command.freeze"},
            {"thaw <player>", "Unfreeze", "wasabi.command.thaw"},
            {"kick <player> [reason]", "Kick with the kick animation", "wasabi.command.kick"},
            {"ban <player> [duration] [reason]", "Ban (30m, 12h, 7d, perm)", "wasabi.command.ban"},
            {"unban <player>", "Lift a ban", "wasabi.command.unban"},
            {"bans", "Active bans (click to unban)", "wasabi.command.unban"},
            {"banwave [run|remove <player>]", "Queued ban wave", "wasabi.command.ban"},
            {"checks <check> <on|off|silent|unsilent>", "Toggle a check", "wasabi.admin"},
            {"mode [alerts|enforcement]", "Show / switch operating mode", "wasabi.admin"},
            {"profile <list|save|load> [name]", "Configuration profiles", "wasabi.admin"},
            {"dump <player>", "Write an evidence file", "wasabi.admin"},
            {"reload", "Validate and reload config.yml", "wasabi.admin"},
    };
    private static final int HELP_PAGE_SIZE = 9;

    private final Wasabi plugin;

    public WasabiCommand(Wasabi plugin) {
        this.plugin = plugin;
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    private void msg(CommandSender s, String key, String... replacements) {
        String m = cfg().msg(key);
        for (int i = 0; i + 1 < replacements.length; i += 2) m = m.replace(replacements[i], replacements[i + 1]);
        s.sendMessage(m);
    }

    private boolean has(CommandSender s, String permission) {
        return s.hasPermission(permission) || s.hasPermission("wasabi.admin");
    }

    private boolean perm(CommandSender s, String permission) {
        if (has(s, permission)) return true;
        msg(s, "no-permission");
        return false;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        try {
            if (name.equals("freeze")) return freeze(sender, args, 0);
            if (name.equals("thaw")) return thaw(sender, args, 0);
            if (name.equals("vanish")) return vanish(sender, args, 0);
            if (name.equals("staff")) return staffMode(sender);
            if (name.equals("report")) return report(sender, args);
            if (name.equals("reports")) return reportAdmin(sender, new String[]{"reports", args.length > 0 ? args[0] : ""});
            if (args.length == 0) {
                if (!sender.hasPermission("wasabi.command") && !has(sender, "wasabi.alerts")) {
                    s(sender).info("Wasabi Anticheat {v}v" + plugin.getDescription().getVersion());
                    return true;
                }
                help(sender, 1);
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "help": help(sender, args.length > 1 ? parseInt(args[1], 1) : 1); return true;
                case "alerts": return alerts(sender, args);
                case "hud": return hud(sender);
                case "verbose": return verbose(sender);
                case "notify": return notify(sender, args);
                case "status": return status(sender, args);
                case "ping": return ping(sender, args);
                case "spec": return spec(sender, args);
                case "checks": return checks(sender, args);
                case "violations": case "vl": return violations(sender, args);
                case "clear": return clear(sender, args);
                case "kick": return kick(sender, args);
                case "ban": return ban(sender, args);
                case "unban": return unban(sender, args);
                case "bans": return bans(sender);
                case "freeze": return freeze(sender, args, 1);
                case "thaw": return thaw(sender, args, 1);
                case "warn": return warn(sender, args);
                case "history": return history(sender, args);
                case "flags": return flags(sender, args);
                case "replay": return replay(sender, args);
                case "bot": return bot(sender, args);
                case "banwave": return banwave(sender, args);
                case "stats": return stats(sender);
                case "vanish": case "v": return vanish(sender, args, 1);
                case "staff": case "staffmode": return staffMode(sender);
                case "bypass": return bypass(sender);
                case "reports": return reportAdmin(sender, args);
                case "report": return reportAdmin(sender, args);
                case "tp": case "teleport": return tp(sender, args);
                case "hub": case "menu": return hub(sender);
                case "chat": return chatLevel(sender, args);
                case "score": case "automod": return score(sender, args);
                case "ml": return ml(sender, args);
                case "evidence": return evidence(sender, args);
                case "inspect": return inspect(sender, args);
                case "calibrate": return calibrate(sender, args);
                case "fingerprint": case "signature": return fingerprint(sender, args);
                case "gui": return gui(sender, args);
                case "reload": return reload(sender);
                case "mode": return mode(sender, args);
                case "profile": return profile(sender, args);
                case "dump": return dump(sender, args);
                default:
                    msg(sender, "unknown-command");
                    return true;
            }
        } catch (RuntimeException e) {
            plugin.getLog().error("Command /" + label + " " + Text.join(args, 0), e);
            s(sender).error("An internal error occurred; details were written to logs/errors.log.");
            return true;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Reply helper bound to one sender. */
    private static final class Reply {
        final CommandSender to;

        Reply(CommandSender to) {
            this.to = to;
        }

        void info(String m) {
            to.sendMessage(Style.info(m));
        }

        void ok(String m) {
            to.sendMessage(Style.success(m));
        }

        void error(String m) {
            to.sendMessage(Style.error(m));
        }

        void warn(String m) {
            to.sendMessage(Style.warning(m));
        }
    }

    private static Reply s(CommandSender to) {
        return new Reply(to);
    }

    private boolean usage(CommandSender s, String usage) {
        Chat.send(s, Style.error("Usage: {v}/wasabi " + usage), Style.fmt("{t}Click to type it"), "/wasabi " + usage.split(" ")[0] + " ", true);
        return true;
    }

    private void staff(CommandSender s, String action, String target, String details) {
        plugin.getModeration().recordStaffAction(s.getName(), action, target, details);
    }

    /** A clickable "[ Label ]" button. */
    private static TextComponent button(String label, String color, String hover, String command, boolean suggest) {
        return Chat.part(Style.fmt("{m}[" + color + label + "{m}] "), Style.fmt(hover), command, suggest);
    }

    private static TextComponent plain(String legacy) {
        return new TextComponent(TextComponent.fromLegacyText(Style.fmt(legacy)));
    }

    private void help(CommandSender s, int page) {
        List<String[]> lines = new ArrayList<String[]>();
        for (String[] l : HELP) if (has(s, l[2])) lines.add(l);
        int pages = Math.max(1, (lines.size() + HELP_PAGE_SIZE - 1) / HELP_PAGE_SIZE);
        page = Math.max(1, Math.min(pages, page));
        s.sendMessage(Style.header("Help {m}(" + page + "/" + pages + ")"));
        for (int i = (page - 1) * HELP_PAGE_SIZE; i < Math.min(lines.size(), page * HELP_PAGE_SIZE); i++) {
            String[] l = lines.get(i);
            String cmd = "/wasabi " + l[0].split(" ")[0] + " ";
            Chat.send(s, Style.fmt("{rail} {a}/wasabi " + l[0] + " {m}{bullet} {t}" + l[1]),
                    Style.fmt("{v}/wasabi " + l[0] + "\n{t}" + l[1] + "\n\n{m}Permission: " + l[2] + "\n{a}Click to type it"), cmd, true);
        }
        if (s instanceof Player && pages > 1) {
            List<BaseComponent> nav = new ArrayList<BaseComponent>();
            nav.add(plain("{rail}   "));
            if (page > 1) nav.add(button("« Previous", "{a}", "{t}Page " + (page - 1), "/wasabi help " + (page - 1), false));
            if (page < pages) nav.add(button("Next »", "{a}", "{t}Page " + (page + 1), "/wasabi help " + (page + 1), false));
            Chat.send(s, nav.toArray(new BaseComponent[0]));
        } else if (pages > 1) {
            s.sendMessage(Style.fmt("{rail} {m}Page " + page + "/" + pages + " - /wasabi help <page>"));
        }
        s.sendMessage(Style.footer());
    }

    private Player online(CommandSender s, String name) {
        Player p = plugin.getServer().getPlayerExact(name);
        if (p == null) p = plugin.getServer().getPlayer(name);
        if (p == null) msg(s, "player-not-found", "%player%", name);
        return p;
    }

    private PlayerData data(CommandSender s, Player p) {
        PlayerData d = plugin.getPlayers().get(p);
        if (d == null) s(s).error("No Wasabi data for {v}" + p.getName() + " {b}yet.");
        return d;
    }

    /** Resolves a possibly offline player name to a UUID (online player, storage profile, Bukkit cache), then calls back on the main thread. */
    private void resolve(final CommandSender s, final String name, final Consumer<Object[]> callback) {
        Player p = plugin.getServer().getPlayerExact(name);
        if (p != null) {
            callback.accept(new Object[]{p.getUniqueId(), p.getName()});
            return;
        }
        plugin.getStorage().query("lookup " + name, new Callable<UUID>() {
            @Override
            public UUID call() throws Exception {
                return plugin.getStorage().getStorage().lookupUuid(name);
            }
        }, new Consumer<UUID>() {
            @Override
            public void accept(UUID uuid) {
                if (uuid != null) {
                    callback.accept(new Object[]{uuid, name});
                    return;
                }
                @SuppressWarnings("deprecation")
                OfflinePlayer op = plugin.getServer().getOfflinePlayer(name);
                if (op != null && (op.hasPlayedBefore() || op.isOnline())) {
                    callback.accept(new Object[]{op.getUniqueId(), op.getName() == null ? name : op.getName()});
                } else {
                    msg(s, "player-not-found", "%player%", name);
                }
            }
        });
    }

    private boolean alerts(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.alerts")) return true;
        if (!(s instanceof Player)) {
            s(s).info("The console always receives alerts in the server log.");
            return true;
        }
        PlayerData d = plugin.getPlayers().get((Player) s);
        if (d == null) return true;
        boolean value = a.length > 1 ? a[1].equalsIgnoreCase("on") : !d.alertsEnabled;
        d.alertsEnabled = value;
        if (d.profile != null) d.profile.alerts = value;
        msg(s, value ? "alerts-enabled" : "alerts-disabled");
        return true;
    }

    private boolean vanish(CommandSender s, String[] a, int offset) {
        if (!perm(s, "wasabi.vanish")) return true;
        Player target;
        if (a.length > offset) {
            if (!perm(s, "wasabi.vanish.others")) return true;
            target = online(s, a[offset]);
            if (target == null) return true;
        } else if (s instanceof Player) {
            target = (Player) s;
        } else {
            return usage(s, "vanish <player>");
        }
        boolean now = plugin.getVanish().toggle(target);
        plugin.getStaffMode().updateVanishTool(target);
        if (!target.equals(s)) s(s).info("{v}" + target.getName() + (now ? " {t}is now vanished." : " {t}is visible again."));
        target.sendMessage(Style.info(now ? "You are {v}vanished{t}. Players see you as offline." : "You are {v}visible {t}again."));
        staff(s, now ? "VANISH" : "UNVANISH", target.getName(), "");
        return true;
    }

    /** /report <player> [reason]: everyone may report (wasabi.report, default true). */
    private boolean report(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.report")) return true;
        if (a.length == 0) {
            s(s).error("Usage: {v}/report <player> [reason]");
            return true;
        }
        Player target = plugin.getReports().findTarget(s, a[0]);
        if (target == null) {
            msg(s, "player-not-found", "%player%", a[0]);
            return true;
        }
        if (a.length == 1) {
            if (s instanceof Player) plugin.getReports().openMenu((Player) s, target);
            else s(s).error("Usage: {v}/report <player> <reason>");
            return true;
        }
        dev.wasabi.moderation.ReportManager.Reason r = plugin.getReports().reason(a[1]);
        String reason = r != null ? r.name : Text.sanitize(Text.join(a, 1));
        if (reason.length() > 40) reason = reason.substring(0, 40);
        plugin.getReports().file(s, target, reason);
        return true;
    }

    /** /reports [all], /wasabi report <claim|accept|deny|info> <id>. */
    private boolean reportAdmin(CommandSender s, String[] a) {
        if (!perm(s, cfg().str("reports.staff-permission", "wasabi.reports"))) return true;
        dev.wasabi.moderation.ReportManager rm = plugin.getReports();
        if (a[0].equalsIgnoreCase("reports") || a.length < 2) {
            boolean all = a.length > 1 && a[1].equalsIgnoreCase("all");
            if (s instanceof Player && !all && !(a.length > 1 && a[1].equalsIgnoreCase("chat"))) plugin.getHub().reports((Player) s, 0);
            else rm.list(s, all);
            return true;
        }
        String action = a[1].toLowerCase(Locale.ROOT);
        if (a.length < 3) return usage(s, "report <claim|accept|deny|info> <id>");
        int id = parseInt(a[2].replace("#", ""), -1);
        dev.wasabi.moderation.ReportManager.Report r = rm.get(id);
        if (r == null) {
            s(s).error("No report {v}#" + a[2] + "{b}.");
            return true;
        }
        switch (action) {
            case "open":
                if (s instanceof Player) plugin.getHub().report((Player) s, id);
                else rm.panel(s, r, null, null);
                return true;
            case "info":
                rm.panel(s, r, null, null);
                return true;
            case "claim":
                if (!rm.claim(s, id)) s(s).error("Report {v}#" + id + " {b}is already closed.");
                return true;
            case "accept":
            case "deny":
                if (rm.close(s, id, action.equals("accept"))) staff(s, "REPORT-" + action.toUpperCase(Locale.ROOT), r.targetName, "#" + id);
                else s(s).error("Report {v}#" + id + " {b}is already closed.");
                return true;
            default:
                return usage(s, "report <claim|accept|deny|info> <id>");
        }
    }

    private boolean hub(CommandSender s) {
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        plugin.getHub().open((Player) s);
        return true;
    }

    private boolean chatLevel(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.alerts")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        Player p = (Player) s;
        dev.wasabi.alerts.StaffPrefs.ChatLevel l;
        if (a.length < 2) l = plugin.getPrefs().cycleChatLevel(p.getUniqueId());
        else {
            try {
                l = dev.wasabi.alerts.StaffPrefs.ChatLevel.valueOf(a[1].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return usage(s, "chat <all|escalated|none>");
            }
            plugin.getPrefs().setChatLevel(p.getUniqueId(), l);
        }
        s(s).info("Chat alerts: {v}" + l.name() + " {m}(" + l.label + ")");
        return true;
    }

    private boolean score(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        dev.wasabi.punishment.AutoMod am = plugin.getAutoMod();
        if (a.length > 1) {
            Player t = online(s, a[1]);
            if (t == null) return true;
            PlayerData d = plugin.getPlayers().get(t);
            if (d == null) return true;
            s.sendMessage(Style.header("AutoMod {m}» {v}" + t.getName()));
            s.sendMessage(Style.row("Suspicion", am.meter(am.score(d))));
            s.sendMessage(Style.row("Enabled", am.enabled() ? "{a}yes" : "{m}no"));
            s.sendMessage(Style.row("Actions", String.join("{m}, {v}", cfg().list("automod.actions"))));
            s.sendMessage(Style.footer());
            return true;
        }
        List<PlayerData> l = new ArrayList<PlayerData>(plugin.getPlayers().all());
        Collections.sort(l, (x, y) -> Double.compare(am.cachedScore(y.getUuid()), am.cachedScore(x.getUuid())));
        s.sendMessage(Style.header("AutoMod suspicion"));
        int n = 0;
        for (PlayerData d : l) {
            if (am.cachedScore(d.getUuid()) < 1 || n++ >= 10) continue;
            Chat.send(s, Style.row(d.getName(), am.meter(am.cachedScore(d.getUuid()))), Style.fmt("{t}Click to open the panel"), "/wasabi gui " + d.getName(), false);
        }
        if (n == 0) s.sendMessage(Style.line("{m}Nobody is suspicious right now."));
        s.sendMessage(Style.footer());
        return true;
    }

    /**
     * /wasabi ml status | label <player> <cheat|legit> [hours-back] [hours-ahead] | unlabel <player> | train | model
     */
    @SuppressWarnings("deprecation")
    private boolean ml(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.ml")) return true;
        dev.wasabi.ml.CombatData data = plugin.getCombatData();
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
        switch (sub) {
            case "status": {
                s.sendMessage(Style.header("Combat model"));
                for (String l : data.status()) s.sendMessage(l);
                s.sendMessage(Style.line("{a}Wasabi network"));
                for (String l : data.network().status()) s.sendMessage(l);
                s.sendMessage(Style.line("{m}Label fights with /wasabi ml label, then /wasabi ml train."));
                s.sendMessage(Style.footer());
                return true;
            }
            case "share": {
                dev.wasabi.ml.NetworkClient net = data.network();
                if (a.length < 3) {
                    s.sendMessage(Style.header("Wasabi network"));
                    for (String l : net.status()) s.sendMessage(l);
                    s.sendMessage(Style.line("{m}Shared: per labelled fight window, rotation / aim / click numbers, the label and a pseudonym."));
                    s.sendMessage(Style.line("{m}Never shared: names, UUIDs, IPs, chat, positions, times, players with wasabi.ml.noshare."));
                    s.sendMessage(Style.line("{m}/wasabi ml share off opts this server out; /wasabi ml share on opts back in."));
                    s.sendMessage(Style.footer());
                    return true;
                }
                if (!perm(s, "wasabi.ml.share")) return true;
                boolean on;
                if (a[2].equalsIgnoreCase("on")) on = true;
                else if (a[2].equalsIgnoreCase("off")) on = false;
                else {
                    s.sendMessage(Style.error("Usage: /wasabi ml share [on|off]"));
                    return true;
                }
                try {
                    net.setShare(on);
                } catch (java.io.IOException e) {
                    plugin.getLog().error("Writing ml.network.share", e);
                    s.sendMessage(Style.error("Could not write config.yml: " + e.getMessage()));
                    return true;
                }
                s.sendMessage(on ? Style.info("This server shares anonymous labelled fight windows with the Wasabi network again.")
                        : Style.info("Opted out: nothing more is shared with the Wasabi network {m}(ml.network.share: false). The network model can still be downloaded unless ml.network.download-model is false."));
                return true;
            }
            case "label": {
                if (a.length < 4 || !(a[3].equalsIgnoreCase("cheat") || a[3].equalsIgnoreCase("legit"))) {
                    s.sendMessage(Style.error("Usage: /wasabi ml label <player> <cheat|legit> [hours-back] [hours-ahead]"));
                    return true;
                }
                org.bukkit.OfflinePlayer t = plugin.getServer().getPlayerExact(a[2]);
                if (t == null) t = plugin.getServer().getOfflinePlayer(a[2]);
                if (t == null || (!t.isOnline() && !t.hasPlayedBefore())) {
                    s.sendMessage(Style.error("Unknown player " + Text.sanitize(a[2]) + "."));
                    return true;
                }
                double back, ahead;
                try {
                    back = a.length > 4 ? Double.parseDouble(a[4]) : 24;
                    ahead = a.length > 5 ? Double.parseDouble(a[5]) : 0;
                } catch (NumberFormatException e) {
                    s.sendMessage(Style.error("Hours must be numbers, e.g. /wasabi ml label Steve legit 0 2"));
                    return true;
                }
                if (back < 0 || ahead < 0 || back + ahead <= 0 || back > 24 * 90 || ahead > 24 * 30) {
                    s.sendMessage(Style.error("Hours back must be 0-2160 and hours ahead 0-720, and not both 0."));
                    return true;
                }
                boolean cheat = a[3].equalsIgnoreCase("cheat");
                long now = System.currentTimeMillis();
                data.label(t.getUniqueId(), t.getName() == null ? a[2] : t.getName(), cheat, now - (long) (back * 3600000L),
                        now + (long) (ahead * 3600000L), s.getName());
                s.sendMessage(Style.info("Fights of {v}" + Text.sanitize(a[2]) + "{t} from " + Text.fmt(back) + "h ago to "
                        + (ahead > 0 ? Text.fmt(ahead) + "h from now" : "now") + " are labelled " + (cheat ? "{b}cheating" : "{g}legit") + "{t}."));
                return true;
            }
            case "unlabel": {
                if (a.length < 3) {
                    s.sendMessage(Style.error("Usage: /wasabi ml unlabel <player>"));
                    return true;
                }
                org.bukkit.OfflinePlayer t = plugin.getServer().getOfflinePlayer(a[2]);
                int n = data.unlabel(t.getUniqueId());
                s.sendMessage(Style.info("Removed {v}" + n + "{t} label" + (n == 1 ? "" : "s") + " of " + Text.sanitize(a[2]) + "."));
                return true;
            }
            case "train": {
                if (!perm(s, "wasabi.ml.train")) return true;
                if (!data.train(s)) s.sendMessage(Style.error("Training is already running."));
                else s.sendMessage(Style.info("Training the combat model in the background..."));
                return true;
            }
            case "model": {
                s.sendMessage(Style.header("Combat model features"));
                List<String> imp = data.importance(10);
                if (imp.isEmpty()) s.sendMessage(Style.line("{m}No model trained yet."));
                for (String l : imp) s.sendMessage(l);
                s.sendMessage(Style.footer());
                return true;
            }
            default:
                s.sendMessage(Style.error("Usage: /wasabi ml <status|label|unlabel|train|model>"));
                return true;
        }
    }

    private boolean fingerprint(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.fingerprint")) return true;
        dev.wasabi.fingerprint.FingerprintRegistry reg = plugin.getFingerprints();
        if (a.length < 2) {
            s.sendMessage(Style.error("Usage: /wasabi fingerprint <player|WSB-code>"));
            return true;
        }
        s.sendMessage(Style.header("Cheat signature"));
        java.util.TreeSet<dev.wasabi.fingerprint.Fingerprint.Trait> traits;
        java.util.UUID self = null;
        Player p = plugin.getServer().getPlayerExact(a[1]);
        PlayerData d = p == null ? null : plugin.getPlayers().get(p);
        if (d != null) {
            traits = reg.traits(d);
            self = d.getUuid();
            if (traits.isEmpty()) {
                s.sendMessage(Style.line("{m}" + p.getName() + " has no flags that reveal cheat techniques."));
                s.sendMessage(Style.footer());
                return true;
            }
            s.sendMessage(Style.row("Player", "{v}" + p.getName()));
            s.sendMessage(Style.row("Code", "{a}" + dev.wasabi.fingerprint.Fingerprint.code(traits)
                    + (traits.size() < plugin.getConfiguration().integer("fingerprint.min-traits", 2) ? " {m}(one technique: too little to match on)" : "")));
            s.sendMessage(Style.row("Techniques", "{v}" + dev.wasabi.fingerprint.Fingerprint.describe(traits)));
        } else {
            s.sendMessage(Style.line("{m}" + Text.sanitize(a[1]) + " is not online; showing players stored under that code."));
            traits = null;
        }
        List<dev.wasabi.fingerprint.FingerprintRegistry.Sighting> seen = traits != null ? reg.matches(traits, self) : reg.byCode(a[1].toUpperCase(Locale.ROOT));
        if (seen.isEmpty()) s.sendMessage(Style.line("{m}No other account has shown this signature."));
        int shown = 0;
        for (dev.wasabi.fingerprint.FingerprintRegistry.Sighting x : seen) {
            if (shown++ >= 10) break;
            s.sendMessage(Style.row(Text.sanitize(x.name), (x.banned ? "{b}banned" : "{w}flagged") + " {m}" + x.code + " "
                    + (x.similarity >= 0.999 ? "same" : Math.round(x.similarity * 100) + "% alike") + ", "
                    + dev.wasabi.util.TimeUtil.formatDate(x.time, "yyyy-MM-dd")));
        }
        s.sendMessage(Style.line("{m}A shared signature means the same techniques (same client setup), not proof of the same person."));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean calibrate(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.calibrate")) return true;
        dev.wasabi.calibration.Calibration c = plugin.getCalibration();
        if (a.length > 1 && a[1].equalsIgnoreCase("apply")) {
            List<String> changed = c.applyAll(a.length > 2 ? a[2] : null);
            if (changed.isEmpty()) s.sendMessage(Style.info("Nothing to change: not enough data yet, or the thresholds already match."));
            for (String l : changed) s.sendMessage(Style.info("Set " + l + " {m}(config.yml updated, checks reloaded)"));
            return true;
        }
        s.sendMessage(Style.header("Server calibration"));
        s.sendMessage(Style.line("{m}How this server's clean players play (no real flag for "
                + plugin.getConfiguration().integer("calibration.clean-minutes", 10) + " min):"));
        for (String l : c.report()) s.sendMessage(l);
        s.sendMessage(Style.line("{m}/wasabi calibrate apply [reach|cps] writes the suggestions."));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean inspect(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.inspect")) return true;
        if (!(s instanceof Player)) {
            s.sendMessage(Style.error("Only players can inspect fights."));
            return true;
        }
        Player staff = (Player) s;
        dev.wasabi.moderation.FightInspector in = plugin.getInspector();
        if (a.length < 2 || a[1].equalsIgnoreCase("off")) {
            s.sendMessage(in.stop(staff) ? Style.info("Inspector off.") : Style.error("Usage: /wasabi inspect <player|off>"));
            return true;
        }
        Player target = online(s, a[1]);
        if (target == null) return true;
        if (target.equals(staff)) {
            s.sendMessage(Style.error("You cannot inspect yourself."));
            return true;
        }
        if (!target.getWorld().equals(staff.getWorld()) || target.getLocation().distance(staff.getLocation()) > 40) {
            staff.teleport(target.getLocation().clone().add(0, 3, 0));
        }
        in.start(staff, target);
        s.sendMessage(Style.info("Inspecting {v}" + target.getName() + "{t}: {g}green{t} ray = line of sight, {g}green{t} box = opponent on the server, "
                + "&eyellow{t} box = where " + target.getName() + "'s client most likely saw them. {m}/wasabi inspect off"));
        return true;
    }

    private boolean evidence(final CommandSender s, String[] a) {
        if (!perm(s, "wasabi.evidence")) return true;
        final dev.wasabi.evidence.EvidenceManager ev = plugin.getEvidence();
        if (a.length < 2) {
            s.sendMessage(Style.error("Usage: /wasabi evidence <player> [seconds] | list [player] | verify <id>"));
            return true;
        }
        String sub = a[1].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            List<String[]> l = ev.list(a.length > 2 ? a[2] : null, 10);
            s.sendMessage(Style.header("Evidence files"));
            if (l.isEmpty()) s.sendMessage(Style.line("{m}None yet."));
            for (String[] e : l) {
                String link = ev.link(e[0]);
                String line = Style.row(e[0], "{v}" + Text.sanitize(e[1]) + " {m}" + dev.wasabi.util.TimeUtil.formatDate(Long.parseLong(e[2]), "MM-dd HH:mm")
                        + " {t}" + Text.sanitize(e[3]));
                if (link != null) dev.wasabi.util.Chat.link(s, line, Style.line("{m}Open " + e[0]), link);
                else s.sendMessage(line);
            }
            s.sendMessage(Style.footer());
            return true;
        }
        if (sub.equals("verify")) {
            if (a.length < 3) {
                s.sendMessage(Style.error("Usage: /wasabi evidence verify <id or sha256>"));
                return true;
            }
            final String arg = a[2];
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                final String result;
                if (arg.length() == 64) {
                    String id = ev.verifyHash(arg);
                    result = id == null ? "{b}No evidence file of this server has that hash: the copy was modified or is not from here."
                            : "{g}Genuine: matches evidence file " + id + ".";
                } else {
                    String r = ev.verify(arg.toUpperCase(Locale.ROOT));
                    result = r.equals("ok") ? "{g}" + arg + " is unchanged since it was written."
                            : r.equals("modified") ? "{b}" + arg + " was modified after it was written." : "{b}" + arg + ": " + r + ".";
                }
                plugin.getServer().getScheduler().runTask(plugin, () -> s.sendMessage(Style.info(result)));
            });
            return true;
        }
        if (!ev.enabled()) {
            s.sendMessage(Style.error("Evidence files are disabled (evidence.enabled)."));
            return true;
        }
        int seconds = 30;
        if (a.length > 2) {
            try {
                seconds = Math.max(5, Math.min(30, Integer.parseInt(a[2])));
            } catch (NumberFormatException e) {
                s.sendMessage(Style.error("Seconds must be a number from 5 to 30."));
                return true;
            }
        }
        Player online = plugin.getServer().getPlayerExact(a[1]);
        java.util.UUID uuid = online != null ? online.getUniqueId() : null;
        boolean ok = ev.create(a[1], uuid, seconds, "Staff export", ev.extras(uuid), (id, error) -> {
            if (id == null) s.sendMessage(Style.error("Could not write the evidence file: " + error));
            else ev.announce(s, id);
        });
        if (!ok) s.sendMessage(Style.error("Nothing recorded for " + Text.sanitize(a[1]) + " (online, or left in the last 15 minutes)."));
        else s.sendMessage(Style.info("Building the evidence file..."));
        return true;
    }

    /** Teleport to a player, vanishing first (staff.vanish-on-teleport). */
    private boolean tp(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.tp")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        if (a.length < 2) return usage(s, "tp <player>");
        Player staff = (Player) s;
        Player t = online(s, a[1]);
        if (t == null) return true;
        if (cfg().bool("staff.vanish-on-teleport", true) && !plugin.getVanish().isVanished(staff)) {
            plugin.getVanish().vanish(staff, cfg().bool("vanish.fake-messages-for-staff-tools", true), false);
            plugin.getStaffMode().updateVanishTool(staff);
        }
        if (!staff.getAllowFlight()) staff.setAllowFlight(true);
        staff.teleport(t.getLocation());
        staff.setFlying(true);
        s(s).info("Teleported to {v}" + t.getName() + (plugin.getVanish().isVanished(staff) ? "{t}. You are vanished; {v}/vanish {t}to reappear." : "{t}."));
        staff(s, "TELEPORT", t.getName(), "");
        return true;
    }

    private boolean staffMode(CommandSender s) {
        if (!perm(s, "wasabi.staffmode")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        boolean on = plugin.getStaffMode().toggle((Player) s);
        staff(s, on ? "STAFF-MODE-ON" : "STAFF-MODE-OFF", s.getName(), "");
        return true;
    }

    private boolean bypass(CommandSender s) {
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        Player p = (Player) s;
        if (!p.isOp()) {
            s(s).error("Only operators have the automatic bypass.");
            return true;
        }
        if (!cfg().bool("bypass.operators.enabled", true)) {
            s(s).info("Operator bypass is disabled in config.yml {m}(bypass.operators.enabled){t}; you are checked like everyone else.");
            return true;
        }
        boolean on = plugin.getPlayers().toggleOperatorBypass(p);
        s(s).info(on ? "Operator bypass {v}on{t}: checks ignore you." : "Operator bypass {v}off{t}: you are checked like any player until you turn it back on or the server restarts.");
        return true;
    }

    private boolean hud(CommandSender s) {
        if (!perm(s, "wasabi.alerts")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        boolean on = plugin.getHud().toggle((Player) s);
        s(s).info("Staff HUD " + (on ? "{g}enabled{t}. Live detections appear above your hotbar." : "{b}disabled{t}."));
        return true;
    }

    private boolean verbose(CommandSender s) {
        if (!perm(s, "wasabi.verbose")) return true;
        if (!(s instanceof Player)) {
            s(s).info("Verbose output is player-only; enable general.debug for console output.");
            return true;
        }
        PlayerData d = plugin.getPlayers().get((Player) s);
        if (d == null) return true;
        d.verboseEnabled = !d.verboseEnabled;
        if (d.profile != null) d.profile.verbose = d.verboseEnabled;
        msg(s, d.verboseEnabled ? "verbose-enabled" : "verbose-disabled");
        return true;
    }

    private boolean notify(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.alerts")) return true;
        if (a.length < 2) return usage(s, "notify <message>");
        plugin.getAlerts().notifyStaff(s, Text.join(a, 1));
        return true;
    }

    private boolean status(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length < 2) {
            s.sendMessage(Style.header("Status"));
            boolean alertsOnly = cfg().alertsOnly();
            s.sendMessage(Style.row("Mode", alertsOnly ? "{w}Alerts only {m}(no automatic punishments)" : "{g}Enforcement"
                    + (cfg().bool("punishments.enabled", true) ? "" : " {b}(punishments disabled)")));
            s.sendMessage(Style.row("TPS", Style.tps(plugin.getTps().getTps()) + " {m}(5s)  " + Style.tps(plugin.getTps().getShortTps()) + " {m}(1s)"));
            int enabled = 0, silent = 0, experimental = 0;
            for (Check c : plugin.getDetection().getChecks()) {
                if (!c.isEnabled()) continue;
                enabled++;
                if (c.getSettings().silent) silent++;
                if (c.getSettings().experimental) experimental++;
            }
            s.sendMessage(Style.row("Checks", "{g}" + enabled + "{m}/{v}" + plugin.getDetection().getChecks().size() + " {t}enabled"
                    + (silent > 0 ? " {m}| {w}" + silent + " silent" : "") + (experimental > 0 ? " {m}| {a}" + experimental + " experimental" : "")));
            s.sendMessage(Style.row("Packet layer", plugin.isPacketLayerAvailable()
                    ? "{g}active {m}(" + plugin.getInjector().injectedCount() + " players)" : "{b}unavailable {m}(event checks only)"));
            s.sendMessage(Style.row("Storage", plugin.getStorage().getStorage().getName()
                    + (plugin.getStorage().isHealthy() ? " {g}healthy" : " {b}failing {m}(see errors.log)")));
            s.sendMessage(Style.row("Active bans", Integer.toString(plugin.getBans().activeBans().size())));
            s.sendMessage(Style.row("Tracking", plugin.getWorldTracker().cachedChunks() + " {t}chunks, {v}"
                    + plugin.getEntityTracker().size() + " {t}entities"));
            if (plugin.getWebhooks().getDropped() > 0) s.sendMessage(Style.row("Webhook messages dropped", "{b}" + plugin.getWebhooks().getDropped()));
            if (plugin.getLog().getDroppedEntries() > 0) s.sendMessage(Style.row("Log entries dropped", "{b}" + plugin.getLog().getDroppedEntries()));
            s.sendMessage(Style.footer());
            return true;
        }
        Player p = online(s, a[1]);
        if (p == null) return true;
        PlayerData d = data(s, p);
        if (d == null) return true;
        s.sendMessage(Style.header(p.getName()));
        s.sendMessage(Style.row("Ping", Style.ping(d.ping()) + " {m}(keep-alive " + d.keepAlivePing + "ms, jitter " + d.transactionJitter + "ms)"));
        s.sendMessage(Style.row("Client", (d.brand == null ? "unknown" : Text.sanitize(d.brand)) + " {m}| {t}locale {v}"
                + (d.locale == null ? "?" : d.locale) + " {m}| {t}view {v}" + d.viewDistance));
        s.sendMessage(Style.row("Sensitivity", d.sensitivity.isResolved() ? Math.round(d.sensitivity.getSensitivity() * 100) + "%"
                + (d.sensitivity.isCinematic() ? " {w}(cinematic)" : "") : "{m}unresolved (" + d.sensitivity.sampleCount() + " samples)"));
        double total = d.totalViolations();
        s.sendMessage(Style.row("Total VL", Style.bar(total, 100, 20, cfg().standardThreshold(), cfg().escalatedThreshold()) + " {v}"
                + Text.fmt(Math.round(total * 10) / 10.0) + " {m}| {t}session flags {v}" + d.sessionFlags));
        List<String> top = topChecks(d, 3);
        if (!top.isEmpty()) s.sendMessage(Style.row("Top checks", String.join("{m}, ", top)));
        if (cfg().bool("punishments.flag-limit.enabled", true)) {
            int lim = Math.max(1, cfg().integer("punishments.flag-limit.flags", 150));
            int n = plugin.getPunishments().flagLimitCount(p.getUniqueId());
            s.sendMessage(Style.row("Flag limit", Style.bar(n, lim, 20, lim * 0.5, lim * 0.8) + " {v}" + n + "{m}/{v}" + lim
                    + " {m}(" + cfg().str("punishments.flag-limit.duration", "1d") + " ban)"));
        }
        s.sendMessage(Style.row("Trust", Text.fmt(Math.round(plugin.getTrust().score(d) * 1000) / 10.0) + "%"));
        boolean frozen = plugin.getModeration().isFrozen(p.getUniqueId());
        s.sendMessage(Style.row("State", (frozen ? "{b}frozen" : "{g}free") + " {m}| {t}mode {v}" + p.getGameMode().name().toLowerCase(Locale.ROOT)
                + (plugin.getKicks().isAnimating(p.getUniqueId()) ? " {m}| {w}being kicked" : "")));
        if (d.profile != null) {
            s.sendMessage(Style.row("Playtime", TimeUtil.formatDuration(d.profile.playtimeMs) + " {m}| {t}sessions {v}" + d.profile.sessions
                    + " {m}| {t}first seen {v}" + TimeUtil.formatDate(d.profile.firstSeen, "yyyy-MM-dd")));
        }
        actions(s, p.getName());
        s.sendMessage(Style.footer());
        return true;
    }

    /** Row of clickable moderation buttons for a player. */
    private void actions(CommandSender s, String name) {
        if (!(s instanceof Player)) return;
        List<BaseComponent> row = new ArrayList<BaseComponent>();
        row.add(plain("{rail} "));
        if (has(s, "wasabi.command.gui")) row.add(button("Panel", "{a}", "{t}Open the staff panel", "/wasabi gui " + name, false));
        if (has(s, "wasabi.command.status")) row.add(button("Violations", "{a}", "{t}Violation levels", "/wasabi violations " + name, false));
        if (has(s, "wasabi.command.replay")) row.add(button("Replay", "{a}", "{t}Watch the last 30 seconds", "/wasabi replay " + name, false));
        if (has(s, "wasabi.command.spec")) row.add(button("Spectate", "{a}", "{t}Spectate the player", "/wasabi spec " + name, false));
        if (has(s, "wasabi.command.freeze")) row.add(button("Freeze", "{w}", "{t}Freeze the player", "/freeze " + name, false));
        if (has(s, "wasabi.command.kick")) row.add(button("Kick", "{b}", "{t}Type a kick command", "/wasabi kick " + name + " ", true));
        if (has(s, "wasabi.command.ban")) row.add(button("Ban", "{b}", "{t}Type a ban command", "/wasabi ban " + name + " ", true));
        Chat.send(s, row.toArray(new BaseComponent[0]));
    }

    private List<String> topChecks(PlayerData d, int n) {
        List<Object[]> l = new ArrayList<Object[]>();
        for (Check c : plugin.getDetection().getChecks()) {
            ViolationRecord r = d.violationIfPresent(c.getId());
            if (r != null && r.vl >= 0.5) l.add(new Object[]{c, r});
        }
        l.sort(new Comparator<Object[]>() {
            @Override
            public int compare(Object[] x, Object[] y) {
                return Double.compare(((ViolationRecord) y[1]).vl, ((ViolationRecord) x[1]).vl);
            }
        });
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            Check c = (Check) l.get(i)[0];
            ViolationRecord r = (ViolationRecord) l.get(i)[1];
            CheckSettings st = c.getSettings();
            out.add(Style.vlColor(r.vl, st.alertThreshold, st.escalatedThreshold) + c.getName() + " {v}" + Math.round(r.vl));
        }
        return out;
    }

    private boolean ping(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length < 2) return usage(s, "ping <player>");
        Player p = online(s, a[1]);
        if (p == null) return true;
        PlayerData d = data(s, p);
        if (d == null) return true;
        s.sendMessage(Style.header("Ping of " + p.getName()));
        s.sendMessage(Style.row("Transaction", Style.ping(d.transactionPing) + " {m}(what Wasabi compensates with)"));
        s.sendMessage(Style.row("Keep-alive", Style.ping(d.keepAlivePing)));
        s.sendMessage(Style.row("Server reported", Style.ping(d.serverPing)));
        s.sendMessage(Style.row("Jitter", d.transactionJitter + "ms"));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean violations(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length < 2) return usage(s, "violations <player>");
        Player p = online(s, a[1]);
        if (p == null) return true;
        PlayerData d = data(s, p);
        if (d == null) return true;
        List<Object[]> rows = new ArrayList<Object[]>();
        for (Check c : plugin.getDetection().getChecks()) {
            ViolationRecord r = d.violationIfPresent(c.getId());
            if (r != null && (r.vl > 0 || r.flagsThisSession > 0)) rows.add(new Object[]{c, r});
        }
        s.sendMessage(Style.header("Violations of " + p.getName()));
        if (rows.isEmpty()) {
            s.sendMessage(Style.fmt("{rail} {g}No violations. {m}Clean so far."));
        } else {
            rows.sort(new Comparator<Object[]>() {
                @Override
                public int compare(Object[] x, Object[] y) {
                    return Double.compare(((ViolationRecord) y[1]).vl, ((ViolationRecord) x[1]).vl);
                }
            });
            for (Object[] row : rows) {
                Check c = (Check) row[0];
                ViolationRecord r = (ViolationRecord) row[1];
                CheckSettings st = c.getSettings();
                String line = Style.fmt("{rail} " + Style.bar(r.vl, st.escalatedThreshold * 1.5, 15, st.alertThreshold, st.escalatedThreshold)
                        + " " + Style.vlColor(r.vl, st.alertThreshold, st.escalatedThreshold) + c.getName() + " {v}"
                        + Text.fmt(Math.round(r.vl * 10) / 10.0) + " {m}(" + r.flagsThisSession + " flags)");
                String hover = Style.fmt("{p}" + c.getName() + " {m}(" + c.getCategory().getDisplay() + ")\n{t}" + c.getDescription()
                        + "\n\n{t}VL: {v}" + Text.fmt(Math.round(r.vl * 10) / 10.0) + " {m}(peak " + Text.fmt(Math.round(r.peak * 10) / 10.0)
                        + ")\n{t}Alert at {v}" + Text.fmt(st.alertThreshold) + "{t}, escalated at {v}" + Text.fmt(st.escalatedThreshold)
                        + "\n{t}Flags this session: {v}" + r.flagsThisSession
                        + (has(s, "wasabi.command.clear") ? "\n\n{a}Click to clear this check" : ""));
                Chat.send(s, line, hover, has(s, "wasabi.command.clear") ? "/wasabi clear " + p.getName() + " " + c.getName() : null, true);
            }
        }
        s.sendMessage(Style.row("Total", Text.fmt(Math.round(d.totalViolations() * 10) / 10.0)));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean flags(final CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length < 2) return usage(s, "flags <player>");
        resolve(s, a[1], new Consumer<Object[]>() {
            @Override
            public void accept(Object[] r) {
                final UUID uuid = (UUID) r[0];
                final String name = (String) r[1];
                plugin.getStorage().query("flags " + name, new Callable<List<FlagRecord>>() {
                    @Override
                    public List<FlagRecord> call() throws Exception {
                        return plugin.getStorage().getStorage().recentFlags(uuid, 15);
                    }
                }, new Consumer<List<FlagRecord>>() {
                    @Override
                    public void accept(List<FlagRecord> list) {
                        s.sendMessage(Style.header("Flags of " + name));
                        if (list == null || list.isEmpty()) {
                            s.sendMessage(Style.fmt("{rail} {m}No stored flags."));
                        } else {
                            for (FlagRecord f : list) {
                                Chat.send(s, Style.fmt("{rail} {m}" + TimeUtil.formatDate(f.time, "MM-dd HH:mm:ss") + " {a}" + f.check + " {t}VL {v}"
                                                + Text.fmt(Math.round(f.vl * 10) / 10.0)),
                                        Style.fmt("{t}" + Text.sanitize(f.info) + "\n{m}ping " + f.ping + "ms, tps " + Text.fmt(Math.round(f.tps * 10) / 10.0)
                                                + "\n{m}" + f.world + " " + Text.fmt(Math.round(f.x * 10) / 10.0) + " " + Text.fmt(Math.round(f.y * 10) / 10.0)
                                                + " " + Text.fmt(Math.round(f.z * 10) / 10.0)), null, false);
                            }
                        }
                        s.sendMessage(Style.footer());
                    }
                });
            }
        });
        return true;
    }

    private boolean history(final CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length < 2) return usage(s, "history <player>");
        resolve(s, a[1], new Consumer<Object[]>() {
            @Override
            public void accept(Object[] r) {
                final UUID uuid = (UUID) r[0];
                final String name = (String) r[1];
                plugin.getStorage().query("history " + name, new Callable<Object[]>() {
                    @Override
                    public Object[] call() throws Exception {
                        return new Object[]{plugin.getStorage().getStorage().banHistory(uuid),
                                plugin.getStorage().getStorage().punishmentHistory(uuid, 15)};
                    }
                }, new Consumer<Object[]>() {
                    @Override
                    @SuppressWarnings("unchecked")
                    public void accept(Object[] res) {
                        if (res == null) return;
                        List<BanRecord> bansList = (List<BanRecord>) res[0];
                        List<PunishmentRecord> pun = (List<PunishmentRecord>) res[1];
                        s.sendMessage(Style.header("History of " + name));
                        s.sendMessage(Style.fmt("{rail} {p}&lBans {m}(" + bansList.size() + ")"));
                        if (bansList.isEmpty()) s.sendMessage(Style.fmt("{rail}   {m}none"));
                        for (BanRecord b : bansList) {
                            String state = b.isActive() && !b.isExpired(System.currentTimeMillis()) ? "{b}active"
                                    : (b.getRemovedBy() != null ? "{g}lifted" : "{m}expired");
                            s.sendMessage(Style.fmt("{rail}   {m}#" + b.getId() + " " + TimeUtil.formatDate(b.getCreated(), "yyyy-MM-dd") + " {v}"
                                    + Text.sanitize(b.getReason()) + " {t}by {v}" + plugin.getBans().issuer() + " {m}("
                                    + (b.isPermanent() ? "permanent" : TimeUtil.formatDuration(b.getDurationMs())) + ") " + state));
                        }
                        s.sendMessage(Style.fmt("{rail} {p}&lPunishments & warnings {m}(" + pun.size() + ")"));
                        if (pun.isEmpty()) s.sendMessage(Style.fmt("{rail}   {m}none"));
                        for (PunishmentRecord p : pun) {
                            s.sendMessage(Style.fmt("{rail}   {m}" + TimeUtil.formatDate(p.time, "yyyy-MM-dd HH:mm") + " {a}" + p.type + " {t}by {v}" + p.staff
                                    + (p.automatic ? " {m}(auto)" : "") + " {m}| {t}" + Text.sanitize(p.reason)));
                        }
                        s.sendMessage(Style.footer());
                    }
                });
            }
        });
        return true;
    }

    private boolean spec(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.spec")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        Player staff = (Player) s;
        if (a.length < 2 || a[1].equalsIgnoreCase("off")) {
            if (plugin.getReplays().stop(staff, true) || plugin.getModeration().stopSpectating(staff)) s(s).info("Stopped spectating.");
            else usage(s, "spec <player|off>");
            return true;
        }
        Player target = online(s, a[1]);
        if (target == null) return true;
        if (target.equals(staff)) {
            s(s).error("You cannot spectate yourself.");
            return true;
        }
        plugin.getReplays().stop(staff, false);
        plugin.getModeration().spectate(staff, target);
        Chat.send(s, Style.info("Spectating {v}" + target.getName() + "{t}. Click here or use {v}/wasabi spec off {t}to return."),
                Style.fmt("{a}Click to stop spectating"), "/wasabi spec off", false);
        staff(s, "SPECTATE", target.getName(), "");
        return true;
    }

    private boolean replay(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.replay")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        Player staff = (Player) s;
        if (a.length < 2) return usage(s, "replay <player> [seconds] [speed] [pov]");
        ReplayManager rm = plugin.getReplays();
        String ctl = a[1].toLowerCase(Locale.ROOT);
        if (ctl.equals("stop") || ctl.equals("pause") || ctl.equals("pov") || ctl.equals("restart")
                || ctl.equals("speed") || ctl.equals("controls") || ctl.equals("next") || ctl.equals("back")) {
            boolean ok;
            if (ctl.equals("stop")) {
                ok = rm.stop(staff, true);
                if (ok) s(s).info("Replay stopped.");
            } else if (ctl.equals("pause")) ok = rm.togglePause(staff);
            else if (ctl.equals("pov")) ok = rm.togglePov(staff);
            else if (ctl.equals("restart")) ok = rm.restart(staff);
            else if (ctl.equals("next")) ok = rm.nextFlag(staff);
            else if (ctl.equals("back")) ok = rm.back(staff, a.length > 2 ? Math.max(1, Math.min(30, parseInt(a[2], 5))) : 5);
            else if (ctl.equals("controls")) {
                ok = rm.isPlaying(staff);
                if (ok) rm.controls(staff);
            } else {
                double sp = 1.0;
                try {
                    if (a.length > 2) sp = Double.parseDouble(a[2]);
                } catch (NumberFormatException e) {
                    return usage(s, "replay speed <0.25-4>");
                }
                ok = rm.setSpeed(staff, sp);
            }
            if (!ok) s(s).error("You are not watching a replay.");
            return true;
        }
        int seconds = a.length > 2 ? Math.max(1, Math.min(30, parseInt(a[2], 30))) : 30;
        double speed = 1.0;
        if (a.length > 3) {
            try {
                speed = Double.parseDouble(a[3]);
            } catch (NumberFormatException e) {
                return usage(s, "replay <player> [seconds 1-30] [speed 0.25-4] [pov] [force]");
            }
        }
        boolean pov = false, force = false;
        for (int i = 4; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("pov")) pov = true;
            if (a[i].equalsIgnoreCase("force")) force = true;
        }
        if (a[1].equalsIgnoreCase(staff.getName())) {
            s(s).error("You cannot replay yourself.");
            return true;
        }
        ReplayManager.Recording rec = plugin.getReplays().find(a[1], seconds);
        if (rec == null) {
            s(s).error("No recording of {v}" + a[1] + "{b}. Recordings exist for online players and for players who left in the last 15 minutes.");
            return true;
        }
        if (!rm.confirm(staff, rec, seconds, speed, pov, force)) return true;
        rm.start(staff, rec, speed, pov);
        staff(s, "REPLAY", a[1], seconds + "s at " + speed + "x");
        return true;
    }

    private boolean bot(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.bot")) return true;
        if (a.length < 2) return usage(s, "bot <player>");
        Player p = online(s, a[1]);
        if (p == null) return true;
        String why = plugin.getBots().start(p, s instanceof Player ? (Player) s : null);
        if (why != null) {
            s(s).error(why);
            return true;
        }
        s(s).info("Bot test started on {v}" + p.getName() + "{t}. A hidden fake player circles behind them; the result arrives in a few seconds.");
        staff(s, "BOT-TEST", p.getName(), "");
        return true;
    }

    private boolean banwave(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.ban")) return true;
        dev.wasabi.punishment.BanWaveManager bw = plugin.getBanWaves();
        if (a.length >= 2 && a[1].equalsIgnoreCase("run")) {
            int n = bw.run();
            s(s).info("Ban wave executed: {v}" + n + " {t}player" + (n == 1 ? "" : "s") + " banned.");
            staff(s, "BAN-WAVE", "-", n + " banned");
            return true;
        }
        if (a.length >= 3 && a[1].equalsIgnoreCase("remove")) {
            for (dev.wasabi.punishment.BanWaveManager.Entry e : bw.entries()) {
                if (e.name.equalsIgnoreCase(a[2])) {
                    bw.remove(e.uuid);
                    s(s).info("{v}" + e.name + " {t}was removed from the ban wave.");
                    staff(s, "BAN-WAVE-REMOVE", e.name, "");
                    return true;
                }
            }
            s(s).error("{v}" + a[2] + " {b}is not queued.");
            return true;
        }
        List<dev.wasabi.punishment.BanWaveManager.Entry> q = bw.entries();
        s.sendMessage(Style.header("Ban wave"));
        s.sendMessage(Style.row("Status", bw.enabled() ? "{g}enabled {m}(automatic bans are queued)" : "{m}disabled {t}(automatic bans are immediate)"));
        s.sendMessage(Style.row("Queued", q.size() + (q.isEmpty() || bw.nextWave() <= 0 ? ""
                : " {m}| {t}next wave in {v}" + TimeUtil.formatDuration(Math.max(0, bw.nextWave() - System.currentTimeMillis())))));
        if (bw.lastWaveAt() > 0) s.sendMessage(Style.row("Last wave", bw.lastWaveSize() + " {t}banned {m}" + TimeUtil.formatDuration(System.currentTimeMillis() - bw.lastWaveAt()) + " ago"));
        for (dev.wasabi.punishment.BanWaveManager.Entry e : q) {
            Chat.send(s, Style.fmt("{rail} {b}\u25a0 {v}" + e.name + " {m}" + e.check + " {m}" + "\u00b7" + " {t}"
                            + TimeUtil.formatDuration(System.currentTimeMillis() - e.queuedAt) + " ago"),
                    Style.fmt("{t}Click to remove {v}" + e.name + " {t}from the wave"), "/wasabi banwave remove " + e.name, false);
        }
        if (!q.isEmpty()) {
            Chat.send(s, Style.fmt("{rail} {m}[{b}Run the wave now{m}]"), Style.fmt("{t}Ban everyone queued right now"), "/wasabi banwave run", false);
        }
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean stats(CommandSender s) {
        if (!perm(s, "wasabi.command.status")) return true;
        long now = System.currentTimeMillis();
        int day = 0, week = 0, auto = 0;
        for (dev.wasabi.storage.BanRecord b : plugin.getBans().activeBans()) {
            long age = now - b.getCreated();
            if (age <= 86_400_000L) day++;
            if (age <= 7 * 86_400_000L) {
                week++;
                if (b.isAutomatic()) auto++;
            }
        }
        int mitigated = 0;
        for (PlayerData d : plugin.getPlayers().all()) if (plugin.getMitigation().isMitigated(d)) mitigated++;
        s.sendMessage(Style.header("Statistics"));
        s.sendMessage(Style.row("Uptime", TimeUtil.formatDuration(now - plugin.getAlerts().getEnabledAt())));
        s.sendMessage(Style.row("Flags", plugin.getAlerts().getTotalFlags() + " {m}since enable"));
        List<String> top = new ArrayList<String>();
        for (Map.Entry<String, Long> e : plugin.getAlerts().topFlags(4)) top.add("{v}" + e.getKey() + " {m}" + e.getValue());
        if (!top.isEmpty()) s.sendMessage(Style.row("Most flagged", String.join("{m}, ", top)));
        s.sendMessage(Style.row("Bans", day + " {t}in 24h {m}" + "\u00b7" + " {v}" + week + " {t}in 7 days {m}(" + auto
                + " automatic; active bans only)"));
        dev.wasabi.punishment.BanWaveManager bw = plugin.getBanWaves();
        s.sendMessage(Style.row("Ban wave", bw.enabled() ? bw.entries().size() + " {t}queued" : "{m}disabled"));
        s.sendMessage(Style.row("Mitigated now", mitigated + " {t}player" + (mitigated == 1 ? "" : "s")));
        s.sendMessage(Style.row("Bot tests", plugin.getBots().getStarted() + " {t}run {m}" + "\u00b7" + " {v}"
                + plugin.getBots().getCaught() + " {t}caught"));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean checks(CommandSender s, String[] a) {
        if (a.length >= 3) return toggleCheck(s, a);
        if (!perm(s, "wasabi.command.status")) return true;
        if (a.length == 2) {
            Check c = plugin.getDetection().getCheck(a[1]);
            if (c != null) {
                checkInfo(s, c);
                return true;
            }
            Player p = plugin.getServer().getPlayerExact(a[1]);
            if (p == null) p = plugin.getServer().getPlayer(a[1]);
            if (p == null) {
                s(s).error("No check or online player named {v}" + a[1] + "{b}.");
                return true;
            }
            PlayerData d = data(s, p);
            if (d != null) playerChecks(s, p, d);
            return true;
        }
        s.sendMessage(Style.header("Checks"));
        for (CheckCategory cat : CheckCategory.values()) {
            List<BaseComponent> row = new ArrayList<BaseComponent>();
            row.add(plain("{rail} {p}" + cat.getDisplay() + "{m}: "));
            boolean any = false;
            for (Check c : plugin.getDetection().getChecks()) {
                if (c.getCategory() != cat) continue;
                if (any) row.add(plain("{m}, "));
                any = true;
                row.add(Chat.part(Style.fmt(checkColor(c) + c.getName()), checkHover(c), "/wasabi checks " + c.getName(), false));
            }
            if (any) Chat.send(s, row.toArray(new BaseComponent[0]));
        }
        s.sendMessage(Style.fmt("{rail} {g}enabled  {w}silent  {a}&oexperimental{r}  {b}disabled  {m}(hover or click a check)".replace("{r}", "&r")));
        s.sendMessage(Style.footer());
        return true;
    }

    private static String checkColor(Check c) {
        if (!c.isEnabled()) return "{b}";
        if (c.getSettings().silent) return "{w}";
        if (c.getSettings().experimental) return "{a}&o";
        return "{g}";
    }

    private static String typeLetters(Check c) {
        StringBuilder sb = new StringBuilder();
        for (Check.Type t : c.getTypes()) {
            if (sb.length() > 0) sb.append("{m}, {v}");
            sb.append(t.letter).append(c.typeEnabled(t.letter) ? "" : "{b}*{v}");
        }
        return sb.toString();
    }

    private String checkHover(Check c) {
        CheckSettings st = c.getSettings();
        return Style.fmt("{p}" + c.getName() + " {m}(" + c.getCategory().getDisplay() + ")\n{t}" + c.getDescription()
                + (c.getTypes().isEmpty() ? "" : "\n{t}Types: {v}" + typeLetters(c))
                + "\n\n{t}Enabled: " + Style.onOff(c.isEnabled()) + "\n{t}Silent: " + Style.yesNo(st.silent)
                + "\n{t}Experimental: " + Style.yesNo(st.experimental) + "\n{t}Alert at {v}" + Text.fmt(st.alertThreshold)
                + "{t}, escalated at {v}" + Text.fmt(st.escalatedThreshold) + "\n\n{a}Click for details");
    }

    private void checkInfo(CommandSender s, Check c) {
        CheckSettings st = c.getSettings();
        s.sendMessage(Style.header(c.getName()));
        s.sendMessage(Style.fmt("{rail} {t}" + c.getDescription() + " {m}(" + c.getCategory().getDisplay() + ")"));
        s.sendMessage(Style.row("Enabled", Style.onOff(c.isEnabled())));
        s.sendMessage(Style.row("Silent", Style.yesNo(st.silent) + "  {t}Experimental: " + Style.yesNo(st.experimental)
                + "  {t}Mitigation: " + Style.yesNo(st.mitigation)));
        s.sendMessage(Style.row("Thresholds", "alert {v}" + Text.fmt(st.alertThreshold) + " {t}escalated {v}" + Text.fmt(st.escalatedThreshold)
                + " {t}max {v}" + Text.fmt(st.maxVl)));
        s.sendMessage(Style.row("Decay", Text.fmt(st.decayAmount) + " VL every " + st.decayIntervalMs / 1000 + "s"));
        s.sendMessage(Style.row("Punishments", st.punishments.isEmpty() ? "{m}none" : st.punishments.toString()));
        s.sendMessage(Style.row("Bypass permission", "{m}" + c.getBypassPermission()));
        if (!c.getTypes().isEmpty()) {
            s.sendMessage(Style.fmt("{rail} {t}Types {m}(each a different way to cheat or bypass; off with options.disabled-types)"));
            for (Check.Type t : c.getTypes()) {
                boolean on = c.typeEnabled(t.letter);
                Chat.send(s, Style.fmt("{rail}   " + (on ? "{g}" : "{b}&m") + c.getName() + " (" + t.letter + ")" + (on ? "" : "&r")
                                + " {p}" + t.name + " {m}" + t.description),
                        Style.fmt("{p}" + c.getName() + " (" + t.letter + ") {m}" + t.name + "\n{t}" + t.description
                                + "\n\n{t}State: " + (on ? "{g}enabled" : "{b}disabled")), null, false);
            }
        }
        if (s instanceof Player && has(s, "wasabi.admin")) {
            List<BaseComponent> row = new ArrayList<BaseComponent>();
            row.add(plain("{rail} "));
            row.add(c.isEnabled() ? button("Disable", "{b}", "{t}Turn this check off", "/wasabi checks " + c.getName() + " off", false)
                    : button("Enable", "{g}", "{t}Turn this check on", "/wasabi checks " + c.getName() + " on", false));
            row.add(st.silent ? button("Unsilence", "{a}", "{t}Mitigate and punish again", "/wasabi checks " + c.getName() + " unsilent", false)
                    : button("Silence", "{w}", "{t}Only detect and alert", "/wasabi checks " + c.getName() + " silent", false));
            Chat.send(s, row.toArray(new BaseComponent[0]));
        }
        s.sendMessage(Style.footer());
    }

    private void playerChecks(CommandSender s, Player p, PlayerData d) {
        s.sendMessage(Style.header("Checks of " + p.getName()));
        int active = 0, bypassed = 0;
        for (CheckCategory cat : CheckCategory.values()) {
            List<BaseComponent> row = new ArrayList<BaseComponent>();
            row.add(plain("{rail} {p}" + cat.getDisplay() + "{m}: "));
            boolean any = false;
            for (Check c : plugin.getDetection().getChecks()) {
                if (c.getCategory() != cat) continue;
                if (any) row.add(plain("{m}, "));
                any = true;
                boolean bypass = d.isBypassing(c.getId());
                ViolationRecord r = d.violationIfPresent(c.getId());
                double vl = r == null ? 0 : r.vl;
                String color;
                String state;
                if (!c.isEnabled()) {
                    color = "{m}&m";
                    state = "{b}disabled";
                } else if (bypass) {
                    color = "{m}&o";
                    state = "{w}bypassed {m}(" + c.getBypassPermission() + ")";
                    bypassed++;
                } else {
                    color = vl > 0 ? Style.vlColor(vl, c.getSettings().alertThreshold, c.getSettings().escalatedThreshold) : "{g}";
                    state = "{g}active";
                    active++;
                }
                String label = color + c.getName() + (vl >= 0.5 && c.isEnabled() && !bypass ? " {v}" + Math.round(vl) : "");
                row.add(Chat.part(Style.fmt(label), Style.fmt("{p}" + c.getName() + "\n{t}State: " + state + "\n{t}VL: {v}"
                        + Text.fmt(Math.round(vl * 10) / 10.0) + (r == null ? "" : "\n{t}Flags this session: {v}" + r.flagsThisSession)),
                        "/wasabi checks " + c.getName(), false));
            }
            if (any) Chat.send(s, row.toArray(new BaseComponent[0]));
        }
        s.sendMessage(Style.row("Active", "{g}" + active + " {t}checks" + (bypassed > 0 ? " {m}| {w}" + bypassed + " bypassed" : "")));
        s.sendMessage(Style.footer());
    }

    private boolean toggleCheck(CommandSender s, String[] a) {
        Check c = plugin.getDetection().getCheck(a[1]);
        if (c == null) {
            if (!perm(s, "wasabi.command.status")) return true;
            s(s).error("Unknown check {v}" + a[1]);
            return true;
        }
        String op = a[2].toLowerCase(Locale.ROOT);
        String base = "checks." + c.getCategory().configKey() + "." + c.getName().toLowerCase(Locale.ROOT) + ".";
        String key;
        boolean value;
        switch (op) {
            case "on": key = "enabled"; value = true; break;
            case "off": key = "enabled"; value = false; break;
            case "silent": key = "silent"; value = true; break;
            case "unsilent": key = "silent"; value = false; break;
            default: return usage(s, "checks <check> <on|off|silent|unsilent>");
        }
        if (key.equals("enabled") && !perm(s, "wasabi.admin")) return true;
        if (key.equals("silent") && !s.hasPermission(c.getSilentPermission()) && !s.hasPermission("wasabi.admin")) {
            msg(s, "no-permission");
            return true;
        }
        try {
            cfg().setAndSave(base + key, value);
        } catch (IOException e) {
            plugin.getLog().error("Saving config.yml", e);
            s(s).error("Could not save config.yml: " + e.getMessage());
            return true;
        }
        c.setSettings(key.equals("enabled") ? c.getSettings().withEnabled(value) : c.getSettings().withSilent(value));
        String what = key.equals("enabled") ? (value ? "{g}enabled" : "{b}disabled") : (value ? "{w}silent" : "{g}no longer silent");
        s(s).info("{a}" + c.getName() + " {t}is now " + what + "{t}.");
        staff(s, "CHECK_" + key.toUpperCase(Locale.ROOT), c.getName(), String.valueOf(value));
        return true;
    }

    private boolean clear(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.clear")) return true;
        if (a.length < 2) return usage(s, "clear <player> [check]");
        Player p = online(s, a[1]);
        if (p == null) return true;
        PlayerData d = data(s, p);
        if (d == null) return true;
        Check c = null;
        if (a.length > 2) {
            c = plugin.getDetection().getCheck(a[2]);
            if (c == null) {
                s(s).error("Unknown check {v}" + a[2]);
                return true;
            }
        }
        plugin.getViolations().clear(d, c);
        s(s).ok("Cleared " + (c == null ? "all violations" : c.getName()) + " of {v}" + p.getName() + "{g}.");
        staff(s, "CLEAR", p.getName(), c == null ? "all" : c.getName());
        return true;
    }

    private boolean kick(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.kick")) return true;
        if (a.length < 2) return usage(s, "kick <player> [reason]");
        Player p = online(s, a[1]);
        if (p == null) return true;
        if (p.hasPermission("wasabi.admin") && !has(s, "wasabi.admin")) {
            s(s).error("You cannot kick an administrator.");
            return true;
        }
        String reason = a.length > 2 ? Text.join(a, 2) : cfg().str("punishments.default-kick-reason", "Kicked by staff");
        if (plugin.getPunishments().kick(p, reason, s.getName(), false, false)) {
            s(s).ok("Kicking {v}" + p.getName() + "{g}: {v}" + reason);
            staff(s, "KICK", p.getName(), reason);
        } else {
            s(s).warn(p.getName() + " is already being kicked.");
        }
        return true;
    }

    private boolean ban(final CommandSender s, final String[] a) {
        if (!perm(s, "wasabi.command.ban")) return true;
        if (a.length < 2) return usage(s, "ban <player> [duration|perm] [reason]");
        long duration = -1;
        int reasonStart = 2;
        if (a.length > 2 && (TimeUtil.isDuration(a[2]) || a[2].equalsIgnoreCase("perm") || a[2].equalsIgnoreCase("permanent"))) {
            duration = TimeUtil.parseDuration(a[2]);
            reasonStart = 3;
        }
        if (duration == -1 && !has(s, "wasabi.command.ban.permanent")
                && cfg().bool("ban-system.permanent-requires-permission", false)) {
            s(s).error("You may only issue temporary bans.");
            return true;
        }
        final long dur = duration;
        final String reason = a.length > reasonStart ? Text.join(a, reasonStart) : cfg().str("punishments.default-ban-reason", "Banned by staff");
        resolve(s, a[1], new Consumer<Object[]>() {
            @Override
            public void accept(Object[] r) {
                UUID uuid = (UUID) r[0];
                String name = (String) r[1];
                Player target = plugin.getServer().getPlayer(uuid);
                if (target != null && target.hasPermission("wasabi.admin") && !has(s, "wasabi.admin")) {
                    s(s).error("You cannot ban an administrator.");
                    return;
                }
                BanManager.Result res = plugin.getBans().ban(uuid, name, reason, dur, s.getName(), false);
                String len = dur == -1 ? "permanently" : "for " + TimeUtil.formatDuration(dur);
                switch (res) {
                    case SUCCESS:
                        s(s).ok("Banned {v}" + name + " {g}" + len + "{g}: {v}" + reason);
                        staff(s, "BAN", name, (dur == -1 ? "permanent" : TimeUtil.formatDuration(dur)) + " - " + reason);
                        break;
                    case ALREADY_BANNED:
                        s(s).warn(name + " is already banned. Unban first to change the ban.");
                        break;
                    default:
                        s(s).warn("The ban was cancelled by another plugin.");
                        break;
                }
            }
        });
        return true;
    }

    private boolean unban(final CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.unban")) return true;
        if (a.length < 2) return usage(s, "unban <player>");
        resolve(s, a[1], new Consumer<Object[]>() {
            @Override
            public void accept(Object[] r) {
                UUID uuid = (UUID) r[0];
                String name = (String) r[1];
                if (plugin.getBans().unban(uuid, s.getName())) {
                    s(s).ok("Unbanned {v}" + name + "{g}.");
                    staff(s, "UNBAN", name, "");
                } else {
                    s(s).warn(name + " is not banned.");
                }
            }
        });
        return true;
    }

    private boolean bans(CommandSender s) {
        if (!perm(s, "wasabi.command.unban")) return true;
        List<BanRecord> list = new ArrayList<BanRecord>(plugin.getBans().activeBans());
        list.sort(new Comparator<BanRecord>() {
            @Override
            public int compare(BanRecord x, BanRecord y) {
                return Long.compare(y.getCreated(), x.getCreated());
            }
        });
        s.sendMessage(Style.header("Active bans {m}(" + list.size() + ")"));
        if (list.isEmpty()) s.sendMessage(Style.fmt("{rail} {m}No active bans."));
        long now = System.currentTimeMillis();
        for (int i = 0; i < Math.min(20, list.size()); i++) {
            BanRecord b = list.get(i);
            String len = b.isPermanent() ? "{b}permanent" : "{w}" + TimeUtil.formatDuration(b.getRemainingMs(now)) + " left";
            Chat.send(s, Style.fmt("{rail} {v}" + b.getName() + " {m}- {t}" + Text.sanitize(b.getReason()) + " {m}(" + len + "{m})"),
                    Style.fmt("{p}Ban #" + b.getId() + "\n{t}Issued by: {v}" + plugin.getBans().issuer() + "\n{t}Date: {v}"
                            + TimeUtil.formatDate(b.getCreated(), "yyyy-MM-dd HH:mm") + "\n\n{a}Click to unban"), "/wasabi unban " + b.getName(), true);
        }
        if (list.size() > 20) s.sendMessage(Style.fmt("{rail} {m}... and " + (list.size() - 20) + " more"));
        s.sendMessage(Style.footer());
        return true;
    }

    private boolean freeze(CommandSender s, String[] a, int offset) {
        if (!perm(s, "wasabi.command.freeze")) return true;
        if (a.length <= offset) {
            s(s).error("Usage: {v}/freeze <player>");
            return true;
        }
        Player p = online(s, a[offset]);
        if (p == null) return true;
        if (p.hasPermission("wasabi.admin") && !has(s, "wasabi.admin")) {
            s(s).error("You cannot freeze an administrator.");
            return true;
        }
        if (plugin.getModeration().freeze(p, s)) staff(s, "FREEZE", p.getName(), "");
        else s(s).warn(p.getName() + " is already frozen (or the freeze was cancelled).");
        return true;
    }

    private boolean thaw(final CommandSender s, String[] a, int offset) {
        if (!perm(s, "wasabi.command.thaw")) return true;
        if (a.length <= offset) {
            s(s).error("Usage: {v}/thaw <player>");
            return true;
        }
        resolve(s, a[offset], new Consumer<Object[]>() {
            @Override
            public void accept(Object[] r) {
                if (plugin.getModeration().thaw((UUID) r[0], (String) r[1], s)) staff(s, "THAW", (String) r[1], "");
                else s(s).warn(r[1] + " is not frozen.");
            }
        });
        return true;
    }

    private boolean warn(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.warn")) return true;
        if (a.length < 3) return usage(s, "warn <player> <message>");
        Player p = online(s, a[1]);
        if (p == null) return true;
        String message = Text.join(a, 2);
        plugin.getModeration().warn(p, s, message);
        s(s).ok("Warned {v}" + p.getName() + "{g}: {v}" + Text.sanitize(message));
        staff(s, "WARN", p.getName(), message);
        return true;
    }

    private boolean gui(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.command.gui")) return true;
        if (!(s instanceof Player)) {
            msg(s, "players-only");
            return true;
        }
        if (a.length > 1) {
            Player target = online(s, a[1]);
            if (target != null) plugin.getGui().openPlayer((Player) s, target.getUniqueId());
        } else {
            plugin.getGui().openMain((Player) s, 0);
        }
        return true;
    }

    private boolean reload(CommandSender s) {
        if (!perm(s, "wasabi.admin")) return true;
        List<String> problems = plugin.reload();
        if (problems.isEmpty()) s(s).ok("Configuration reloaded.");
        else {
            s(s).warn("Configuration reloaded with " + problems.size() + " problem(s):");
            for (String p : problems) s.sendMessage(Style.fmt("   {m}- {w}" + p));
        }
        staff(s, "RELOAD", null, problems.size() + " problems");
        return true;
    }

    private boolean mode(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.admin")) return true;
        if (a.length < 2) {
            boolean alertsOnly = cfg().alertsOnly();
            s(s).info("Current mode: " + (alertsOnly ? "{w}alerts only" : "{g}enforcement"));
            if (s instanceof Player) {
                Chat.send(s, new BaseComponent[]{plain(" "),
                        button("Alerts only", "{w}", "{t}Detect and alert, never punish automatically", "/wasabi mode alerts", false),
                        button("Enforcement", "{b}", "{t}Run the configured punishment ladders", "/wasabi mode enforcement", false)});
            }
            return true;
        }
        boolean alertsOnly;
        if (a[1].equalsIgnoreCase("alerts")) alertsOnly = true;
        else if (a[1].equalsIgnoreCase("enforcement")) alertsOnly = false;
        else return usage(s, "mode <alerts|enforcement>");
        try {
            cfg().setAndSave("general.alerts-only", alertsOnly);
        } catch (IOException e) {
            plugin.getLog().error("Saving config.yml", e);
            s(s).error("Could not save config.yml: " + e.getMessage());
            return true;
        }
        s(s).ok("Mode set to " + (alertsOnly ? "{w}alerts only" : "{b}enforcement") + "{g}.");
        staff(s, "MODE", null, alertsOnly ? "alerts" : "enforcement");
        return true;
    }

    /** Configuration profiles: copies of config.yml stored in plugins/Wasabi/profiles/. */
    private boolean profile(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.admin")) return true;
        File dir = new File(plugin.getDataFolder(), "profiles");
        if (a.length < 2 || a[1].equalsIgnoreCase("list")) {
            String[] names = dir.list();
            List<String> list = new ArrayList<String>();
            if (names != null) for (String n : names) if (n.endsWith(".yml")) list.add(n.substring(0, n.length() - 4));
            Collections.sort(list);
            s(s).info("Profiles: {v}" + (list.isEmpty() ? "none" : String.join("{m}, {v}", list)));
            return true;
        }
        if (a.length < 3) return usage(s, "profile <save|load> <name>");
        String name = a[2].replaceAll("[^A-Za-z0-9_-]", "");
        if (name.isEmpty()) return usage(s, "profile <save|load> <name>");
        File profile = new File(dir, name + ".yml");
        File config = cfg().getFile();
        try {
            if (a[1].equalsIgnoreCase("save")) {
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                java.nio.file.Files.copy(config.toPath(), profile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                s(s).ok("Saved the current configuration as profile {v}" + name + "{g}.");
                staff(s, "PROFILE_SAVE", null, name);
            } else if (a[1].equalsIgnoreCase("load")) {
                if (!profile.isFile()) {
                    s(s).error("No profile named {v}" + name);
                    return true;
                }
                org.bukkit.configuration.file.YamlConfiguration test = new org.bukkit.configuration.file.YamlConfiguration();
                test.load(profile);
                File backup = new File(plugin.getDataFolder(), "config.yml.bak");
                java.nio.file.Files.copy(config.toPath(), backup.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                java.nio.file.Files.copy(profile.toPath(), config.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                List<String> problems = plugin.reload();
                s(s).ok("Loaded profile {v}" + name + " {g}(previous config saved as config.yml.bak)"
                        + (problems.isEmpty() ? "" : " {w}- " + problems.size() + " problem(s), see console"));
                staff(s, "PROFILE_LOAD", null, name);
            } else {
                return usage(s, "profile <list|save|load> [name]");
            }
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException e) {
            plugin.getLog().error("Profile " + a[1] + " " + name, e);
            s(s).error("Profile operation failed: " + e.getMessage());
        }
        return true;
    }

    private boolean dump(CommandSender s, String[] a) {
        if (!perm(s, "wasabi.admin")) return true;
        if (a.length < 2) return usage(s, "dump <player>");
        Player p = online(s, a[1]);
        if (p == null) return true;
        PlayerData d = data(s, p);
        if (d == null) return true;
        plugin.getPunishments().writeEvidenceNow(d, null, "manual dump by " + s.getName());
        s(s).ok("Evidence of {v}" + p.getName() + " {g}is being written to {v}logs/evidence/{g}.");
        staff(s, "DUMP", p.getName(), "");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("staff") || name.equals("reports")) return Collections.emptyList();
        if (name.equals("report")) {
            if (args.length == 1) {
                List<String> l = new ArrayList<String>();
                for (Player p : plugin.getServer().getOnlinePlayers()) {
                    if (!plugin.getVanish().isVanished(p) && p.getName().toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))) l.add(p.getName());
                }
                return l;
            }
            if (args.length == 2) {
                List<String> l = new ArrayList<String>();
                for (dev.wasabi.moderation.ReportManager.Reason r : plugin.getReports().reasons()) l.add(r.name.replace(" ", ""));
                return filter(l, args[1]);
            }
            return Collections.emptyList();
        }
        if (name.equals("freeze") || name.equals("thaw") || name.equals("vanish")) {
            return args.length == 1 ? players(args[0]) : Collections.<String>emptyList();
        }
        if (args.length == 1) return filter(Arrays.asList(SUBCOMMANDS), args[0]);
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            switch (sub) {
                case "bot": return players(args[1]);
                case "banwave": return filter(Arrays.asList("run", "remove"), args[1]);
                case "tp": return players(args[1]);
                case "reports": return filter(Arrays.asList("all"), args[1]);
                case "report": return filter(Arrays.asList("open", "info", "claim", "accept", "deny"), args[1]);
                case "flags": return players(args[1]);
                case "chat": return filter(Arrays.asList("all", "escalated", "none"), args[1]);
                case "ml": return filter(Arrays.asList("status", "label", "unlabel", "train", "model", "share"), args[1]);
                case "calibrate": return filter(Arrays.asList("apply"), args[1]);
                case "fingerprint": case "signature": return players(args[1]);
                case "inspect": {
                    List<String> o = new ArrayList<String>(Arrays.asList("off"));
                    o.addAll(players(args[1]));
                    return filter(o, args[1]);
                }
                case "evidence": {
                    List<String> o = new ArrayList<String>(Arrays.asList("list", "verify"));
                    o.addAll(players(args[1]));
                    return filter(o, args[1]);
                }
                case "alerts": return filter(Arrays.asList("on", "off"), args[1]);
                case "checks": {
                    List<String> l = checkNames();
                    l.addAll(players(""));
                    return filter(l, args[1]);
                }
                case "mode": return filter(Arrays.asList("alerts", "enforcement"), args[1]);
                case "profile": return filter(Arrays.asList("list", "save", "load"), args[1]);
                case "help": return filter(Arrays.asList("1", "2", "3"), args[1]);
                case "spec": {
                    List<String> l = players(args[1]);
                    if ("off".startsWith(args[1].toLowerCase(Locale.ROOT))) l.add("off");
                    return l;
                }
                case "replay": {
                    List<String> l = players(args[1]);
                    for (String c : new String[]{"stop", "pause", "pov", "restart", "speed", "controls", "next", "back"}) {
                        if (c.startsWith(args[1].toLowerCase(Locale.ROOT))) l.add(c);
                    }
                    return l;
                }
                case "unban": {
                    List<String> l = new ArrayList<String>();
                    for (BanRecord b : plugin.getBans().activeBans()) l.add(b.getName());
                    return filter(l, args[1]);
                }
                case "hud": case "verbose": case "notify": case "reload": case "bans":
                    return Collections.emptyList();
                default:
                    return players(args[1]);
            }
        }
        if (args.length == 3) {
            switch (sub) {
                case "checks": return filter(Arrays.asList("on", "off", "silent", "unsilent"), args[2]);
                case "report": {
                    return filter(plugin.getReports().openIds(), args[2]);
                }
                case "banwave": {
                    List<String> l = new ArrayList<String>();
                    for (dev.wasabi.punishment.BanWaveManager.Entry e : plugin.getBanWaves().entries()) l.add(e.name);
                    return filter(l, args[2]);
                }
                case "clear": return filter(checkNames(), args[2]);
                case "calibrate": return args[1].equalsIgnoreCase("apply") ? filter(Arrays.asList("reach", "cps"), args[2]) : Collections.<String>emptyList();
                case "ml": return args[1].equalsIgnoreCase("label") || args[1].equalsIgnoreCase("unlabel") ? players(args[2])
                        : args[1].equalsIgnoreCase("share") ? filter(Arrays.asList("on", "off"), args[2]) : Collections.<String>emptyList();
                case "ban": return filter(Arrays.asList("30m", "1h", "1d", "7d", "30d", "perm"), args[2]);
                case "replay": return args[1].equalsIgnoreCase("speed") ? filter(Arrays.asList("0.25", "0.5", "1", "2", "4"), args[2])
                        : filter(Arrays.asList("10", "20", "30"), args[2]);
                case "profile": {
                    String[] names = new File(plugin.getDataFolder(), "profiles").list();
                    List<String> l = new ArrayList<String>();
                    if (names != null) for (String n : names) if (n.endsWith(".yml")) l.add(n.substring(0, n.length() - 4));
                    return filter(l, args[2]);
                }
                default: return Collections.emptyList();
            }
        }
        if (args.length == 4 && sub.equals("replay")) return filter(Arrays.asList("0.5", "1", "2"), args[3]);
        if (args.length >= 5 && sub.equals("replay")) return filter(Arrays.asList("pov", "free", "force"), args[args.length - 1]);
        return Collections.emptyList();
    }

    private List<String> checkNames() {
        List<String> l = new ArrayList<String>();
        for (Check c : plugin.getDetection().getChecks()) l.add(c.getName());
        return l;
    }

    private List<String> players(String prefix) {
        List<String> l = new ArrayList<String>();
        for (Player p : plugin.getServer().getOnlinePlayers()) l.add(p.getName());
        return filter(l, prefix);
    }

    private static List<String> filter(List<String> options, String prefix) {
        List<String> out = new ArrayList<String>();
        String p = prefix.toLowerCase(Locale.ROOT);
        for (String o : options) if (o.toLowerCase(Locale.ROOT).startsWith(p)) out.add(o);
        return out;
    }
}
