package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Chat;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.FlagEntry;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Player reports.
 * <ul>
 * <li>{@code /report <player>} opens a menu of reasons (or {@code /report <player> <reason>} directly).</li>
 * <li>Reports on the same player within {@code reports.stack-minutes} stack into one report (x2, x3...).</li>
 * <li>Online staff get a panel with Wasabi's own evidence (matching flags in the last minutes) and buttons:
 *     Teleport, Spectate, Replay, Flags, Panel, Bot test, Claim, Accept, Deny.</li>
 * <li>Reporters are thanked when a report is accepted or the player is banned (without naming them).</li>
 * </ul>
 * Reports are kept in {@code reports.yml}. Main thread only.
 */
public final class ReportManager implements Listener {

    public static final class Report {
        public final int id;
        public final UUID target;
        public final String targetName;
        public final List<UUID> reporterIds = new ArrayList<UUID>();
        public final List<String> reporters = new ArrayList<String>();
        public final List<String> reasons = new ArrayList<String>();
        public final long created;
        public long updated;
        public String status = "OPEN";   // OPEN, CLAIMED, ACCEPTED, DENIED, BANNED
        public String handler;

        Report(int id, UUID target, String targetName, long created) {
            this.id = id;
            this.target = target;
            this.targetName = targetName;
            this.created = created;
            this.updated = created;
        }

        public boolean isOpen() {
            return status.equals("OPEN") || status.equals("CLAIMED");
        }

        public int count() {
            return reporters.size();
        }

        /** Reasons with counts, most frequent first ("KillAura x2, Reach"). */
        public String reasonSummary() {
            Map<String, Integer> m = new LinkedHashMap<String, Integer>();
            for (String r : reasons) {
                Integer n = m.get(r);
                m.put(r, n == null ? 1 : n + 1);
            }
            List<String> out = new ArrayList<String>();
            for (Map.Entry<String, Integer> e : m.entrySet()) out.add(e.getKey() + (e.getValue() > 1 ? " x" + e.getValue() : ""));
            return String.join(", ", out);
        }
    }

    /** A reason from reports.reasons: "Name|MATERIAL|Check,Check". */
    public static final class Reason {
        public final String name;
        public final Material icon;
        public final List<String> checks;

        Reason(String name, Material icon, List<String> checks) {
            this.name = name;
            this.icon = icon;
            this.checks = checks;
        }
    }

    /** Identifies the reason menu. */
    private static final class MenuHolder implements InventoryHolder {
        final UUID target;
        final String targetName;
        final List<Reason> reasons;
        Inventory inventory;

        MenuHolder(UUID target, String targetName, List<Reason> reasons) {
            this.target = target;
            this.targetName = targetName;
            this.reasons = reasons;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final int[] REASON_SLOTS = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};

    private final Wasabi plugin;
    private final File file;
    private final LinkedHashMap<Integer, Report> reports = new LinkedHashMap<Integer, Report>();
    private final Map<UUID, Long> lastReport = new HashMap<UUID, Long>();
    private final Map<String, Long> lastPair = new HashMap<String, Long>();
    /** Thank-you notes for reporters who were offline when their report was handled. */
    private final Map<UUID, Integer> pendingThanks = new HashMap<UUID, Integer>();
    private int nextId = 1;

    public ReportManager(Wasabi plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "reports.yml");
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    private String staffPerm() {
        return cfg().str("reports.staff-permission", "wasabi.reports");
    }

    public List<Reason> reasons() {
        List<String> raw = cfg().list("reports.reasons");
        if (raw.isEmpty()) {
            raw = Arrays.asList("KillAura|DIAMOND_SWORD|KillAura,AuraBot,Hitbox,MultiAura,AimLock,Rotation,AimAssist,ThroughWall",
                    "Reach|BOW|Reach,Hitbox", "AutoClicker|STONE_BUTTON|AutoClicker", "Anti-Knockback|SLIME_BALL|Velocity",
                    "Fly|FEATHER|Fly,AirMovement,Motion,GroundSpoof,NoClip", "Speed|SUGAR|Speed,Timer,AirMovement,TimerManipulation",
                    "Scaffold|SANDSTONE|Scaffold,FastPlace,ImpossibleBlockPlacement", "X-Ray|DIAMOND_ORE|Xray",
                    "Other cheats|REDSTONE|", "Chat abuse|PAPER|ChatSpam,MessageFlooding");
        }
        List<Reason> out = new ArrayList<Reason>();
        for (String r : raw) {
            String[] p = r.split("\\|", -1);
            Material m = p.length > 1 ? Material.matchMaterial(p[1].trim()) : null;
            List<String> checks = new ArrayList<String>();
            if (p.length > 2) for (String c : p[2].split(",")) if (!c.trim().isEmpty()) checks.add(c.trim());
            out.add(new Reason(p[0].trim(), m == null ? Material.PAPER : m, checks));
        }
        return out;
    }

    public Reason reason(String name) {
        for (Reason r : reasons()) if (r.name.equalsIgnoreCase(name) || r.name.replace(" ", "").equalsIgnoreCase(name)) return r;
        return null;
    }

    /** Finds a reportable online player (vanished players count as offline for non-staff). */
    public Player findTarget(CommandSender reporter, String name) {
        Player p = plugin.getServer().getPlayerExact(name);
        if (p == null) p = plugin.getServer().getPlayer(name);
        if (p != null && plugin.getVanish().isVanished(p) && !(reporter instanceof Player && plugin.getVanish().canSeeVanished((Player) reporter))) {
            return null;
        }
        return p;
    }

    /** Checks cooldowns; returns null if the reporter may report the target now, otherwise why not. */
    private String blocked(CommandSender reporter, Player target) {
        if (reporter instanceof Player && ((Player) reporter).getUniqueId().equals(target.getUniqueId())) return "You cannot report yourself.";
        if (!(reporter instanceof Player) || reporter.hasPermission("wasabi.report.bypass-cooldown")) return null;
        UUID id = ((Player) reporter).getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastReport.get(id);
        long cd = cfg().integer("reports.cooldown-seconds", 60) * 1000L;
        if (last != null && now - last < cd) return "Please wait " + TimeUtil.formatDuration(cd - (now - last)) + " before reporting again.";
        Long pair = lastPair.get(id + ":" + target.getUniqueId());
        long same = cfg().integer("reports.same-player-minutes", 10) * 60_000L;
        if (pair != null && now - pair < same) return "You already reported " + target.getName() + ". Staff have been notified.";
        return null;
    }

    /** Opens the reason menu (players only). */
    public void openMenu(Player reporter, Player target) {
        String why = blocked(reporter, target);
        if (why != null) {
            reporter.sendMessage(Style.error(why));
            return;
        }
        List<Reason> rs = reasons();
        int rows = 5;
        MenuHolder h = new MenuHolder(target.getUniqueId(), target.getName(), rs);
        String title = Text.color("&8Report &2" + target.getName());
        if (title.length() > 32) title = title.substring(0, 32);
        Inventory inv = Bukkit.createInventory(h, rows * 9, title);
        h.inventory = inv;
        ItemStack pane = item(Material.STAINED_GLASS_PANE, 15, " ");
        ItemStack green = item(Material.STAINED_GLASS_PANE, 13, " ");
        for (int i = 0; i < inv.getSize(); i++) {
            int r = i / 9, c = i % 9;
            if (r == 0 || r == rows - 1 || c == 0 || c == 8) inv.setItem(i, (r == 0 || r == rows - 1) && (c == 0 || c == 8) ? green : pane);
        }
        ItemStack head = new ItemStack(Material.SKULL_ITEM, 1, (short) 3);
        SkullMeta sm = (SkullMeta) head.getItemMeta();
        sm.setOwner(target.getName());
        sm.setDisplayName(Style.fmt("{p}&lReport {a}" + target.getName()));
        sm.setLore(Arrays.asList(Style.fmt("{t}Pick what you saw them do."), Style.fmt("{m}False reports may be punished.")));
        head.setItemMeta(sm);
        inv.setItem(4, head);
        for (int i = 0; i < rs.size() && i < REASON_SLOTS.length; i++) {
            Reason r = rs.get(i);
            inv.setItem(REASON_SLOTS[i], item(r.icon, 0, "{a}&l" + r.name, "{t}Report {v}" + target.getName() + " {t}for", "{a}" + r.name, "",
                    "{m}» {a}Click to send"));
        }
        reporter.openInventory(inv);
        sound(reporter, Sound.CLICK, 1.2f);
    }

    private static ItemStack item(Material m, int data, String name, String... lore) {
        ItemStack it = new ItemStack(m, 1, (short) data);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(Style.fmt(name));
        if (lore.length > 0) {
            List<String> l = new ArrayList<String>();
            for (String s : lore) l.add(Style.fmt(s));
            meta.setLore(l);
        }
        it.setItemMeta(meta);
        return it;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof MenuHolder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player) || e.getRawSlot() < 0 || e.getRawSlot() >= e.getInventory().getSize()) return;
        Player reporter = (Player) e.getWhoClicked();
        MenuHolder h = (MenuHolder) e.getInventory().getHolder();
        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta() || !clicked.getItemMeta().hasDisplayName()) return;
        String name = Text.strip(clicked.getItemMeta().getDisplayName());
        Reason reason = null;
        for (Reason r : h.reasons) if (r.name.equals(name)) reason = r;
        if (reason == null) return;
        reporter.closeInventory();
        Player target = plugin.getServer().getPlayer(h.target);
        if (target == null) {
            reporter.sendMessage(Style.error(h.targetName + " is no longer online."));
            return;
        }
        file(reporter, target, reason.name);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }

    /** Files (or stacks) a report and notifies staff. */
    public Report file(CommandSender reporter, Player target, String reasonName) {
        String why = blocked(reporter, target);
        if (why != null) {
            reporter.sendMessage(Style.error(why));
            return null;
        }
        long now = System.currentTimeMillis();
        UUID rid = reporter instanceof Player ? ((Player) reporter).getUniqueId() : null;
        if (rid != null) {
            lastReport.put(rid, now);
            lastPair.put(rid + ":" + target.getUniqueId(), now);
        }
        long stack = cfg().integer("reports.stack-minutes", 10) * 60_000L;
        Report r = null;
        for (Report o : reports.values()) {
            if (o.isOpen() && o.target.equals(target.getUniqueId()) && now - o.updated <= stack) r = o;
        }
        if (r == null) {
            r = new Report(nextId++, target.getUniqueId(), target.getName(), now);
            reports.put(r.id, r);
        }
        r.reporters.add(reporter.getName());
        if (rid != null) r.reporterIds.add(rid);
        r.reasons.add(reasonName);
        r.updated = now;
        trim();
        save();

        reporter.sendMessage(Style.fmt(cfg().str("reports.thanks-message",
                "{brand} {m}{arrow} {a}Thanks for your report! {t}Online staff have been notified.")));
        if (reporter instanceof Player) sound((Player) reporter, Sound.ORB_PICKUP, 1.4f);
        String evidence = Text.strip(evidence(target, reasonName));
        plugin.getLog().staff("REPORT #" + r.id + " " + reporter.getName() + " reported " + target.getName() + " for " + reasonName
                + " (x" + r.count() + "; " + evidence + ")");
        plugin.getWebhooks().onReport(r.id, target.getName(), reporter.getName(), reasonName, r.count(), evidence);
        notifyStaff(r, reasonName, reporter.getName());
        return r;
    }

    /** Wasabi's own opinion: matching flags of the target in the last few minutes. */
    public String evidence(Player target, String reasonName) {
        PlayerData d = plugin.getPlayers().get(target);
        if (d == null) return "{m}no data";
        Reason reason = reason(reasonName);
        int minutes = Math.max(1, cfg().integer("reports.evidence-minutes", 5));
        long since = System.currentTimeMillis() - minutes * 60_000L;
        Map<String, Integer> m = new LinkedHashMap<String, Integer>();
        int total = 0;
        for (FlagEntry f : d.history) {
            if (f.time < since || f.experimental) continue;
            if (reason != null && !reason.checks.isEmpty()) {
                boolean match = false;
                for (String c : reason.checks) if (c.equalsIgnoreCase(f.check)) match = true;
                if (!match) continue;
            }
            Integer n = m.get(f.check);
            m.put(f.check, n == null ? 1 : n + 1);
            total++;
        }
        if (total == 0) return "{m}no matching flags in the last " + minutes + " min";
        List<String> parts = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : m.entrySet()) parts.add(e.getKey() + " x" + e.getValue());
        return "{a}&lSUPPORTED {a}" + total + " matching flag" + (total == 1 ? "" : "s") + " {m}(" + String.join(", ", parts) + ")";
    }

    private void notifyStaff(Report r, String reason, String reporter) {
        int sent = 0;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (!p.hasPermission(staffPerm())) continue;
            if (cfg().bool("reports.respect-alert-toggle", false)) {
                PlayerData sd = plugin.getPlayers().get(p);
                if (sd != null && !sd.alertsEnabled) continue;
            }
            if (cfg().str("reports.notification", "COMPACT").equalsIgnoreCase("FULL")) panel(p, r, reason, reporter);
            else compact(p, r, reason, reporter);
            sound(p, Sound.NOTE_PLING, r.count() > 1 ? 1.4f : 1.0f);
            sent++;
        }
        if (sent == 0) plugin.getLogger().info("Report #" + r.id + " on " + r.targetName + ": no staff online");
    }

    /**
     * One line per report so chat stays readable on busy servers; stacked reports reuse the same line format.
     * "[Wasabi] » #12 Daffily x3 · KillAura · 7 flags  [Open] [Spec] [Replay]"
     */
    private void compact(Player to, Report r, String reason, String reporter) {
        Player target = plugin.getServer().getPlayer(r.target);
        String ev = target == null ? "" : evidenceShort(target, reason);
        String hover = "{a}&lReport #" + r.id + "\n{t}Reported {v}" + r.targetName + "\n{t}Reason {v}" + reason
                + (r.count() > 1 ? " {m}(all: " + r.reasonSummary() + ")" : "") + "\n{t}Reporter {v}" + reporter
                + (r.count() > 1 ? " {m}+" + (r.count() - 1) : "") + (target == null ? "" : "\n{t}Wasabi " + evidence(target, reason))
                + "\n\n{m}» {a}Click to open the report";
        List<BaseComponent> line = new ArrayList<BaseComponent>();
        line.add(Chat.part(Style.fmt(Style.prefix() + "{p}&lREPORT {a}#" + r.id + " {v}" + r.targetName + (r.count() > 1 ? " {a}&lx" + r.count() : "")
                + " {m}\u00b7 {t}" + reason + (ev.isEmpty() ? "" : " {m}\u00b7 " + ev) + " "), Style.fmt(hover), "/wasabi report open " + r.id, false));
        line.add(button("Open", "Report details and every action", "/wasabi report open " + r.id));
        if (target != null) {
            line.add(button("Spec", "Spectate them, vanished", "/wasabi spec " + r.targetName));
            line.add(button("Replay", "Rebuild their last fight in the sky", "/wasabi replay " + r.targetName));
        }
        Chat.send(to, line.toArray(new BaseComponent[0]));
    }

    /** "{a}7 flags" or "{m}no flags" for the compact line. */
    private String evidenceShort(Player target, String reasonName) {
        String full = evidence(target, reasonName);
        if (!full.contains("SUPPORTED")) return "{m}no flags";
        String n = Text.strip(Style.fmt(full)).replace("SUPPORTED ", "").split(" ")[0];
        return "{a}&l" + n + " flag" + (n.equals("1") ? "" : "s");
    }

    public List<Report> open() {
        List<Report> l = new ArrayList<Report>();
        for (Report r : reports.values()) if (r.isOpen()) l.add(r);
        Collections.reverse(l);
        return l;
    }

    /** The report panel with action buttons. */
    public void panel(CommandSender to, Report r, String latestReason, String latestReporter) {
        Player target = plugin.getServer().getPlayer(r.target);
        PlayerData d = target == null ? null : plugin.getPlayers().get(target);
        String n = r.targetName;
        to.sendMessage(Style.header("REPORT #" + r.id + (r.count() > 1 ? " {a}&l(x" + r.count() + ")" : "")));
        String state = target == null ? "{m}offline" : d == null ? "" : Style.ping(d.ping()) + " {m}| " + Style.vlColor(d.totalViolations(),
                cfg().standardThreshold(), cfg().escalatedThreshold()) + Text.fmt(Math.round(d.totalViolations() * 10) / 10.0) + " {m}VL";
        Chat.send(to, Style.row("Reported", n + " {m}(" + state + "{m})"), Style.fmt("{t}Click to open {v}" + n + "{t}'s panel"),
                "/wasabi gui " + n, false);
        to.sendMessage(Style.row("Reason", latestReason == null ? r.reasonSummary() : latestReason + (r.count() > 1 ? " {m}(all: " + r.reasonSummary() + ")" : "")));
        to.sendMessage(Style.row("Reporter", latestReporter == null ? String.join(", ", r.reporters) : latestReporter
                + (r.count() > 1 ? " {m}+" + (r.count() - 1) + " more" : "")));
        if (target != null) to.sendMessage(Style.row("Wasabi", evidence(target, latestReason == null ? r.reasons.get(r.reasons.size() - 1) : latestReason)));
        to.sendMessage(Style.row("Status", status(r)));

        if (target != null) {
            List<BaseComponent> row = new ArrayList<BaseComponent>();
            row.add(new TextComponent(TextComponent.fromLegacyText(Style.fmt("{rail} "))));
            row.add(button("Teleport", "Teleport to them (vanished)", "/wasabi tp " + n));
            row.add(button("Spectate", "Spectate them, vanished", "/wasabi spec " + n));
            row.add(button("Replay", "Replay their last fight", "/wasabi replay " + n));
            row.add(button("Flags", "Their recent flag log", "/wasabi flags " + n));
            Chat.send(to, row.toArray(new BaseComponent[0]));
            List<BaseComponent> row2 = new ArrayList<BaseComponent>();
            row2.add(new TextComponent(TextComponent.fromLegacyText(Style.fmt("{rail} "))));
            row2.add(button("Panel", "Open the staff panel", "/wasabi gui " + n));
            row2.add(button("Bot test", "Run a KillAura bot test", "/wasabi bot " + n));
            row2.add(button("Violations", "Violation levels per check", "/wasabi violations " + n));
            Chat.send(to, row2.toArray(new BaseComponent[0]));
        }
        if (r.isOpen()) {
            List<BaseComponent> row3 = new ArrayList<BaseComponent>();
            row3.add(new TextComponent(TextComponent.fromLegacyText(Style.fmt("{rail} "))));
            if (r.status.equals("OPEN")) row3.add(button("Claim", "Take this report (other staff see it is yours)", "/wasabi report claim " + r.id));
            row3.add(Chat.part(Style.fmt("{m}[{a}&lAccept{m}] "), Style.fmt("{t}Action was taken; the reporters are thanked"), "/wasabi report accept " + r.id, false));
            row3.add(Chat.part(Style.fmt("{m}[{p}Deny{m}] "), Style.fmt("{t}Nothing found; close the report"), "/wasabi report deny " + r.id, false));
            Chat.send(to, row3.toArray(new BaseComponent[0]));
        }
        to.sendMessage(Style.footer());
    }

    private String status(Report r) {
        String age = TimeUtil.formatDuration(System.currentTimeMillis() - r.created) + " ago";
        if (r.status.equals("OPEN")) return "{a}open {m}(unclaimed, " + age + ")";
        if (r.status.equals("CLAIMED")) return "{v}claimed by " + r.handler + " {m}(" + age + ")";
        return "{m}" + r.status.toLowerCase(Locale.ROOT) + (r.handler == null ? "" : " by " + r.handler) + " (" + age + ")";
    }

    private static TextComponent button(String label, String hover, String command) {
        return Chat.part(Style.fmt("{m}[{a}" + label + "{m}] "), Style.fmt("{t}" + hover), command, false);
    }

    /** /reports: open reports, newest first, clickable. */
    public void list(CommandSender to, boolean all) {
        List<Report> l = new ArrayList<Report>();
        for (Report r : reports.values()) if (all || r.isOpen()) l.add(r);
        Collections.reverse(l);
        int open = 0;
        for (Report r : reports.values()) if (r.isOpen()) open++;
        to.sendMessage(Style.header("Reports {m}(" + open + " open)"));
        if (l.isEmpty()) to.sendMessage(Style.line("{m}No " + (all ? "" : "open ") + "reports."));
        int shown = 0;
        for (Report r : l) {
            if (shown++ >= 12) {
                to.sendMessage(Style.line("{m}... and " + (l.size() - 12) + " more"));
                break;
            }
            boolean online = plugin.getServer().getPlayer(r.target) != null;
            Chat.send(to, Style.fmt("{rail} {m}#" + r.id + " " + (online ? "{a}" : "{m}") + r.targetName + (r.count() > 1 ? " {a}&lx" + r.count() : "")
                            + " {m}· {t}" + r.reasonSummary() + " {m}· " + TimeUtil.formatDuration(System.currentTimeMillis() - r.created)
                            + " ago · " + (r.status.equals("CLAIMED") ? "{v}" + r.handler : r.isOpen() ? "{a}open" : "{m}" + r.status.toLowerCase(Locale.ROOT))),
                    Style.fmt("{t}Click to open report {v}#" + r.id), "/wasabi report info " + r.id, false);
        }
        if (!all) Chat.send(to, Style.fmt("{rail} {m}[{a}Show closed too{m}]"), Style.fmt("{t}Include handled reports"), "/wasabi reports all", false);
        to.sendMessage(Style.footer());
    }

    public Report get(int id) {
        return reports.get(id);
    }

    public List<String> openIds() {
        List<String> l = new ArrayList<String>();
        for (Report r : reports.values()) if (r.isOpen()) l.add(String.valueOf(r.id));
        return l;
    }

    public int openCount() {
        int n = 0;
        for (Report r : reports.values()) if (r.isOpen()) n++;
        return n;
    }

    public boolean claim(CommandSender staff, int id) {
        Report r = reports.get(id);
        if (r == null || !r.isOpen()) return false;
        r.status = "CLAIMED";
        r.handler = staff.getName();
        save();
        broadcastStaff(Style.fmt(Style.prefix() + "{v}" + staff.getName() + " {t}claimed report {v}#" + id + " {m}(" + r.targetName + ")"));
        return true;
    }

    /** Closes a report; accepted reports thank the reporters. */
    public boolean close(CommandSender staff, int id, boolean accepted) {
        Report r = reports.get(id);
        if (r == null || !r.isOpen()) return false;
        r.status = accepted ? "ACCEPTED" : "DENIED";
        r.handler = staff.getName();
        save();
        broadcastStaff(Style.fmt(Style.prefix() + "{v}" + staff.getName() + (accepted ? " {a}accepted" : " {t}denied") + " {t}report {v}#" + id
                + " {m}(" + r.targetName + ")"));
        if (accepted) thank(r);
        else if (cfg().bool("reports.tell-reporters-on-deny", false)) {
            for (UUID id2 : r.reporterIds) {
                Player p = plugin.getServer().getPlayer(id2);
                if (p != null) p.sendMessage(Style.fmt(cfg().str("reports.deny-message",
                        "{brand} {m}{arrow} {t}Your report was reviewed. {m}No action was needed this time.")));
            }
        }
        return true;
    }

    /** The reported player was banned: close their open reports and thank everyone who reported them. */
    public void onBan(UUID target) {
        boolean changed = false;
        for (Report r : reports.values()) {
            if (!r.isOpen() || !r.target.equals(target)) continue;
            r.status = "BANNED";
            changed = true;
            thank(r);
        }
        if (changed) save();
    }

    private void thank(Report r) {
        for (UUID id : r.reporterIds) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) {
                p.sendMessage(Style.fmt(cfg().str("reports.action-message",
                        "{brand} {m}{arrow} {a}&lThank you! {t}Action was taken on a player you reported.")));
                sound(p, Sound.LEVEL_UP, 1.2f);
            } else {
                Integer n = pendingThanks.get(id);
                pendingThanks.put(id, n == null ? 1 : n + 1);
            }
        }
    }

    private void broadcastStaff(String m) {
        for (Player p : plugin.getServer().getOnlinePlayers()) if (p.hasPermission(staffPerm())) p.sendMessage(m);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Integer n = pendingThanks.remove(p.getUniqueId());
        if (n != null) {
            p.sendMessage(Style.fmt(cfg().str("reports.action-message",
                    "{brand} {m}{arrow} {a}&lThank you! {t}Action was taken on a player you reported.")
                    + (n > 1 ? " {m}(x" + n + ")" : "")));
        }
        if (p.hasPermission(staffPerm()) && cfg().bool("reports.remind-staff-on-join", true)) {
            int open = openCount();
            if (open > 0) {
                Chat.send(p, Style.info("There " + (open == 1 ? "is {v}1 {t}open report" : "are {v}" + open + " {t}open reports") + ". {m}[{a}View{m}]"),
                        Style.fmt("{t}Click to list open reports"), "/wasabi reports", false);
            }
        }
    }

    private static void sound(Player p, Sound s, float pitch) {
        p.playSound(p.getLocation(), s, 0.8f, pitch);
    }

    private void trim() {
        int max = Math.max(50, cfg().integer("reports.keep", 500));
        while (reports.size() > max) {
            Integer first = reports.keySet().iterator().next();
            reports.remove(first);
        }
    }

    public void load() {
        reports.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        nextId = Math.max(1, y.getInt("next-id", 1));
        ConfigurationSection s = y.getConfigurationSection("reports");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            ConfigurationSection e = s.getConfigurationSection(k);
            try {
                Report r = new Report(Integer.parseInt(k), UUID.fromString(e.getString("target")), e.getString("target-name"), e.getLong("created"));
                r.updated = e.getLong("updated", r.created);
                r.status = e.getString("status", "OPEN");
                r.handler = e.getString("handler");
                r.reporters.addAll(e.getStringList("reporters"));
                for (String id : e.getStringList("reporter-ids")) r.reporterIds.add(UUID.fromString(id));
                r.reasons.addAll(e.getStringList("reasons"));
                reports.put(r.id, r);
                nextId = Math.max(nextId, r.id + 1);
            } catch (RuntimeException ex) {
                plugin.getLog().warn("reports.yml: skipping unreadable report " + k + " (" + ex + ")");
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-id", nextId);
        for (Report r : reports.values()) {
            String p = "reports." + r.id + ".";
            y.set(p + "target", r.target.toString());
            y.set(p + "target-name", r.targetName);
            y.set(p + "created", r.created);
            y.set(p + "updated", r.updated);
            y.set(p + "status", r.status);
            y.set(p + "handler", r.handler);
            y.set(p + "reporters", r.reporters);
            List<String> ids = new ArrayList<String>();
            for (UUID u : r.reporterIds) ids.add(u.toString());
            y.set(p + "reporter-ids", ids);
            y.set(p + "reasons", r.reasons);
        }
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLog().error("Saving reports.yml", e);
        }
    }
}
