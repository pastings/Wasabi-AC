package dev.wasabi.gui;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.detection.Check;
import dev.wasabi.player.PlayerData;
import dev.wasabi.punishment.BanManager;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.FlagEntry;
import dev.wasabi.violation.ViolationRecord;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Staff inventory GUI.
 * <ul>
 *   <li>Players: every online player sorted by violation level, with ping, VL bar, top check and status (paginated).</li>
 *   <li>Player panel: info, ping, total violations, active checks, punishment status, one item per flagged check
 *       (click: that check's recent flags, shift-click: clear it), and the punishment row: freeze/thaw, warn, kick,
 *       ban (reason + duration picker), spectate, replay, evidence dump. Banned offline players get a panel with an
 *       unban button.</li>
 *   <li>Bans: active bans, shift-click to unban.</li>
 *   <li>Checks: all checks by category; left-click toggles enabled, right-click toggles silent.</li>
 * </ul>
 * Destructive actions (ban, unban, clear all) need a shift-click so a stray click cannot trigger them.
 * Every click is re-validated against the clicking player's permissions; menu inventories can never be taken from.
 */
public final class GuiManager implements Listener {

    private enum Type { MAIN, PLAYER, CHECK_FLAGS, BAN, BANS, CHECKS }

    /** Identifies Wasabi menus without relying on (spoofable) inventory titles. */
    private static final class Menu implements InventoryHolder {
        final Type type;
        final UUID target;
        final String targetName;
        final int page;
        String extra;
        final Map<Integer, String> actions = new HashMap<Integer, String>();
        Inventory inventory;

        Menu(Type type, UUID target, String targetName, int page) {
            this.type = type;
            this.target = target;
            this.targetName = targetName;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final int[] CHECK_SLOTS = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};

    private final Wasabi plugin;
    private boolean soundWarned;

    public GuiManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    private static ItemStack item(Material m, int data, String name, List<String> lore) {
        ItemStack it = new ItemStack(m, 1, (short) data);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Style.fmt("&r" + name));
            if (lore != null) {
                List<String> l = new ArrayList<String>(lore.size());
                for (String s : lore) l.add(Style.fmt(s));
                meta.setLore(l);
            }
            meta.addItemFlags(ItemFlag.values());
            it.setItemMeta(meta);
        }
        return it;
    }

    private static ItemStack item(Material m, String name, String... lore) {
        return item(m, 0, name, Arrays.asList(lore));
    }

    private static ItemStack item(Material m, int data, String name, String... lore) {
        return item(m, data, name, Arrays.asList(lore));
    }

    private static ItemStack item(Material m, String name, List<String> lore) {
        return item(m, 0, name, lore);
    }

    private static ItemStack glow(ItemStack it) {
        it.addUnsafeEnchantment(Enchantment.DURABILITY, 1);
        return it;
    }

    private static ItemStack head(String owner, String name, List<String> lore) {
        ItemStack it = item(Material.SKULL_ITEM, 3, name, lore);
        SkullMeta sm = (SkullMeta) it.getItemMeta();
        if (sm != null) {
            sm.setOwner(owner);
            it.setItemMeta(sm);
        }
        return it;
    }

    private static ItemStack pane(int color) {
        return item(Material.STAINED_GLASS_PANE, color, " ", (List<String>) null);
    }

    private Menu create(Type type, UUID target, String targetName, int page, int size, String title) {
        Menu menu = new Menu(type, target, targetName, page);
        // Inventory titles sit on a light grey background: text and muted tokens become dark grey there.
        String t = Style.fmt(title.replace("{t}", "&8").replace("{m}", "&8"));
        if (t.length() > 32) t = t.substring(0, 32); // 1.8 inventory title limit
        menu.inventory = Bukkit.createInventory(menu, size, t);
        return menu;
    }

    /** Dark border with a green accent row at the bottom. */
    private void frame(Menu menu) {
        int size = menu.inventory.getSize();
        for (int i = 0; i < size; i++) {
            boolean edge = i < 9 || i >= size - 9 || i % 9 == 0 || i % 9 == 8;
            if (!edge) continue;
            boolean corner = (i % 9 == 0 || i % 9 == 8) && (i < 9 || i >= size - 9);
            menu.inventory.setItem(i, pane(corner ? 13 : 15)); // black frame, green corners
        }
    }

    private void bottomBar(Menu menu) {
        int size = menu.inventory.getSize();
        for (int i = size - 9; i < size; i++) menu.inventory.setItem(i, pane(i == size - 9 || i == size - 1 ? 13 : 15));
    }

    private void put(Menu menu, int slot, ItemStack item, String action) {
        menu.inventory.setItem(slot, item);
        if (action != null) menu.actions.put(slot, action);
    }

    private boolean allowed(Player p, String permission) {
        return p.hasPermission(permission) || p.hasPermission("wasabi.admin");
    }

    private static String vl(double v) {
        return Text.fmt(Math.round(v * 10) / 10.0);
    }

    private void clickSound(Player p) {
        try {
            p.playSound(p.getLocation(), Sound.CLICK, 0.6f, 1.4f);
        } catch (RuntimeException e) {
            if (!soundWarned) {
                soundWarned = true;
                plugin.getLog().warn("GUI click sound unavailable on this server (" + e + "); menus stay silent.");
            }
        }
    }

    public void openMain(Player staff, int page) {
        if (!allowed(staff, "wasabi.command.gui")) return;
        List<Player> online = new ArrayList<Player>(plugin.getServer().getOnlinePlayers());
        online.sort(new Comparator<Player>() {
            @Override
            public int compare(Player a, Player b) {
                PlayerData da = plugin.getPlayers().get(a), db = plugin.getPlayers().get(b);
                double va = da == null ? 0 : da.totalViolations(), vb = db == null ? 0 : db.totalViolations();
                int c = Double.compare(vb, va);
                return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        int pages = Math.max(1, (online.size() + 44) / 45);
        page = Math.max(0, Math.min(pages - 1, page));
        Menu menu = create(Type.MAIN, null, null, page, 54, "{p}&lWasabi {m}» {t}Players");
        bottomBar(menu);
        double alert = plugin.getConfiguration().standardThreshold(), esc = plugin.getConfiguration().escalatedThreshold();
        int slot = 0;
        for (int i = page * 45; i < Math.min(online.size(), (page + 1) * 45); i++) {
            Player p = online.get(i);
            PlayerData d = plugin.getPlayers().get(p);
            double total = d == null ? 0 : d.totalViolations();
            List<String> lore = new ArrayList<String>();
            lore.add("{m}" + p.getWorld().getName() + " · " + p.getGameMode().name().toLowerCase(Locale.ROOT));
            lore.add("");
            lore.add("{t}Ping: " + (d == null ? "{m}?" : Style.ping(d.ping())));
            lore.add("{t}Violations: " + Style.vlColor(total, alert, esc) + vl(total));
            lore.add(Style.bar(total, esc * 1.5, 20, alert, esc));
            String top = d == null ? null : topCheck(d);
            if (top != null) lore.add("{t}Top check: " + top);
            lore.add("{t}Status: " + status(p));
            lore.add("");
            lore.add("{m}» {a}Click to manage");
            ItemStack h = head(p.getName(), Style.vlColor(total, alert, esc) + "&l" + p.getName(), lore);
            if (plugin.getModeration().isFrozen(p.getUniqueId())) glow(h);
            put(menu, slot++, h, "player:" + p.getUniqueId());
        }
        if (online.isEmpty()) put(menu, 22, item(Material.BARRIER, "{m}Nobody online"), null);
        if (page > 0) put(menu, 45, item(Material.ARROW, "{a}« Previous page", "{m}Page " + page + "/" + pages), "page:" + (page - 1));
        if (allowed(staff, "wasabi.admin")) {
            put(menu, 47, item(Material.ENCHANTED_BOOK, "{p}&lChecks", "{t}Enable, disable and silence checks", "", "{m}» {a}Click to open"), "checks");
        }
        put(menu, 49, serverInfo(), "refresh");
        if (allowed(staff, "wasabi.command.unban")) {
            put(menu, 51, item(Material.IRON_FENCE, "{b}&lBans", "{t}Active bans: {v}" + plugin.getBans().activeBans().size(),
                    "{t}Shift-click a ban to lift it", "", "{m}» {a}Click to open"), "bans:0");
        }
        if (page < pages - 1) put(menu, 53, item(Material.ARROW, "{a}Next page »", "{m}Page " + (page + 2) + "/" + pages), "page:" + (page + 1));
        staff.openInventory(menu.inventory);
    }

    private ItemStack serverInfo() {
        boolean alertsOnly = plugin.getConfiguration().alertsOnly();
        int enabled = 0;
        for (Check c : plugin.getDetection().getChecks()) if (c.isEnabled()) enabled++;
        return item(Material.EMERALD, "{p}&lWasabi Anticheat",
                "{t}Version: {v}" + plugin.getDescription().getVersion(),
                "{t}TPS: " + Style.tps(plugin.getTps().getTps()),
                "{t}Players: {v}" + plugin.getServer().getOnlinePlayers().size(),
                "{t}Checks: {v}" + enabled + "{m}/" + plugin.getDetection().getChecks().size(),
                "{t}Mode: " + (alertsOnly ? "{w}alerts only" : "{g}enforcement"),
                "",
                "{m}» {a}Click to refresh");
    }

    private String status(Player p) {
        List<String> s = new ArrayList<String>();
        if (plugin.getModeration().isFrozen(p.getUniqueId())) s.add("{b}frozen");
        if (plugin.getKicks().isAnimating(p.getUniqueId())) s.add("{w}being kicked");
        return s.isEmpty() ? "{g}free" : String.join("{m}, ", s);
    }

    private String topCheck(PlayerData d) {
        Check best = null;
        double bestVl = 0.5;
        for (Check c : plugin.getDetection().getChecks()) {
            ViolationRecord r = d.violationIfPresent(c.getId());
            if (r != null && r.vl > bestVl) {
                best = c;
                bestVl = r.vl;
            }
        }
        if (best == null) return null;
        return Style.vlColor(bestVl, best.getSettings().alertThreshold, best.getSettings().escalatedThreshold) + best.getName() + " {v}" + Math.round(bestVl);
    }

    public void openPlayer(Player staff, UUID target) {
        if (!allowed(staff, "wasabi.command.gui")) return;
        Player t = plugin.getServer().getPlayer(target);
        if (t == null) {
            BanRecord ban = plugin.getBans().getActiveBan(target);
            if (ban != null) {
                openBanned(staff, ban);
                return;
            }
            staff.sendMessage(plugin.getConfiguration().msg("player-offline"));
            return;
        }
        PlayerData d = plugin.getPlayers().get(t);
        Menu menu = create(Type.PLAYER, target, t.getName(), 0, 54, "{p}&lWasabi {m}» {v}" + t.getName());
        frame(menu);
        double alert = plugin.getConfiguration().standardThreshold(), esc = plugin.getConfiguration().escalatedThreshold();
        double total = d == null ? 0 : d.totalViolations();

        List<String> info = new ArrayList<String>();
        if (d != null) {
            info.add("{t}Ping: " + Style.ping(d.ping()) + " {m}(jitter " + d.transactionJitter + "ms)");
            info.add("{t}Client: {v}" + (d.brand == null ? "unknown" : Text.sanitize(d.brand)));
            info.add("{t}Sensitivity: {v}" + (d.sensitivity.isResolved() ? Math.round(d.sensitivity.getSensitivity() * 100) + "%" : "{m}unresolved"));
            info.add("{t}Suspicion: " + plugin.getAutoMod().meter(plugin.getAutoMod().score(d)));
            info.add("{t}Trust: {v}" + vl(plugin.getTrust().score(d) * 100) + "%");
            if (d.profile != null) {
                info.add("{t}Playtime: {v}" + TimeUtil.formatDuration(d.profile.playtimeMs) + " {m}(" + d.profile.sessions + " sessions)");
                info.add("{t}First seen: {v}" + TimeUtil.formatDate(d.profile.firstSeen, "yyyy-MM-dd"));
            }
        }
        info.add("{t}World: {v}" + t.getWorld().getName() + " {m}" + t.getLocation().getBlockX() + ", " + t.getLocation().getBlockY() + ", " + t.getLocation().getBlockZ());
        info.add("{t}Game mode: {v}" + t.getGameMode().name().toLowerCase(Locale.ROOT));
        put(menu, 4, head(t.getName(), "{p}&l" + t.getName(), info), null);

        put(menu, 10, item(Material.WATCH, "{p}&lPing", "{t}Transaction: " + (d == null ? "{m}?" : Style.ping(d.transactionPing)),
                "{t}Keep-alive: " + (d == null ? "{m}?" : Style.ping(d.keepAlivePing)), "{t}Jitter: {v}" + (d == null ? "?" : d.transactionJitter + "ms")), null);

        List<String> vlLore = new ArrayList<String>();
        vlLore.add("{t}Total: " + Style.vlColor(total, alert, esc) + vl(total));
        vlLore.add(Style.bar(total, esc * 1.5, 20, alert, esc));
        vlLore.add("{t}Flags this session: {v}" + (d == null ? 0 : d.sessionFlags));
        if (allowed(staff, "wasabi.command.clear")) {
            vlLore.add("");
            vlLore.add("{m}» {a}Shift-click to clear all");
        }
        put(menu, 12, item(total >= esc ? Material.COAL_BLOCK : total >= alert ? Material.SLIME_BLOCK : Material.EMERALD_BLOCK,
                "{p}&lTotal violations", vlLore), "clearall");

        int active = 0, bypassed = 0, disabled = 0;
        for (Check c : plugin.getDetection().getChecks()) {
            if (!c.isEnabled()) disabled++;
            else if (d != null && d.isBypassing(c.getId())) bypassed++;
            else active++;
        }
        put(menu, 14, item(Material.BOOK_AND_QUILL, "{p}&lActive checks",
                "{t}Active: {g}" + active, "{t}Bypassed: " + (bypassed > 0 ? "{w}" : "{v}") + bypassed, "{t}Disabled: {v}" + disabled,
                "", "{m}» {a}Click for the full list in chat"), "checklist");

        boolean frozen = plugin.getModeration().isFrozen(target);
        List<String> pun = new ArrayList<String>();
        pun.add("{t}Frozen: " + (frozen ? "{b}yes" : "{g}no"));
        pun.add("{t}Banned: {g}no {m}(online)");
        pun.add("{t}Being kicked: " + (plugin.getKicks().isAnimating(target) ? "{w}yes" : "{g}no"));
        pun.add("{t}Server mode: " + (plugin.getConfiguration().alertsOnly() ? "{w}alerts only" : "{g}enforcement"));
        pun.add("{t}Combat mitigation: " + (d != null && plugin.getMitigation().isMitigated(d)
                ? "{b}active {m}(" + Math.round(d.mitigateLevel * 100) + "% of hits cancelled)" : "{g}off"));
        pun.add("{t}Ban wave: " + (plugin.getBanWaves().isQueued(target) ? "{b}queued" : "{g}not queued"));
        put(menu, 16, item(frozen ? Material.PACKED_ICE : Material.IRON_CHESTPLATE, "{p}&lPunishment status", pun), null);

        List<Object[]> rows = new ArrayList<Object[]>();
        if (d != null) {
            for (Check c : plugin.getDetection().getChecks()) {
                ViolationRecord r = d.violationIfPresent(c.getId());
                if (r != null && (r.vl >= 0.05 || r.flagsThisSession > 0)) rows.add(new Object[]{c, r});
            }
        }
        rows.sort(new Comparator<Object[]>() {
            @Override
            public int compare(Object[] x, Object[] y) {
                return Double.compare(((ViolationRecord) y[1]).vl, ((ViolationRecord) x[1]).vl);
            }
        });
        if (rows.isEmpty()) {
            put(menu, 22, item(Material.STAINED_GLASS, 5, "{g}&lNo violations", "{t}This player has not been flagged."), null);
        }
        for (int i = 0; i < Math.min(rows.size(), CHECK_SLOTS.length); i++) {
            Check c = (Check) rows.get(i)[0];
            ViolationRecord r = (ViolationRecord) rows.get(i)[1];
            CheckSettings st = c.getSettings();
            int color = r.vl >= st.escalatedThreshold ? 15 : r.vl >= st.alertThreshold ? 13 : r.vl >= 0.5 ? 5 : 0; // black / green / lime / white
            List<String> lore = new ArrayList<String>();
            lore.add("{m}" + c.getCategory().getDisplay() + (st.experimental ? " · experimental" : "") + (st.silent ? " · silent" : ""));
            lore.add("");
            lore.add("{t}VL: " + Style.vlColor(r.vl, st.alertThreshold, st.escalatedThreshold) + vl(r.vl) + " {m}(peak " + vl(r.peak) + ")");
            lore.add(Style.bar(r.vl, st.escalatedThreshold * 1.5, 20, st.alertThreshold, st.escalatedThreshold));
            lore.add("{t}Flags this session: {v}" + r.flagsThisSession);
            lore.add("{t}Alert at {v}" + Text.fmt(st.alertThreshold) + "{t}, escalated at {v}" + Text.fmt(st.escalatedThreshold));
            lore.add("");
            lore.add("{m}» {a}Click to view recent flags");
            if (allowed(staff, "wasabi.command.clear")) lore.add("{m}» {a}Shift-click to clear");
            ItemStack it = item(Material.STAINED_CLAY, color, Style.vlColor(r.vl, st.alertThreshold, st.escalatedThreshold) + "&l" + c.getName(), lore);
            it.setAmount(Math.max(1, Math.min(64, (int) Math.round(r.vl))));
            put(menu, CHECK_SLOTS[i], it, "check:" + c.getName());
        }
        if (rows.size() > CHECK_SLOTS.length) {
            put(menu, 35, item(Material.PAPER, "{m}+" + (rows.size() - CHECK_SLOTS.length) + " more", "{t}See /wasabi violations " + t.getName()), null);
        }

        if (allowed(staff, frozen ? "wasabi.command.thaw" : "wasabi.command.freeze")) {
            put(menu, 37, item(frozen ? Material.LAVA_BUCKET : Material.ICE, frozen ? "{g}&lThaw" : "{a}&lFreeze",
                    frozen ? "{t}Release the player" : "{t}Freeze the player for inspection"), frozen ? "thaw" : "freeze");
        }
        if (allowed(staff, "wasabi.command.warn")) {
            put(menu, 38, item(Material.SIGN, "{w}&lWarn", "{t}Message: {v}" + plugin.getConfiguration().str("gui.warn-message", "Your gameplay is being reviewed by staff.")), "warn");
        }
        if (allowed(staff, "wasabi.command.kick")) {
            put(menu, 39, item(Material.IRON_DOOR, "{w}&lKick", "{t}Reason: {v}" + plugin.getConfiguration().str("gui.kick-reason", "Kicked by staff"),
                    "{m}Plays the kick animation"), "kick");
        }
        if (allowed(staff, "wasabi.command.ban")) {
            put(menu, 40, item(Material.BARRIER, "{b}&lBan...", "{t}Choose a reason and duration"), "ban");
        }
        if (allowed(staff, "wasabi.command.spec") && !t.equals(staff)) {
            put(menu, 41, item(Material.EYE_OF_ENDER, "{a}&lSpectate", "{t}Watch live in spectator mode", "{m}/wasabi spec off to return"), "spec");
        }
        if (allowed(staff, "wasabi.command.replay") && !t.equals(staff)) {
            int recent = d == null ? 0 : plugin.getReplays().recentFlags(d, 30);
            put(menu, 42, item(Material.RECORD_7, "{a}&lReplay", "{t}Replay their last fight: they and", "{t}everyone they fought, as ghosts",
                    "{t}only you can see, with every flag", "{t}marked as it happened.", "",
                    recent > 0 ? "{t}Flags in the last 30s: {a}" + recent : "{m}No flags in the last 30s"), "replay");
        }
        if (allowed(staff, "wasabi.command.bot") && !t.equals(staff)) {
            boolean running = plugin.getBots().isRunning(target);
            put(menu, 47, item(Material.SKULL_ITEM, "{b}&lBot test", "{t}Spawn a hidden fake player that only",
                    "{t}they can see, circling behind them.", "{t}KillAura hits it; legit players can't.",
                    "", running ? "{w}Running..." : "{m}» {a}Click to start"), "bot");
        }
        if (allowed(staff, "wasabi.admin")) {
            put(menu, 43, item(Material.REDSTONE, "{t}&lEvidence dump", "{t}Write movement log, flags and", "{t}violation levels to logs/evidence"), "dump");
        }
        put(menu, 45, item(Material.ARROW, "{t}« Back"), "back");
        put(menu, 49, item(Material.NETHER_STAR, "{a}Refresh"), "refresh");
        staff.openInventory(menu.inventory);
    }

    /** Panel for an offline, banned player: ban details and an unban button. */
    private void openBanned(Player staff, BanRecord b) {
        Menu menu = create(Type.PLAYER, b.getUuid(), b.getName(), 0, 27, "{b}&lBanned {m}» {v}" + b.getName());
        frame(menu);
        long now = System.currentTimeMillis();
        put(menu, 11, head(b.getName(), "{v}&l" + b.getName(), Arrays.asList("{t}Offline", "{t}Banned: {b}yes")), null);
        put(menu, 13, item(Material.PAPER, "{b}&lBan #" + b.getId(),
                "{t}Reason: {v}" + Text.sanitize(b.getReason()), "{t}Issued by: {v}" + plugin.getBans().issuer(),
                "{t}Date: {v}" + TimeUtil.formatDate(b.getCreated(), "yyyy-MM-dd HH:mm"),
                "{t}Length: {v}" + (b.isPermanent() ? "permanent" : TimeUtil.formatDuration(b.getDurationMs())),
                "{t}Remaining: {v}" + (b.isPermanent() ? "never expires" : TimeUtil.formatDuration(b.getRemainingMs(now))),
                "{t}Automatic: {v}" + (b.isAutomatic() ? "yes" : "no")), null);
        if (allowed(staff, "wasabi.command.unban")) {
            put(menu, 15, item(Material.EMERALD, "{g}&lUnban", "{t}Lift this ban", "", "{m}» {a}Shift-click to confirm"), "unban");
        }
        put(menu, 18, item(Material.ARROW, "{t}« Back"), "bans:0");
        staff.openInventory(menu.inventory);
    }

    private void openCheckFlags(Player staff, UUID target, String check) {
        Player t = plugin.getServer().getPlayer(target);
        if (t == null) {
            staff.sendMessage(plugin.getConfiguration().msg("player-offline"));
            return;
        }
        PlayerData d = plugin.getPlayers().get(t);
        Menu menu = create(Type.CHECK_FLAGS, target, t.getName(), 0, 54, "{p}" + check + " {m}» {v}" + t.getName());
        menu.extra = check;
        bottomBar(menu);
        int slot = 0;
        long now = System.currentTimeMillis();
        if (d != null) {
            for (FlagEntry fe : d.history) {
                if (slot >= 45) break;
                if (!fe.check.equalsIgnoreCase(check)) continue;
                List<String> lore = new ArrayList<String>();
                lore.add("{m}" + TimeUtil.formatDuration(Math.max(1000, now - fe.time)) + " ago (" + TimeUtil.formatDate(fe.time, "HH:mm:ss") + ")");
                lore.add("");
                for (String part : wrap(Text.sanitize(fe.info), 38)) lore.add("{t}" + part);
                lore.add("");
                lore.add("{t}Ping: " + Style.ping(fe.ping) + " {m}| {t}TPS: " + Style.tps(fe.tps));
                if (fe.experimental) lore.add("{a}experimental");
                put(menu, slot++, item(Material.PAPER, "{a}" + fe.check + " {t}VL {v}" + vl(fe.vl), lore), null);
            }
        }
        if (slot == 0) put(menu, 22, item(Material.BARRIER, "{m}No recent flags", "{t}Only the most recent flags of this session are kept."), null);
        put(menu, 45, item(Material.ARROW, "{t}« Back"), "player:" + target);
        if (allowed(staff, "wasabi.command.clear")) {
            put(menu, 49, item(Material.BUCKET, "{a}&lClear " + check, "{t}Reset this check's violation level"), "clear:" + check);
        }
        staff.openInventory(menu.inventory);
    }

    private static List<String> wrap(String s, int width) {
        List<String> out = new ArrayList<String>();
        StringBuilder line = new StringBuilder();
        for (String w : s.split(" ")) {
            if (line.length() > 0 && line.length() + w.length() + 1 > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(w);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    private void openBan(Player staff, UUID target, String name, String reason) {
        if (!allowed(staff, "wasabi.command.ban")) return;
        List<String> reasons = plugin.getConfiguration().list("gui.ban-reasons");
        if (reasons.isEmpty()) reasons = Arrays.asList(plugin.getConfiguration().str("gui.ban-reason", "Cheating"));
        if (reason == null) reason = reasons.get(0);
        Menu menu = create(Type.BAN, target, name, 0, 45, "{b}&lBan {m}» {v}" + name);
        menu.extra = reason;
        frame(menu);
        put(menu, 4, item(Material.BOOK, "{t}Reason: {v}" + reason, "{t}Pick a reason, then shift-click a duration."), null);
        int slot = 10;
        for (String r : reasons) {
            if (slot > 16) break;
            boolean sel = r.equals(reason);
            ItemStack it = item(Material.NAME_TAG, (sel ? "{g}&l■ " : "{t}") + r, sel ? "{g}Selected" : "{m}» {a}Click to select");
            if (sel) glow(it);
            put(menu, slot++, it, "reason:" + r);
        }
        List<String> durations = plugin.getConfiguration().list("gui.ban-durations");
        if (durations.isEmpty()) durations = Arrays.asList("1d", "7d", "30d", "perm");
        slot = 28;
        for (String dur : durations) {
            if (slot > 34) break;
            boolean perm = dur.equalsIgnoreCase("perm") || dur.equalsIgnoreCase("permanent");
            if (!perm && !TimeUtil.isDuration(dur)) continue;
            if (perm && plugin.getConfiguration().bool("ban-system.permanent-requires-permission", false) && !allowed(staff, "wasabi.command.ban.permanent")) continue;
            String label = perm ? "Permanent" : TimeUtil.formatDuration(TimeUtil.parseDuration(dur));
            put(menu, slot++, item(perm ? Material.REDSTONE_BLOCK : Material.REDSTONE, "{b}&l" + label,
                    "{t}Reason: {v}" + reason, "", "{m}» {b}Shift-click to ban"), "ban:" + dur);
        }
        put(menu, 36, item(Material.ARROW, "{t}« Back"), "player:" + target);
        staff.openInventory(menu.inventory);
    }

    private void openBans(Player staff, int page) {
        if (!allowed(staff, "wasabi.command.unban")) return;
        List<BanRecord> list = new ArrayList<BanRecord>(plugin.getBans().activeBans());
        list.sort(new Comparator<BanRecord>() {
            @Override
            public int compare(BanRecord x, BanRecord y) {
                return Long.compare(y.getCreated(), x.getCreated());
            }
        });
        int pages = Math.max(1, (list.size() + 44) / 45);
        page = Math.max(0, Math.min(pages - 1, page));
        Menu menu = create(Type.BANS, null, null, page, 54, "{b}&lBans {m}(" + list.size() + ")");
        bottomBar(menu);
        long now = System.currentTimeMillis();
        int slot = 0;
        for (int i = page * 45; i < Math.min(list.size(), (page + 1) * 45); i++) {
            BanRecord b = list.get(i);
            put(menu, slot++, head(b.getName(), "{v}&l" + b.getName(), Arrays.asList(
                    "{t}Reason: {v}" + Text.sanitize(b.getReason()),
                    "{t}Issued by: {v}" + plugin.getBans().issuer(),
                    "{t}Date: {v}" + TimeUtil.formatDate(b.getCreated(), "yyyy-MM-dd HH:mm"),
                    "{t}Remaining: " + (b.isPermanent() ? "{b}permanent" : "{w}" + TimeUtil.formatDuration(b.getRemainingMs(now))),
                    "",
                    "{m}» {g}Shift-click to unban")), "unban:" + b.getUuid() + ":" + b.getName());
        }
        if (list.isEmpty()) put(menu, 22, item(Material.EMERALD, "{g}No active bans"), null);
        if (page > 0) put(menu, 45, item(Material.ARROW, "{a}« Previous page"), "bans:" + (page - 1));
        put(menu, 49, item(Material.ARROW, "{t}« Back to players"), "page:0");
        if (page < pages - 1) put(menu, 53, item(Material.ARROW, "{a}Next page »"), "bans:" + (page + 1));
        staff.openInventory(menu.inventory);
    }

    private void openChecks(Player staff, int page) {
        if (!allowed(staff, "wasabi.admin")) return;
        List<Check> checks = new ArrayList<Check>(plugin.getDetection().getChecks());
        Collections.sort(checks, new Comparator<Check>() {
            @Override
            public int compare(Check a, Check b) {
                int c = a.getCategory().compareTo(b.getCategory());
                return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        int pages = Math.max(1, (checks.size() + 44) / 45);
        page = Math.max(0, Math.min(pages - 1, page));
        Menu menu = create(Type.CHECKS, null, null, page, 54, "{p}&lWasabi {m}» {t}Checks");
        bottomBar(menu);
        int slot = 0;
        for (int i = page * 45; i < Math.min(checks.size(), (page + 1) * 45); i++) {
            Check c = checks.get(i);
            CheckSettings st = c.getSettings();
            boolean on = c.isEnabled();
            int color = !on ? 15 : st.silent ? 7 : st.experimental ? 0 : 5; // black / gray / white / lime
            String state = !on ? "{b}disabled" : st.silent ? "{w}silent" : st.experimental ? "{a}experimental" : "{g}enabled";
            List<String> lore = new ArrayList<String>();
            lore.add("{m}" + c.getCategory().getDisplay());
            for (String part : wrap(c.getDescription(), 38)) lore.add("{t}" + part);
            lore.add("");
            lore.add("{t}State: " + state);
            lore.add("{t}Enabled: " + Style.onOff(on) + " {m}| {t}Silent: " + Style.yesNo(st.silent));
            lore.add("{t}Alert {v}" + Text.fmt(st.alertThreshold) + " {m}| {t}Escalated {v}" + Text.fmt(st.escalatedThreshold));
            lore.add("");
            lore.add("{m}» {a}Left-click {t}toggle enabled");
            lore.add("{m}» {a}Right-click {t}toggle silent");
            put(menu, slot++, item(Material.STAINED_CLAY, color, (on ? "{g}" : "{b}") + "&l" + c.getName(), lore), "toggle:" + c.getName());
        }
        if (page > 0) put(menu, 45, item(Material.ARROW, "{a}« Previous page"), "checks:" + (page - 1));
        put(menu, 48, item(Material.STAINED_CLAY, 5, "{g}Lime: enabled", "{w}Yellow: silent", "{a}Light blue: experimental", "{b}Red: disabled"), null);
        put(menu, 49, item(Material.ARROW, "{t}« Back to players"), "page:0");
        if (page < pages - 1) put(menu, 53, item(Material.ARROW, "{a}Next page »"), "checks:" + (page + 1));
        staff.openInventory(menu.inventory);
    }

    public void closeAll() {
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (p.getOpenInventory() != null && p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        InventoryHolder holder = e.getView().getTopInventory().getHolder();
        if (!(holder instanceof Menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;
        final Player staff = (Player) e.getWhoClicked();
        final Menu menu = (Menu) holder;
        final String action = menu.actions.get(e.getRawSlot());
        if (action == null) return;
        final ClickType click = e.getClick();
        // run next tick: opening / closing inventories inside a click event is unsafe in 1.8
        plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
            @Override
            public void run() {
                try {
                    handle(staff, menu, action, click);
                } catch (RuntimeException ex) {
                    plugin.getLog().error("GUI action " + action, ex);
                }
            }
        });
    }

    private void done(Player staff, String message) {
        staff.sendMessage(Style.success(message));
    }

    private void handle(Player staff, Menu menu, String action, ClickType click) {
        if (!staff.isOnline()) return;
        clickSound(staff);
        boolean shift = click.isShiftClick();
        if (action.equals("refresh")) {
            if (menu.type == Type.PLAYER) openPlayer(staff, menu.target);
            else openMain(staff, menu.page);
            return;
        }
        if (action.equals("back")) {
            openMain(staff, 0);
            return;
        }
        if (action.startsWith("page:")) {
            openMain(staff, Integer.parseInt(action.substring(5)));
            return;
        }
        if (action.equals("checks")) {
            openChecks(staff, 0);
            return;
        }
        if (action.startsWith("checks:")) {
            openChecks(staff, Integer.parseInt(action.substring(7)));
            return;
        }
        if (action.startsWith("bans:")) {
            openBans(staff, Integer.parseInt(action.substring(5)));
            return;
        }
        if (action.startsWith("player:")) {
            openPlayer(staff, UUID.fromString(action.substring(7)));
            return;
        }
        if (action.startsWith("toggle:")) {
            toggleCheck(staff, action.substring(7), click.isRightClick());
            openChecks(staff, menu.page);
            return;
        }
        if (action.startsWith("unban:")) {
            if (!shift || !allowed(staff, "wasabi.command.unban")) return;
            String[] parts = action.split(":", 3);
            unban(staff, UUID.fromString(parts[1]), parts[2]);
            openBans(staff, menu.page);
            return;
        }
        UUID target = menu.target;
        if (target == null) return;
        if (action.equals("unban")) {
            if (!shift || !allowed(staff, "wasabi.command.unban")) return;
            unban(staff, target, menu.targetName);
            openBans(staff, 0);
            return;
        }
        if (action.startsWith("reason:")) {
            openBan(staff, target, menu.targetName, action.substring(7));
            return;
        }
        if (action.startsWith("ban:")) {
            if (!shift || !allowed(staff, "wasabi.command.ban")) return;
            String dur = action.substring(4);
            long ms = dur.equalsIgnoreCase("perm") || dur.equalsIgnoreCase("permanent") ? -1 : TimeUtil.parseDuration(dur);
            String reason = menu.extra == null ? plugin.getConfiguration().str("gui.ban-reason", "Cheating") : menu.extra;
            Player tp = plugin.getServer().getPlayer(target);
            if (tp != null && tp.hasPermission("wasabi.admin") && !allowed(staff, "wasabi.admin")) {
                staff.sendMessage(Style.error("You cannot ban an administrator."));
                return;
            }
            BanManager.Result r = plugin.getBans().ban(target, menu.targetName, reason, ms, staff.getName(), false);
            staff.closeInventory();
            if (r == BanManager.Result.SUCCESS) {
                plugin.getModeration().recordStaffAction(staff.getName(), "BAN", menu.targetName, (ms == -1 ? "permanent" : dur) + " - " + reason + " (GUI)");
                done(staff, "Banned {v}" + menu.targetName + " {g}" + (ms == -1 ? "permanently" : "for " + TimeUtil.formatDuration(ms)) + "{g}: {v}" + reason);
            } else if (r == BanManager.Result.ALREADY_BANNED) {
                staff.sendMessage(Style.warning(menu.targetName + " is already banned."));
            } else {
                staff.sendMessage(Style.warning("The ban was cancelled by another plugin."));
            }
            return;
        }
        Player t = plugin.getServer().getPlayer(target);
        if (t == null) {
            staff.sendMessage(plugin.getConfiguration().msg("player-offline"));
            staff.closeInventory();
            return;
        }
        PlayerData d = plugin.getPlayers().get(t);
        if (action.startsWith("check:")) {
            String check = action.substring(6);
            if (shift) {
                clearCheck(staff, t, d, check);
                openPlayer(staff, target);
            } else {
                openCheckFlags(staff, target, check);
            }
            return;
        }
        if (action.startsWith("clear:")) {
            clearCheck(staff, t, d, action.substring(6));
            openPlayer(staff, target);
            return;
        }
        switch (action) {
            case "clearall":
                if (!shift || !allowed(staff, "wasabi.command.clear") || d == null) return;
                plugin.getViolations().clear(d, null);
                plugin.getModeration().recordStaffAction(staff.getName(), "CLEAR", t.getName(), "all (GUI)");
                done(staff, "Cleared all violations of {v}" + t.getName() + "{g}.");
                openPlayer(staff, target);
                break;
            case "checklist":
                staff.closeInventory();
                staff.performCommand("wasabi checks " + t.getName());
                break;
            case "freeze":
                if (!allowed(staff, "wasabi.command.freeze")) return;
                if (t.hasPermission("wasabi.admin") && !allowed(staff, "wasabi.admin")) return;
                if (plugin.getModeration().freeze(t, staff)) plugin.getModeration().recordStaffAction(staff.getName(), "FREEZE", t.getName(), "GUI");
                openPlayer(staff, target);
                break;
            case "thaw":
                if (!allowed(staff, "wasabi.command.thaw")) return;
                if (plugin.getModeration().thaw(target, t.getName(), staff)) plugin.getModeration().recordStaffAction(staff.getName(), "THAW", t.getName(), "GUI");
                openPlayer(staff, target);
                break;
            case "spec":
                if (!allowed(staff, "wasabi.command.spec") || t.equals(staff)) return;
                staff.closeInventory();
                plugin.getReplays().stop(staff, false);
                plugin.getModeration().spectate(staff, t);
                plugin.getModeration().recordStaffAction(staff.getName(), "SPECTATE", t.getName(), "GUI");
                staff.sendMessage(Style.info("Spectating {v}" + t.getName() + "{t}. Use {v}/wasabi spec off {t}to return."));
                break;
            case "bot":
                if (!allowed(staff, "wasabi.command.bot") || t.equals(staff)) return;
                staff.closeInventory();
                staff.performCommand("wasabi bot " + t.getName());
                break;
            case "replay":
                if (!allowed(staff, "wasabi.command.replay") || t.equals(staff)) return;
                staff.closeInventory();
                staff.performCommand("wasabi replay " + t.getName());
                break;
            case "warn":
                if (!allowed(staff, "wasabi.command.warn")) return;
                String message = plugin.getConfiguration().str("gui.warn-message", "Your gameplay is being reviewed by staff.");
                plugin.getModeration().warn(t, staff, message);
                plugin.getModeration().recordStaffAction(staff.getName(), "WARN", t.getName(), message + " (GUI)");
                done(staff, "Warned {v}" + t.getName() + "{g}.");
                break;
            case "kick":
                if (!allowed(staff, "wasabi.command.kick")) return;
                if (t.hasPermission("wasabi.admin") && !allowed(staff, "wasabi.admin")) return;
                staff.closeInventory();
                String reason = plugin.getConfiguration().str("gui.kick-reason", "Kicked by staff");
                if (plugin.getPunishments().kick(t, reason, staff.getName(), false, false)) {
                    plugin.getModeration().recordStaffAction(staff.getName(), "KICK", t.getName(), reason + " (GUI)");
                    done(staff, "Kicking {v}" + t.getName() + "{g}.");
                }
                break;
            case "ban":
                openBan(staff, target, t.getName(), null);
                break;
            case "dump":
                if (!allowed(staff, "wasabi.admin") || d == null) return;
                plugin.getPunishments().writeEvidenceNow(d, null, "manual dump by " + staff.getName());
                plugin.getModeration().recordStaffAction(staff.getName(), "DUMP", t.getName(), "GUI");
                done(staff, "Evidence of {v}" + t.getName() + " {g}is being written to {v}logs/evidence/{g}.");
                break;
            default:
                break;
        }
    }

    private void clearCheck(Player staff, Player t, PlayerData d, String check) {
        if (!allowed(staff, "wasabi.command.clear") || d == null) return;
        Check c = plugin.getDetection().getCheck(check);
        if (c == null) return;
        plugin.getViolations().clear(d, c);
        plugin.getModeration().recordStaffAction(staff.getName(), "CLEAR", t.getName(), c.getName() + " (GUI)");
        done(staff, "Cleared {v}" + c.getName() + " {g}of {v}" + t.getName() + "{g}.");
    }

    private void unban(Player staff, UUID uuid, String name) {
        if (plugin.getBans().unban(uuid, staff.getName())) {
            plugin.getModeration().recordStaffAction(staff.getName(), "UNBAN", name, "GUI");
            done(staff, "Unbanned {v}" + name + "{g}.");
        } else {
            staff.sendMessage(Style.warning(name + " is not banned."));
        }
    }

    private void toggleCheck(Player staff, String name, boolean silent) {
        if (!allowed(staff, "wasabi.admin")) return;
        Check c = plugin.getDetection().getCheck(name);
        if (c == null) return;
        String path = "checks." + c.getCategory().configKey() + "." + c.getName().toLowerCase(Locale.ROOT) + "." + (silent ? "silent" : "enabled");
        boolean value = silent ? !c.getSettings().silent : !c.isEnabled();
        try {
            plugin.getConfiguration().setAndSave(path, value);
        } catch (IOException e) {
            plugin.getLog().error("Saving config.yml from GUI", e);
            staff.sendMessage(Style.error("Could not save config.yml: " + e.getMessage()));
            return;
        }
        c.setSettings(silent ? c.getSettings().withSilent(value) : c.getSettings().withEnabled(value));
        plugin.getModeration().recordStaffAction(staff.getName(), silent ? "CHECK_SILENT" : "CHECK_ENABLED", c.getName(), value + " (GUI)");
    }
}
