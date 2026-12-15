package dev.wasabi.alerts;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Flag;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Chat;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.ViolationRecord;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Staff-only alert delivery. Every recipient is checked against the configured permission (default
 * {@code wasabi.alerts}) at send time, and nothing is ever broadcast server-wide. Main thread only.
 * <p>
 * Repeated flags of the same check are grouped: at most one alert per player and check per
 * {@code alerts.cooldown-ms}; the next alert reports how many flags were grouped into it. Crossing the escalated
 * threshold always alerts immediately.
 */
public final class AlertManager {

    /** Alert grouping state of one player + check. */
    private static final class Group {
        long lastAlert;
        int grouped;
    }

    private final Wasabi plugin;
    private final Map<String, Group> groups = new HashMap<String, Group>();
    /** Flags per check since the plugin was enabled (for /wasabi stats). */
    private final Map<String, long[]> flagCounts = new HashMap<String, long[]>();
    private long totalFlags;
    private final long enabledAt = System.currentTimeMillis();

    public AlertManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public void handleFlag(Flag f, ViolationRecord rec) {
        WasabiConfig c = plugin.getConfiguration();
        totalFlags++;
        long[] n = flagCounts.get(f.check.getName());
        if (n == null) flagCounts.put(f.check.getName(), n = new long[1]);
        n[0]++;
        CheckSettings s = f.check.getSettings();
        Map<String, String> ph = placeholders(f, rec.vl);
        String tags = (s.experimental ? c.str("alerts.experimental-tag", " &8[EXP]") : "")
                + (s.silent ? c.str("alerts.silent-tag", " &8[SILENT]") : "")
                + (f.reliable ? "" : c.str("alerts.unreliable-tag", " &8[LAG]"));
        ph.put("tags", tags);

        verbose(f, ph, c);
        plugin.getHud().onFlag(f.data.getName(), f.check.getName(), rec.vl, s.alertThreshold, s.escalatedThreshold, s.experimental);
        plugin.getMitigation().onFlag(f.data, f.check, rec.vl);
        plugin.getBots().onFlag(f.data, f.check, rec.vl);

        if (s.experimental && !c.bool("alerts.alert-experimental", false)) return;
        if (!c.bool("alerts.enabled", true) || rec.vl < s.alertThreshold) {
            if (c.bool("alerts.console-all-flags", false)) console(ph, false);
            return;
        }
        boolean escalated = rec.vl >= s.escalatedThreshold;
        boolean firstEscalation = escalated && !rec.escalatedAlerted;
        String key = f.data.getUuid() + ":" + f.check.getName();
        Group g = groups.get(key);
        if (g == null) {
            if (groups.size() > 10000) groups.clear();
            g = new Group();
            groups.put(key, g);
        }
        long now = System.currentTimeMillis();
        if (!firstEscalation && now - g.lastAlert < c.lng("alerts.cooldown-ms", 2500)) {
            g.grouped++;
            return;
        }
        int grouped = g.grouped;
        g.grouped = 0;
        g.lastAlert = now;
        if (firstEscalation) rec.escalatedAlerted = true;
        ph.put("grouped", Integer.toString(grouped));
        ph.put("level", escalated ? "Escalated" : "Standard");

        String format = escalated
                ? c.str("alerts.escalated-format", "&8&l[ &2&lWasabi &8&l] &l&r» &2%player% &rflagged &2%check% &r&l(x%vl%)%tags%")
                : c.str("alerts.format", "&8&l[ &2&lWasabi &8&l] &l&r» &2%player% &rflagged &2%check% &r&l(x%vl%)%tags%");
        String message = Text.color(Text.replace(format, ph));
        String hover = null;
        if (c.bool("alerts.hover-enabled", true)) {
            List<String> lines = c.list("alerts.hover");
            if (!lines.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.contains("%grouped%") && grouped == 0) continue;
                    if (line.contains("%type_name%") && ph.get("type_plain").isEmpty()) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(Style.fmt(Text.replace(line, ph)));
                }
                hover = sb.toString();
            }
        }
        String click = Text.replace(c.str("alerts.click-command", "/wasabi gui %player%"), ph);
        Sound sound = firstEscalation ? WasabiConfig.resolveSound(c.str("alerts.escalated-sound", "NOTE_PLING")) : null;
        String perm = c.str("alerts.permission", "wasabi.alerts");
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (!p.hasPermission(perm)) continue;
            PlayerData sd = plugin.getPlayers().get(p);
            if (sd != null && !sd.alertsEnabled) continue;
            StaffPrefs.ChatLevel level = plugin.getPrefs().chatLevel(p.getUniqueId());
            if (level == StaffPrefs.ChatLevel.NONE || (level == StaffPrefs.ChatLevel.ESCALATED && !escalated)) continue;
            Chat.send(p, message, hover, click.isEmpty() ? null : click, false);
            if (sound != null) p.playSound(p.getLocation(), sound, 0.6F, 1.6F);
        }
        if (c.bool("alerts.console", true)) console(ph, escalated);
    }

    /** Per-staff verbose: every flag, one short line, details in the hover. */
    private void verbose(Flag f, Map<String, String> ph, WasabiConfig c) {
        if (!c.bool("verbose.enabled", true)) return;
        String perm = c.str("verbose.permission", "wasabi.verbose");
        String line = null, hover = null;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            PlayerData sd = plugin.getPlayers().get(p);
            if (sd == null || !sd.verboseEnabled || !p.hasPermission(perm)) continue;
            if (line == null) {
                line = Style.fmt(Text.replace(c.str("verbose.format",
                        "&8[&2Wasabi&8] &2%player% &fflagged &2%check% &f(VL: &2%vl_exact%&f) &8| &fPing: %ping_colored% &8| &fTPS: %tps_colored% &8| &fX: &2%x% &fY: &2%y% &fZ: &2%z%%tags%"), ph));
                hover = Style.fmt("{brand} {t}&l" + ph.get("check") + "\n{m}" + ph.get("category") + " {bullet} " + ph.get("description")
                        + "\n\n{rail} {t}" + ph.get("info_wrapped") + "\n{rail} {t}Reliable {m}{arrow} {v}" + ph.get("reliable")
                        + "\n\n{m}{arrow} {a}Click to open the player panel");
            }
            Chat.send(p, line, hover, "/wasabi gui " + ph.get("player"), false);
        }
    }

    private void console(Map<String, String> ph, boolean escalated) {
        plugin.getLogger().info(Text.strip(Text.color(Text.replace(
                "%player% flagged %check% (x%vl%)" + (escalated ? " [escalated]" : "") + "%tags% | ping %ping%ms tps %tps% | %info%", ph))));
    }

    private static String wrap(String s, int width) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder();
        int col = 0;
        for (String word : s.split(" ")) {
            if (col > 0 && col + word.length() + 1 > width) {
                out.append('\n');
                col = 0;
            } else if (col > 0) {
                out.append(' ');
                col++;
            }
            out.append(word);
            col += word.length();
        }
        return out.toString();
    }

    /** Sends an already-formatted message to all staff with the alert permission (ignores the per-staff toggle if forced). */
    public long getTotalFlags() {
        return totalFlags;
    }

    public long getEnabledAt() {
        return enabledAt;
    }

    /** Flag counts per check since enable, highest first. */
    public java.util.List<Map.Entry<String, Long>> topFlags(int limit) {
        java.util.List<Map.Entry<String, Long>> l = new java.util.ArrayList<Map.Entry<String, Long>>();
        for (Map.Entry<String, long[]> e : flagCounts.entrySet()) {
            l.add(new java.util.AbstractMap.SimpleEntry<String, Long>(e.getKey(), e.getValue()[0]));
        }
        java.util.Collections.sort(l, new java.util.Comparator<Map.Entry<String, Long>>() {
            @Override
            public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        return l.size() > limit ? l.subList(0, limit) : l;
    }

    public void staffMessage(String message, boolean force) {
        String perm = plugin.getConfiguration().str("alerts.permission", "wasabi.alerts");
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (!p.hasPermission(perm)) continue;
            PlayerData sd = plugin.getPlayers().get(p);
            if (!force && sd != null && !sd.alertsEnabled) continue;
            p.sendMessage(message);
        }
        plugin.getLogger().info(Text.strip(message));
    }

    public void notifyStaff(CommandSender from, String text) {
        Map<String, String> ph = new HashMap<String, String>();
        ph.put("sender", from.getName());
        ph.put("message", Text.sanitize(text));
        String msg = Style.fmt(Text.replace(plugin.getConfiguration().str("messages.notify-format",
                "{brand} &f{arrow} &a[Staff] &2%sender%&8: &f%message%"), ph));
        staffMessage(msg, true);
        String perm = plugin.getConfiguration().str("alerts.permission", "wasabi.alerts");
        Sound sound = WasabiConfig.resolveSound(plugin.getConfiguration().str("messages.notify-sound", "ORB_PICKUP"));
        if (sound == null) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (p.hasPermission(perm)) p.playSound(p.getLocation(), sound, 0.5F, 1.2F);
        }
    }

    public void debug(String player, String check, String message) {
        if (!plugin.getConfiguration().bool("verbose.include-debug", false)) return;
        String line = Style.fmt("&8[&2Wasabi&8] {m}[debug] {t}" + player + " {m}" + check + "{t}: " + Text.sanitize(message));
        String perm = plugin.getConfiguration().str("verbose.permission", "wasabi.verbose");
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            PlayerData sd = plugin.getPlayers().get(p);
            if (sd != null && sd.verboseEnabled && p.hasPermission(perm)) p.sendMessage(line);
        }
    }

    public Map<String, String> placeholders(Flag f, double vl) {
        PlayerData d = f.data;
        Map<String, String> ph = new HashMap<String, String>();
        ph.put("player", d.getName());
        ph.put("check", f.check.getName());
        ph.put("description", f.check.getDescription());
        ph.put("category", f.check.getCategory().getDisplay());
        ph.put("vl", Long.toString(Math.round(vl)));
        ph.put("vl_exact", Text.fmt(Math.round(vl * 10) / 10.0));
        ph.put("ping", Integer.toString(f.ping));
        ph.put("ping_colored", Style.ping(f.ping));
        ph.put("tps", String.format(java.util.Locale.ROOT, "%.1f", Math.min(20.0, f.tps)));
        ph.put("tps_colored", Style.tps(f.tps));
        ph.put("brand", d.brand == null ? "unknown" : Text.sanitize(d.brand));
        ph.put("x", String.format(java.util.Locale.ROOT, "%.1f", f.x));
        ph.put("y", String.format(java.util.Locale.ROOT, "%.1f", f.y));
        ph.put("z", String.format(java.util.Locale.ROOT, "%.1f", f.z));
        ph.put("world", f.world == null ? "?" : f.world);
        ph.put("time", TimeUtil.formatDate(f.time, plugin.getConfiguration().str("alerts.time-format", "HH:mm:ss")));
        // "[B] details": checks with several lettered types name the one that fired (shown as KillAura (B))
        String info = f.info == null ? "" : f.info, type = "";
        int close = info.indexOf("] ");
        if (info.startsWith("[") && close > 1 && close < 24) {
            type = info.substring(1, close);
            info = info.substring(close + 2);
        }
        ph.put("type", type.isEmpty() ? "" : Text.color("&8 (&a" + Text.sanitize(type) + "&8)"));
        ph.put("type_plain", type);
        dev.wasabi.detection.Check.Type declared = f.check.getType(type);
        ph.put("type_name", declared == null ? Text.sanitize(type) : declared.name);
        ph.put("type_description", declared == null ? f.check.getDescription() : declared.description);
        ph.put("info", Text.sanitize(info));
        ph.put("info_wrapped", wrap(Text.sanitize(info), 44).replace("\n", "\n{rail} {t}"));
        ph.put("reliable", f.reliable ? "yes" : "no (" + f.unreliableReason + ")");
        ph.put("total_vl", Text.fmt(Math.round(d.totalViolations() * 10) / 10.0));
        ph.put("grouped", "0");
        ph.put("level", "Standard");
        return ph;
    }
}
