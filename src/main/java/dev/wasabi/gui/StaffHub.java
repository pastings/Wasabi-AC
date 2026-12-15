package dev.wasabi.gui;

import dev.wasabi.Wasabi;
import dev.wasabi.alerts.StaffPrefs;
import dev.wasabi.moderation.ReportManager;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.FlagEntry;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The staff hub ({@code /wasabi hub}, also the compass in staff mode): everything a moderator needs without reading
 * chat. Suspects ranked by AutoMod score, the report queue, report detail pages with action buttons, a player's
 * flag log, and the staff member's own preferences (chat level, alerts, verbose). Main thread only.
 */
public final class StaffHub {

    private final Wasabi plugin;

    public StaffHub(Wasabi plugin) {
        this.plugin = plugin;
    }

    private boolean allowed(Player p, String perm) {
        if (p.hasPermission(perm)) return true;
        p.sendMessage(plugin.getConfiguration().msg("no-permission"));
        return false;
    }

    public void open(Player staff) {
        if (!allowed(staff, "wasabi.command.gui")) return;
        Menu m = new Menu("&2&lWasabi &8» &8Staff hub", 6).frame();
        PlayerData sd = plugin.getPlayers().get(staff);

        // top row: self
        StaffPrefs.ChatLevel level = plugin.getPrefs().chatLevel(staff.getUniqueId());
        m.set(2, Menu.icon(Material.BOOK_AND_QUILL, 0, "{a}&lChat alerts {m}» {v}" + level.name(),
                "{t}" + level.label, "", "{m}ALL {t}every alert in chat", "{m}ESCALATED {t}only the serious ones",
                "{m}NONE {t}HUD ticker only", "", "{m}» {a}Click to cycle"), (p, t) -> {
            StaffPrefs.ChatLevel n = plugin.getPrefs().cycleChatLevel(p.getUniqueId());
            p.sendMessage(Style.info("Chat alerts: {v}" + n.name() + " {m}(" + n.label + ")"));
            open(p);
        });
        boolean alerts = sd == null || sd.alertsEnabled;
        m.set(3, Menu.icon(alerts ? Material.EMERALD : Material.COAL, 0, "{a}&lAlerts {m}» " + (alerts ? "{a}on" : "{m}off"),
                "{t}Receive Wasabi alerts at all", "", "{m}» {a}Click to toggle"), (p, t) -> {
            p.performCommand("wasabi alerts");
            open(p);
        });
        int open = plugin.getReports().openCount();
        m.set(4, Menu.amount(Menu.icon(Material.PAPER, 0, "{a}&lReports {m}» {v}" + open + " open",
                "{t}The player report queue", "", "{m}» {a}Click to open"), open), (p, t) -> reports(p, 0));
        m.set(5, Menu.icon(Material.EYE_OF_ENDER, 0, "{a}&lStaff mode",
                "{t}Vanish, fly and the tool hotbar", "", "{m}» {a}Click to toggle"), (p, t) -> {
            p.closeInventory();
            p.performCommand("staff");
        });
        boolean hud = plugin.getHud().isEnabled(staff);
        m.set(6, Menu.icon(Material.WATCH, 0, "{a}&lHUD ticker {m}» " + (hud ? "{a}on" : "{m}off"),
                "{t}Latest flags on your action bar", "", "{m}» {a}Click to toggle"), (p, t) -> {
            p.performCommand("wasabi hud");
            open(p);
        });

        // suspects: everyone with a score or recent flags, ranked
        List<PlayerData> suspects = new ArrayList<PlayerData>();
        for (PlayerData d : plugin.getPlayers().all()) {
            if (d.quit || d.getPlayer() == null) continue;
            if (plugin.getAutoMod().cachedScore(d.getUuid()) >= 1 || d.totalViolations() > 0) suspects.add(d);
        }
        Collections.sort(suspects, new Comparator<PlayerData>() {
            @Override
            public int compare(PlayerData a, PlayerData b) {
                int c = Double.compare(plugin.getAutoMod().cachedScore(b.getUuid()), plugin.getAutoMod().cachedScore(a.getUuid()));
                return c != 0 ? c : Double.compare(b.totalViolations(), a.totalViolations());
            }
        });
        int[] slots = m.inner();
        if (suspects.isEmpty()) {
            m.set(22, Menu.icon(Material.STAINED_GLASS_PANE, 5, "{a}&lAll clear", "{t}Nobody has flagged recently."), null);
        }
        for (int i = 0; i < suspects.size() && i < slots.length; i++) {
            final PlayerData d = suspects.get(i);
            m.set(slots[i], suspectHead(d), (p, t) -> {
                if (t == ClickType.RIGHT) {
                    p.closeInventory();
                    p.performCommand("wasabi spec " + d.getName());
                } else if (t == ClickType.SHIFT_LEFT || t == ClickType.SHIFT_RIGHT) {
                    flags(p, d.getUuid(), d.getName());
                } else {
                    plugin.getGui().openPlayer(p, d.getUuid());
                }
            });
        }
        m.set(49, Menu.icon(Material.BARRIER, 0, "{p}Close"), (p, t) -> p.closeInventory());
        m.open(staff);
    }

    private org.bukkit.inventory.ItemStack suspectHead(PlayerData d) {
        double score = plugin.getAutoMod().cachedScore(d.getUuid());
        List<String> lore = new ArrayList<String>();
        lore.add("{t}Suspicion " + plugin.getAutoMod().meter(score));
        lore.add("{t}Total VL {v}" + Text.fmt(Math.round(d.totalViolations() * 10) / 10.0) + " {m}| {t}Ping " + Style.ping(d.ping()));
        Map<String, Integer> recent = recentChecks(d, 5);
        if (!recent.isEmpty()) {
            lore.add("");
            lore.add("{m}Last 5 min:");
            int n = 0;
            for (Map.Entry<String, Integer> e : recent.entrySet()) {
                if (n++ >= 5) break;
                lore.add(" {a}" + e.getKey() + " {m}x" + e.getValue());
            }
        }
        if (System.currentTimeMillis() < d.mitigateUntil) lore.add("{p}&lMITIGATED");
        if (plugin.getBots().isRunning(d.getUuid())) lore.add("{a}&lBOT TEST RUNNING");
        lore.add("");
        lore.add("{m}» {a}Left {t}panel  {m}» {a}Right {t}spectate");
        lore.add("{m}» {a}Shift {t}flag log");
        String color = score >= 75 ? "{p}&l" : score >= 40 ? "{v}" : "{a}";
        return Menu.amount(Menu.head(d.getName(), color + d.getName(), lore), Math.max(1, (int) Math.round(score)));
    }

    private static Map<String, Integer> recentChecks(PlayerData d, int minutes) {
        long since = System.currentTimeMillis() - minutes * 60_000L;
        final Map<String, Integer> m = new LinkedHashMap<String, Integer>();
        for (FlagEntry f : d.history) {
            if (f.time < since || f.experimental) continue;
            Integer n = m.get(f.check);
            m.put(f.check, n == null ? 1 : n + 1);
        }
        List<Map.Entry<String, Integer>> l = new ArrayList<Map.Entry<String, Integer>>(m.entrySet());
        Collections.sort(l, new Comparator<Map.Entry<String, Integer>>() {
            @Override
            public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                return b.getValue() - a.getValue();
            }
        });
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : l) out.put(e.getKey(), e.getValue());
        return out;
    }

    public void reports(Player staff, int page) {
        if (!allowed(staff, plugin.getConfiguration().str("reports.staff-permission", "wasabi.reports"))) return;
        List<ReportManager.Report> l = plugin.getReports().open();
        Menu m = new Menu("&2&lReports &8» &8" + l.size() + " open", 6).frame();
        int[] slots = m.inner();
        int per = slots.length;
        int pages = Math.max(1, (l.size() + per - 1) / per);
        final int pg = Math.max(0, Math.min(page, pages - 1));
        if (l.isEmpty()) m.set(22, Menu.icon(Material.STAINED_GLASS_PANE, 5, "{a}&lNo open reports", "{t}Nice and quiet."), null);
        for (int i = 0; i < per && pg * per + i < l.size(); i++) {
            final ReportManager.Report r = l.get(pg * per + i);
            m.set(slots[i], reportIcon(r), (p, t) -> {
                if (t == ClickType.RIGHT && r.status.equals("OPEN")) {
                    plugin.getReports().claim(p, r.id);
                    reports(p, pg);
                } else {
                    report(p, r.id);
                }
            });
        }
        if (pg > 0) m.set(45, Menu.icon(Material.ARROW, 0, "{a}Previous page"), (p, t) -> reports(p, pg - 1));
        if (pg < pages - 1) m.set(53, Menu.icon(Material.ARROW, 0, "{a}Next page"), (p, t) -> reports(p, pg + 1));
        m.set(48, Menu.icon(Material.COMPASS, 0, "{a}Back to the hub"), (p, t) -> open(p));
        m.set(49, Menu.icon(Material.BARRIER, 0, "{p}Close"), (p, t) -> p.closeInventory());
        m.set(50, Menu.icon(Material.BOOK, 0, "{a}Handled reports", "{t}Lists closed reports in chat"), (p, t) -> {
            p.closeInventory();
            plugin.getReports().list(p, true);
        });
        m.open(staff);
    }

    private org.bukkit.inventory.ItemStack reportIcon(ReportManager.Report r) {
        Player t = plugin.getServer().getPlayer(r.target);
        List<String> lore = new ArrayList<String>();
        lore.add("{t}Reason {v}" + r.reasonSummary());
        lore.add("{t}Reporters {v}" + r.count() + " {m}(" + String.join(", ", r.reporters.subList(0, Math.min(3, r.reporters.size())))
                + (r.count() > 3 ? "..." : "") + ")");
        lore.add("{t}Age {v}" + TimeUtil.formatDuration(System.currentTimeMillis() - r.created));
        lore.add("{t}Status " + (r.status.equals("CLAIMED") ? "{v}claimed by " + r.handler : "{a}open"));
        lore.add("{t}Online " + (t == null ? "{m}no" : "{a}yes"));
        if (t != null) {
            lore.add("");
            lore.add("{t}Wasabi " + plugin.getReports().evidence(t, r.reasons.get(r.reasons.size() - 1)));
            lore.add("{t}Suspicion " + plugin.getAutoMod().meter(plugin.getAutoMod().cachedScore(r.target)));
        }
        lore.add("");
        lore.add("{m}» {a}Left {t}open");
        if (r.status.equals("OPEN")) lore.add("{m}» {a}Right {t}claim");
        return Menu.amount(Menu.head(r.targetName, "{a}&l#" + r.id + " {v}" + r.targetName + (r.count() > 1 ? " {a}x" + r.count() : ""), lore),
                r.count());
    }

    /** One report: who, what, Wasabi's evidence and every action as a button. */
    public void report(Player staff, final int id) {
        if (!allowed(staff, plugin.getConfiguration().str("reports.staff-permission", "wasabi.reports"))) return;
        final ReportManager.Report r = plugin.getReports().get(id);
        if (r == null) {
            staff.sendMessage(Style.error("No report #" + id + "."));
            return;
        }
        final String n = r.targetName;
        final Player t = plugin.getServer().getPlayer(r.target);
        Menu m = new Menu("&2&lReport #" + r.id + " &8» &8" + n, 5).frame();
        m.set(4, reportIcon(r), null);
        if (t != null) {
            m.set(19, Menu.icon(Material.ENDER_PEARL, 0, "{a}&lTeleport", "{t}Teleport to " + n + ", vanished"), (p, c) -> {
                p.closeInventory();
                p.performCommand("wasabi tp " + n);
            });
            m.set(20, Menu.icon(Material.EYE_OF_ENDER, 0, "{a}&lSpectate", "{t}Follow " + n + ", vanished"), (p, c) -> {
                p.closeInventory();
                p.performCommand("wasabi spec " + n);
            });
            m.set(21, Menu.icon(Material.RECORD_11, 0, "{a}&lView replay", "{t}Rebuilds their last fight on a", "{t}private stage in the sky"),
                    (p, c) -> {
                        p.closeInventory();
                        p.performCommand("wasabi replay " + n);
                    });
            m.set(22, Menu.icon(Material.BOOK, 0, "{a}&lFlag log", "{t}Every flag with time, VL and details"), (p, c) -> flags(p, r.target, n));
            m.set(23, Menu.icon(Material.SKULL_ITEM, 3, "{a}&lPlayer panel", "{t}Violations, history, punishments"),
                    (p, c) -> plugin.getGui().openPlayer(p, r.target));
            m.set(24, Menu.icon(Material.DIAMOND_SWORD, 0, "{a}&lBot test", "{t}Spawn the KillAura bot behind them"), (p, c) -> {
                p.closeInventory();
                p.performCommand("wasabi bot " + n);
            });
            m.set(25, Menu.icon(Material.PACKED_ICE, 0, "{a}&lFreeze", "{t}Freeze " + n + " for a screenshare"), (p, c) -> {
                p.closeInventory();
                p.performCommand("freeze " + n);
            });
        } else {
            m.set(22, Menu.icon(Material.STAINED_GLASS_PANE, 7, "{m}&lOffline", "{t}" + n + " is not online.", "{t}The replay may still be kept",
                    "{t}for 15 minutes after they left."), (p, c) -> {
                p.closeInventory();
                p.performCommand("wasabi replay " + n);
            });
        }
        if (r.isOpen()) {
            if (r.status.equals("OPEN")) {
                m.set(38, Menu.icon(Material.NAME_TAG, 0, "{a}&lClaim", "{t}Tell other staff you are on it"), (p, c) -> {
                    plugin.getReports().claim(p, id);
                    report(p, id);
                });
            }
            m.set(40, Menu.icon(Material.STAINED_CLAY, 5, "{a}&lAccept", "{t}Action was taken.", "{t}Reporters get a thank-you."), (p, c) -> {
                plugin.getReports().close(p, id, true);
                reports(p, 0);
            });
            m.set(42, Menu.icon(Material.STAINED_CLAY, 15, "{p}&lDeny", "{t}Nothing found; close the report."), (p, c) -> {
                plugin.getReports().close(p, id, false);
                reports(p, 0);
            });
        }
        m.set(36, Menu.icon(Material.ARROW, 0, "{a}Back to reports"), (p, c) -> reports(p, 0));
        m.open(staff);
    }

    public void flags(Player staff, final UUID target, final String name) {
        if (!allowed(staff, "wasabi.command.flags")) return;
        Player t = plugin.getServer().getPlayer(target);
        PlayerData d = t == null ? null : plugin.getPlayers().get(t);
        Menu m = new Menu("&2&lFlags &8» &8" + name, 6).frame();
        int[] slots = m.inner();
        if (d == null || d.history.isEmpty()) {
            m.set(22, Menu.icon(Material.STAINED_GLASS_PANE, 5, "{a}&lNo flags", "{t}" + name + " has no flags this session."), null);
        } else {
            List<FlagEntry> l = new ArrayList<FlagEntry>(d.history);
            Collections.reverse(l);
            long now = System.currentTimeMillis();
            for (int i = 0; i < l.size() && i < slots.length; i++) {
                FlagEntry f = l.get(i);
                List<String> lore = new ArrayList<String>();
                lore.add("{t}" + TimeUtil.formatDuration(now - f.time) + " ago {m}| {t}VL {v}" + Text.fmt(Math.round(f.vl * 10) / 10.0));
                lore.add("{t}Ping " + Style.ping(f.ping) + " {m}| {t}TPS " + Style.tps(f.tps));
                if (f.info != null && !f.info.isEmpty()) {
                    lore.add("");
                    for (String line : wrap(Text.strip(f.info), 36)) lore.add("{m}" + line);
                }
                if (f.experimental) lore.add("{m}(experimental)");
                Material icon = f.category.equalsIgnoreCase("Combat") ? Material.IRON_SWORD
                        : f.category.equalsIgnoreCase("Movement") ? Material.FEATHER
                        : f.category.equalsIgnoreCase("World") ? Material.GRASS : Material.PAPER;
                m.set(slots[i], Menu.icon(icon, 0, "{a}" + f.check + " {m}" + f.category, lore), null);
            }
        }
        m.set(48, Menu.icon(Material.RECORD_11, 0, "{a}&lView replay", "{t}Watch the fight these flags came from"), (p, c) -> {
            p.closeInventory();
            p.performCommand("wasabi replay " + name);
        });
        m.set(49, Menu.icon(Material.COMPASS, 0, "{a}Back to the hub"), (p, c) -> open(p));
        m.set(50, Menu.icon(Material.SKULL_ITEM, 3, "{a}Player panel"), (p, c) -> plugin.getGui().openPlayer(p, target));
        m.open(staff);
    }

    private static List<String> wrap(String s, int width) {
        List<String> out = new ArrayList<String>();
        StringBuilder line = new StringBuilder();
        for (String w : s.split(" ")) {
            if (line.length() > 0 && line.length() + w.length() + 1 > width) {
                out.add(line.toString());
                line.setLength(0);
                if (out.size() >= 4) return out;
            }
            if (line.length() > 0) line.append(' ');
            line.append(w);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }
}
