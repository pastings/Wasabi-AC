package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Staff mode ({@code /wasabi staff}, {@code /staff}). The staff member's inventory, armour, game mode, location,
 * flight, health, hunger, experience and potion effects are saved (also to {@code staffmode/<uuid>.yml}, so nothing
 * is lost if the server crashes), they are vanished and can fly, and their hotbar becomes a tool belt:
 * <ul>
 * <li>Teleporter: right-click to teleport to the block you look at (up to 120 blocks).</li>
 * <li>Inspect: right-click a player to open their Wasabi panel.</li>
 * <li>Freeze: right-click a player to freeze or thaw them.</li>
 * <li>Random player / Top suspect: teleport to a random player, or to the player with the highest violation level.</li>
 * <li>Players: open the Wasabi player list.</li>
 * <li>Vanish: toggle vanish.</li>
 * <li>Leave: leave staff mode (everything is restored).</li>
 * </ul>
 * Tools cannot be dropped or moved, and building is blocked unless {@code staff-mode.allow-building}. Leaving the
 * server leaves staff mode. Main thread only.
 */
public final class StaffModeManager implements Listener {

    private static final String[] TOOLS = {"teleporter", "inspect", "freeze", "random", "suspect", "hub", "players", "vanish", "leave"};

    private static final class Saved {
        ItemStack[] contents, armor;
        GameMode mode;
        boolean allowFlight, flying, wasVanished;
        Location location;
        float exp;
        int level, food;
        double health;
        Collection<PotionEffect> effects;
    }

    private final Wasabi plugin;
    private final Map<UUID, Saved> active = new HashMap<UUID, Saved>();
    private final Set<UUID> restoring = new HashSet<UUID>();
    private final Random random = new Random();
    private final File folder;

    public StaffModeManager(Wasabi plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "staffmode");
    }

    public boolean isActive(Player p) {
        return active.containsKey(p.getUniqueId());
    }

    /** Toggles staff mode; returns the new state. */
    public boolean toggle(Player p) {
        if (isActive(p)) {
            disable(p, true);
            return false;
        }
        enable(p);
        return true;
    }

    public void enable(Player p) {
        if (isActive(p)) return;
        plugin.getReplays().stop(p, false);
        plugin.getModeration().stopSpectating(p);
        Saved s = new Saved();
        PlayerInventory inv = p.getInventory();
        s.contents = clone(inv.getContents());
        s.armor = clone(inv.getArmorContents());
        s.mode = p.getGameMode();
        s.allowFlight = p.getAllowFlight();
        s.flying = p.isFlying();
        s.location = p.getLocation();
        s.exp = p.getExp();
        s.level = p.getLevel();
        s.food = p.getFoodLevel();
        s.health = p.getHealth();
        s.effects = new ArrayList<PotionEffect>(p.getActivePotionEffects());
        s.wasVanished = plugin.getVanish().isVanished(p);
        persist(p.getUniqueId(), s);
        active.put(p.getUniqueId(), s);

        inv.clear();
        inv.setArmorContents(new ItemStack[4]);
        try {
            p.setGameMode(GameMode.valueOf(plugin.getConfiguration().str("staff-mode.gamemode", "SURVIVAL").toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            plugin.getLog().config("staff-mode.gamemode is not a game mode; using SURVIVAL");
            p.setGameMode(GameMode.SURVIVAL);
        }
        p.setAllowFlight(true);
        p.setFlying(true);
        p.setFoodLevel(20);
        if (!s.wasVanished) plugin.getVanish().vanish(p, plugin.getConfiguration().bool("staff-mode.fake-quit", true), false);
        giveTools(p);
        p.sendMessage(Style.header("Staff mode"));
        p.sendMessage(Style.row("Status", "{a}on {m}(vanished, flying, inventory saved)"));
        p.sendMessage(Style.line("{t}Right-click with the tools in your hotbar. {m}Leave with the barrier or {v}/staff{m}."));
        p.sendMessage(Style.footer());
    }

    public void disable(Player p, boolean message) {
        Saved s = active.remove(p.getUniqueId());
        if (s == null) return;
        restore(p, s);
        if (!s.wasVanished) plugin.getVanish().unvanish(p, message && plugin.getConfiguration().bool("staff-mode.fake-quit", true));
        delete(p.getUniqueId());
        if (message) p.sendMessage(Style.info("Staff mode {v}off{t}. Your inventory and location were restored."));
    }

    private void restore(Player p, Saved s) {
        PlayerInventory inv = p.getInventory();
        inv.clear();
        inv.setContents(s.contents);
        inv.setArmorContents(s.armor);
        p.setGameMode(s.mode);
        if (s.location != null && s.location.getWorld() != null) p.teleport(s.location);
        p.setAllowFlight(s.allowFlight);
        p.setFlying(s.allowFlight && s.flying);
        p.setExp(s.exp);
        p.setLevel(s.level);
        p.setFoodLevel(s.food);
        p.setHealth(Math.min(p.getMaxHealth(), Math.max(0.5, s.health)));
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        if (s.effects != null) p.addPotionEffects(s.effects);
        p.updateInventory();
    }

    public void disableAll() {
        for (UUID id : new ArrayList<UUID>(active.keySet())) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) disable(p, false);
        }
        active.clear();
    }

    private void giveTools(Player p) {
        PlayerInventory inv = p.getInventory();
        inv.setItem(0, tool(Material.COMPASS, 0, "{a}&lTeleporter", "{t}Right-click: teleport to the", "{t}block you are looking at"));
        inv.setItem(1, tool(Material.BOOK, 0, "{a}&lInspect", "{t}Right-click a player to open", "{t}their Wasabi panel"));
        inv.setItem(2, tool(Material.PACKED_ICE, 0, "{a}&lFreeze", "{t}Right-click a player to", "{t}freeze or thaw them"));
        inv.setItem(3, tool(Material.EYE_OF_ENDER, 0, "{a}&lRandom player", "{t}Right-click: teleport to", "{t}a random player"));
        inv.setItem(4, tool(Material.NETHER_STAR, 0, "{a}&lTop suspect", "{t}Right-click: teleport to the", "{t}player with the highest VL"));
        inv.setItem(5, tool(Material.COMPASS, 0, "{a}&lStaff hub", "{t}Right-click: suspects ranked by", "{t}suspicion, reports, settings"));
        inv.setItem(6, tool(Material.SKULL_ITEM, 3, "{a}&lPlayers", "{t}Right-click: open the", "{t}Wasabi player list"));
        updateVanishTool(p);
        inv.setItem(8, tool(Material.BARRIER, 0, "{p}&lLeave staff mode", "{t}Restores your inventory,", "{t}location and game mode"));
        p.updateInventory();
    }

    /** Puts the vanish dye in the hotbar, reflecting the current state. */
    public void updateVanishTool(Player p) {
        if (!isActive(p)) return;
        boolean v = plugin.getVanish().isVanished(p);
        p.getInventory().setItem(7, tool(Material.INK_SACK, v ? 10 : 8, v ? "{a}&lVanished" : "{m}&lVisible",
                "{t}Right-click to " + (v ? "become visible" : "vanish")));
    }

    private static ItemStack tool(Material m, int data, String name, String... lore) {
        ItemStack it = new ItemStack(m, 1, (short) data);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(Style.fmt(name));
        List<String> l = new ArrayList<String>();
        for (String s : lore) l.add(Style.fmt(s));
        l.add(Style.fmt("{m}Wasabi staff tool"));
        meta.setLore(l);
        it.setItemMeta(meta);
        return it;
    }

    /** Which tool the player holds (by hotbar slot, checked against the item), or null. */
    private String held(Player p) {
        if (!isActive(p)) return null;
        int slot = p.getInventory().getHeldItemSlot();
        ItemStack it = p.getItemInHand();
        if (it == null || !it.hasItemMeta() || !it.getItemMeta().hasLore()) return null;
        List<String> lore = it.getItemMeta().getLore();
        if (lore.isEmpty() || !Text.strip(lore.get(lore.size() - 1)).equals("Wasabi staff tool")) return null;
        return slot < TOOLS.length ? TOOLS[slot] : null;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!isActive(p)) return;
        Action a = e.getAction();
        if (a == Action.PHYSICAL) return;
        String tool = held(p);
        if (tool == null) {
            if (!plugin.getConfiguration().bool("staff-mode.allow-building", false)
                    && (a == Action.RIGHT_CLICK_BLOCK || a == Action.LEFT_CLICK_BLOCK)) e.setCancelled(true);
            return;
        }
        e.setCancelled(true);
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        switch (tool) {
            case "teleporter": {
                Block b = p.getTargetBlock((Set<Material>) null, 120);
                if (b == null || b.getType() == Material.AIR) {
                    p.sendMessage(Style.error("No block in sight."));
                    return;
                }
                Location to = b.getLocation().add(0.5, 1, 0.5);
                while (to.getBlock().getType().isSolid() && to.getY() < 256) to.add(0, 1, 0);
                to.setYaw(p.getLocation().getYaw());
                to.setPitch(p.getLocation().getPitch());
                p.teleport(to);
                break;
            }
            case "random": {
                List<Player> others = targets(p);
                if (others.isEmpty()) {
                    p.sendMessage(Style.error("Nobody else is online."));
                    return;
                }
                Player t = others.get(random.nextInt(others.size()));
                p.teleport(t.getLocation());
                p.sendMessage(Style.info("Teleported to {v}" + t.getName() + "{t}."));
                break;
            }
            case "suspect": {
                // highest AutoMod suspicion first, total VL as the tie-breaker
                Player best = null;
                double bestVl = 0, bestScore = -1;
                for (Player t : targets(p)) {
                    PlayerData d = plugin.getPlayers().get(t);
                    if (d == null || d.totalViolations() <= 0) continue;
                    double sc = plugin.getAutoMod().cachedScore(t.getUniqueId());
                    if (sc > bestScore || (sc == bestScore && d.totalViolations() > bestVl)) {
                        bestScore = sc;
                        bestVl = d.totalViolations();
                        best = t;
                    }
                }
                if (best == null) {
                    p.sendMessage(Style.info("Nobody has any violations right now."));
                    return;
                }
                p.teleport(best.getLocation());
                p.sendMessage(Style.info("Teleported to {v}" + best.getName() + " {m}(" + Text.fmt(Math.round(bestVl * 10) / 10.0) + " VL)"));
                break;
            }
            case "players":
                p.performCommand("wasabi gui");
                break;
            case "hub":
                plugin.getHub().open(p);
                break;
            case "vanish":
                plugin.getVanish().toggle(p);
                updateVanishTool(p);
                break;
            case "leave":
                disable(p, true);
                break;
            default:
                break;
        }
    }

    private List<Player> targets(Player staff) {
        List<Player> l = new ArrayList<Player>();
        for (Player t : plugin.getServer().getOnlinePlayers()) {
            if (!t.equals(staff) && !isActive(t) && !plugin.getVanish().isVanished(t)) l.add(t);
        }
        return l;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        String tool = held(p);
        if (tool == null) return;
        e.setCancelled(true);
        if (!(e.getRightClicked() instanceof Player)) return;
        Player t = (Player) e.getRightClicked();
        if (tool.equals("inspect")) {
            p.performCommand("wasabi gui " + t.getName());
        } else if (tool.equals("freeze")) {
            if (plugin.getModeration().isFrozen(t.getUniqueId())) p.performCommand("wasabi thaw " + t.getName());
            else p.performCommand("wasabi freeze " + t.getName());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (isActive(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player) || !isActive((Player) e.getWhoClicked())) return;
        // tools stay where they are; Wasabi's own menus (the top inventory) keep working
        if (e.getClickedInventory() == null || e.getClickedInventory().equals(e.getWhoClicked().getInventory())
                || e.isShiftClick() || e.getHotbarButton() >= 0) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (isActive(e.getPlayer()) && !plugin.getConfiguration().bool("staff-mode.allow-building", false)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (isActive(e.getPlayer()) && !plugin.getConfiguration().bool("staff-mode.allow-building", false)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        Saved s = active.remove(p.getUniqueId());
        if (s == null) return;
        restore(p, s); // before the server saves the player file
        delete(p.getUniqueId());
        // stays vanished through the quit event (no quit message); forgotten afterwards unless it was their own vanish
        if (!s.wasVanished) plugin.getVanish().markTemporary(p);
    }

    /** A staff member whose staff mode was interrupted by a crash gets their saved inventory back on join. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        File f = file(p.getUniqueId());
        if (!f.exists() || isActive(p)) return;
        Saved s = load(f);
        if (s == null) return;
        restore(p, s);
        delete(p.getUniqueId());
        p.sendMessage(Style.info("Your inventory from an interrupted staff-mode session was restored."));
        plugin.getLog().info("Restored the staff-mode inventory of " + p.getName() + " after an interrupted session");
    }

    private File file(UUID id) {
        return new File(folder, id + ".yml");
    }

    private void persist(UUID id, Saved s) {
        YamlConfiguration y = new YamlConfiguration();
        for (int i = 0; i < s.contents.length; i++) if (s.contents[i] != null) y.set("contents." + i, s.contents[i]);
        for (int i = 0; i < s.armor.length; i++) if (s.armor[i] != null) y.set("armor." + i, s.armor[i]);
        y.set("contents-size", s.contents.length);
        y.set("mode", s.mode.name());
        y.set("allow-flight", s.allowFlight);
        y.set("flying", s.flying);
        y.set("location", s.location == null ? null : s.location.getWorld().getName() + "," + s.location.getX() + ","
                + s.location.getY() + "," + s.location.getZ() + "," + s.location.getYaw() + "," + s.location.getPitch());
        y.set("exp", (double) s.exp);
        y.set("level", s.level);
        y.set("food", s.food);
        y.set("health", s.health);
        y.set("effects", new ArrayList<PotionEffect>(s.effects));
        try {
            if (!folder.exists() && !folder.mkdirs()) throw new IOException("Could not create " + folder);
            y.save(file(id));
        } catch (IOException e) {
            plugin.getLog().error("Saving the staff-mode inventory backup of " + id, e);
        }
    }

    @SuppressWarnings("unchecked")
    private Saved load(File f) {
        try {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            Saved s = new Saved();
            s.contents = new ItemStack[Math.max(36, y.getInt("contents-size", 36))];
            s.armor = new ItemStack[4];
            ConfigurationSection c = y.getConfigurationSection("contents");
            if (c != null) for (String k : c.getKeys(false)) s.contents[Integer.parseInt(k)] = c.getItemStack(k);
            ConfigurationSection a = y.getConfigurationSection("armor");
            if (a != null) for (String k : a.getKeys(false)) s.armor[Integer.parseInt(k)] = a.getItemStack(k);
            s.mode = GameMode.valueOf(y.getString("mode", "SURVIVAL"));
            s.allowFlight = y.getBoolean("allow-flight");
            s.flying = y.getBoolean("flying");
            String loc = y.getString("location");
            if (loc != null) {
                String[] parts = loc.split(",");
                org.bukkit.World w = plugin.getServer().getWorld(parts[0]);
                if (w != null) s.location = new Location(w, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                        Double.parseDouble(parts[3]), Float.parseFloat(parts[4]), Float.parseFloat(parts[5]));
            }
            s.exp = (float) y.getDouble("exp");
            s.level = y.getInt("level");
            s.food = y.getInt("food", 20);
            s.health = y.getDouble("health", 20);
            List<?> eff = y.getList("effects");
            s.effects = new ArrayList<PotionEffect>();
            if (eff != null) for (Object o : eff) if (o instanceof PotionEffect) s.effects.add((PotionEffect) o);
            return s;
        } catch (RuntimeException e) {
            plugin.getLog().error("Reading the staff-mode inventory backup " + f.getName() + " (kept on disk)", e);
            return null;
        }
    }

    private void delete(UUID id) {
        File f = file(id);
        if (f.exists() && !f.delete()) plugin.getLog().warn("Could not delete " + f);
    }

    private static ItemStack[] clone(ItemStack[] items) {
        ItemStack[] out = Arrays.copyOf(items, items.length);
        for (int i = 0; i < out.length; i++) if (out[i] != null) out[i] = out[i].clone();
        return out;
    }
}
