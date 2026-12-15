package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.api.events.WasabiFreezeEvent;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.player.PlayerData;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Storage;
import dev.wasabi.storage.StorageManager;
import dev.wasabi.util.Text;
import org.bukkit.Effect;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Freeze / thaw, staff spectating and warnings. Freeze state is persisted, so a frozen player who reconnects is
 * still frozen. Main thread only.
 */
public final class ModerationManager implements Listener {

    private final Wasabi plugin;
    private final Set<UUID> frozen = Collections.newSetFromMap(new ConcurrentHashMap<UUID, Boolean>());
    private final Map<UUID, SpecState> spectating = new HashMap<UUID, SpecState>();
    private int tick;

    private static final class SpecState {
        final Location location;
        final GameMode mode;
        final boolean allowFlight;
        final boolean flying;
        /** Vanished by the spectate / replay tool (undone on return). */
        boolean vanishedByUs;

        SpecState(Location location, GameMode mode, boolean allowFlight, boolean flying) {
            this.location = location;
            this.mode = mode;
            this.allowFlight = allowFlight;
            this.flying = flying;
        }
    }

    public ModerationManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public void load(Set<UUID> persisted) {
        frozen.clear();
        frozen.addAll(persisted);
    }

    public boolean isFrozen(UUID uuid) {
        return frozen.contains(uuid);
    }

    /** @return false if already frozen or the freeze was cancelled by the API. */
    public boolean freeze(Player target, CommandSender staff) {
        if (frozen.contains(target.getUniqueId())) return false;
        WasabiFreezeEvent ev = new WasabiFreezeEvent(target, staff.getName(), true);
        plugin.getServer().getPluginManager().callEvent(ev);
        if (ev.isCancelled()) return false;
        frozen.add(target.getUniqueId());
        PlayerData d = plugin.getPlayers().get(target);
        if (d != null) d.frozen = true;
        persist(target.getUniqueId(), target.getName(), true, staff.getName());
        applyEffects(target);
        WasabiConfig c = plugin.getConfiguration();
        for (String line : c.list("freeze.frozen-message")) target.sendMessage(Text.color(line));
        staffNotice(c.str("freeze.staff-freeze-message", "%prefix%&f%staff% &ffroze &f%player%"), staff.getName(), target.getName());
        return true;
    }

    public boolean thaw(UUID uuid, String name, CommandSender staff) {
        if (!frozen.remove(uuid)) return false;
        Player target = plugin.getServer().getPlayer(uuid);
        if (target != null) {
            plugin.getServer().getPluginManager().callEvent(new WasabiFreezeEvent(target, staff.getName(), false));
            PlayerData d = plugin.getPlayers().get(target);
            if (d != null) d.frozen = false;
            target.removePotionEffect(PotionEffectType.SLOW);
            target.removePotionEffect(PotionEffectType.JUMP);
            target.sendMessage(Text.color(plugin.getConfiguration().str("freeze.thaw-message", "&aYou have been unfrozen.")));
        }
        persist(uuid, name, false, staff.getName());
        staffNotice(plugin.getConfiguration().str("freeze.staff-thaw-message", "%prefix%&f%staff% &fthawed &f%player%"), staff.getName(), name);
        return true;
    }

    private void persist(final UUID uuid, String name, final boolean value, String staff) {
        plugin.getStorage().write("freeze state " + name, new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.setFrozen(uuid, value);
            }
        }, true);
        final PunishmentRecord pr = new PunishmentRecord(uuid, name, value ? "FREEZE" : "THAW", "", staff, false, System.currentTimeMillis());
        plugin.getStorage().write("record freeze", new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertPunishment(pr);
            }
        }, false);
        plugin.getLog().punishment((value ? "FREEZE " : "THAW ") + name + " by " + staff);
    }

    private void staffNotice(String template, String staff, String player) {
        plugin.getAlerts().staffMessage(Text.color(template.replace("%prefix%", plugin.getConfiguration().str("general.prefix", dev.wasabi.config.WasabiConfig.DEFAULT_PREFIX))
                .replace("%staff%", staff).replace("%player%", player)), true);
    }

    private void applyEffects(Player p) {
        WasabiConfig c = plugin.getConfiguration();
        if (c.bool("freeze.slowness", true)) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW, 200, 6, false, false), true);
            p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP, 200, 128, false, false), true); // amplifier 128 = no jumping
        }
    }

    /** Re-applies effects, particles and reminder messages. Runs every tick. */
    public void tick() {
        tick++;
        if (frozen.isEmpty()) return;
        WasabiConfig c = plugin.getConfiguration();
        int reminder = Math.max(20, c.integer("freeze.reminder-interval-ticks", 100));
        for (UUID id : frozen) {
            Player p = plugin.getServer().getPlayer(id);
            if (p == null) continue;
            if (tick % 100 == 0) applyEffects(p);
            if (c.bool("freeze.particles", true) && tick % 5 == 0) {
                // Ice block-break particles (block id 79) in a ring around the player, plus a few snow flakes.
                Location base = p.getLocation();
                double angle = (tick / 5 % 8) * Math.PI / 4;
                for (int i = 0; i < 4; i++) {
                    double a = angle + i * Math.PI / 2;
                    Location l = base.clone().add(Math.cos(a) * 0.7, 0.2 + (i % 2) * 0.9, Math.sin(a) * 0.7);
                    p.getWorld().spigot().playEffect(l, Effect.TILE_BREAK, 79, 0, 0.1f, 0.2f, 0.1f, 0.05f, 4, 32);
                }
                p.getWorld().spigot().playEffect(base.clone().add(0, 2.1, 0), Effect.SNOWBALL_BREAK, 0, 0, 0.3f, 0.1f, 0.3f, 0.02f, 3, 32);
            }
            if (tick % reminder == 0) for (String line : c.list("freeze.frozen-message")) p.sendMessage(Text.color(line));
        }
    }

    public void onQuit(Player p, PlayerData d) {
        if (frozen.contains(p.getUniqueId())) {
            WasabiConfig c = plugin.getConfiguration();
            staffNotice(c.str("freeze.quit-message", "%prefix%&2%player% &flogged out while frozen!"), "", p.getName());
            String cmd = c.str("freeze.quit-command", "");
            if (cmd != null && !cmd.isEmpty()) {
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), cmd.replace("%player%", p.getName()));
            }
        }
        SpecState s = spectating.remove(p.getUniqueId());
        if (s != null) {
            quitting.add(p.getUniqueId());
            try {
                restore(p, s);
            } finally {
                quitting.remove(p.getUniqueId());
            }
        }
    }

    public void onJoinFrozen(Player p) {
        if (!frozen.contains(p.getUniqueId())) return;
        PlayerData d = plugin.getPlayers().get(p);
        if (d != null) d.frozen = true;
        applyEffects(p);
        for (String line : plugin.getConfiguration().list("freeze.frozen-message")) p.sendMessage(Text.color(line));
        staffNotice(plugin.getConfiguration().str("freeze.rejoin-message", "%prefix%&f%player% &frejoined and is still frozen"), "", p.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        onJoinFrozen(e.getPlayer());
    }

    private boolean isFrozen(Entity e) {
        return e instanceof Player && frozen.contains(e.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        boolean animating = plugin.getKicks().isAnimating(e.getPlayer().getUniqueId())
                && plugin.getConfiguration().bool("kick-animation.lock-movement", true);
        if (!frozen.contains(e.getPlayer().getUniqueId()) && !animating) return;
        Location from = e.getFrom(), to = e.getTo();
        if (from.getX() != to.getX() || from.getZ() != to.getZ() || to.getY() > from.getY()) {
            Location back = from.clone();
            back.setYaw(to.getYaw());
            back.setPitch(to.getPitch());
            e.setTo(back);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (isFrozen(e.getPlayer()) && e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(PlayerPickupItemEvent e) {
        if (isFrozen(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventory(InventoryClickEvent e) {
        if (isFrozen(e.getWhoClicked())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageDealt(EntityDamageByEntityEvent e) {
        if (isFrozen(e.getDamager())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageTaken(EntityDamageEvent e) {
        if (isFrozen(e.getEntity()) && plugin.getConfiguration().bool("freeze.invulnerable", true)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!isFrozen(e.getPlayer())) return;
        String label = e.getMessage().split(" ")[0].substring(1).toLowerCase(Locale.ROOT);
        List<String> allowed = plugin.getConfiguration().list("freeze.allowed-commands");
        for (String a : allowed) if (a.equalsIgnoreCase(label)) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(Text.color(plugin.getConfiguration().str("freeze.command-blocked", "&2You cannot use commands while frozen.")));
    }

    /** Records a staff action in storage, the staff log and (if enabled) the webhook. Main thread. */
    public void recordStaffAction(String staff, String action, String target, String details) {
        final dev.wasabi.storage.Records.StaffActionRecord r = new dev.wasabi.storage.Records.StaffActionRecord(staff, action,
                target == null ? "" : target, details == null ? "" : details, System.currentTimeMillis());
        plugin.getStorage().write("staff action " + action, new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertStaffAction(r);
            }
        }, false);
        plugin.getLog().staff(staff + " " + action + (target == null ? "" : " " + target) + (details == null || details.isEmpty() ? "" : " (" + details + ")"));
        plugin.getWebhooks().onStaffAction(staff, action, target, details);
    }

    public boolean isSpectating(Player staff) {
        return spectating.containsKey(staff.getUniqueId());
    }

    public void spectate(Player staff, Player target) {
        if (!spectating.containsKey(staff.getUniqueId())) {
            spectating.put(staff.getUniqueId(), new SpecState(staff.getLocation(), staff.getGameMode(), staff.getAllowFlight(), staff.isFlying()));
        }
        if (vanishMode()) {
            enterVanish(staff);
            staff.teleport(target.getLocation());
            return;
        }
        staff.setGameMode(GameMode.SPECTATOR);
        staff.teleport(target.getLocation());
        staff.setSpectatorTarget(target);
    }

    /** staff.spectate-mode: VANISH (default: vanished and flying, "offline" to players) or SPECTATOR (game mode 3). */
    public boolean vanishMode() {
        return !"SPECTATOR".equalsIgnoreCase(plugin.getConfiguration().str("staff.spectate-mode", "VANISH"));
    }

    private void enterVanish(Player staff) {
        SpecState s = spectating.get(staff.getUniqueId());
        if (s != null && s.mode == GameMode.SPECTATOR) staff.setGameMode(GameMode.SURVIVAL);
        if (!plugin.getVanish().isVanished(staff)) {
            plugin.getVanish().vanish(staff, plugin.getConfiguration().bool("vanish.fake-messages-for-staff-tools", true), true);
            if (s != null) s.vanishedByUs = true;
        }
        staff.setAllowFlight(true);
        staff.setFlying(true);
    }

    /** Puts staff into spectator mode (saving their state for {@link #stopSpectating}) without a target. */
    public void enterSpectator(Player staff) {
        if (!spectating.containsKey(staff.getUniqueId())) {
            spectating.put(staff.getUniqueId(), new SpecState(staff.getLocation(), staff.getGameMode(), staff.getAllowFlight(), staff.isFlying()));
        }
        if (vanishMode()) {
            enterVanish(staff);
            return;
        }
        // Bukkit rejects setSpectatorTarget unless the player is already in spectator mode
        staff.setGameMode(GameMode.SPECTATOR);
        staff.setSpectatorTarget(null);
    }

    public boolean stopSpectating(Player staff) {
        SpecState s = spectating.remove(staff.getUniqueId());
        if (s == null) return false;
        restore(staff, s);
        return true;
    }

    private void restore(Player staff, SpecState s) {
        if (staff.getGameMode() == GameMode.SPECTATOR) staff.setSpectatorTarget(null);
        staff.setGameMode(s.mode);
        staff.teleport(s.location);
        staff.setAllowFlight(s.allowFlight);
        staff.setFlying(s.allowFlight && s.flying);
        if (s.vanishedByUs) {
            if (staff.isOnline() && !quitting.contains(staff.getUniqueId())) {
                plugin.getVanish().unvanish(staff, plugin.getConfiguration().bool("vanish.fake-messages-for-staff-tools", true));
            }
        }
    }

    /** Players whose quit is being handled (no fake join message for them). */
    private final java.util.Set<java.util.UUID> quitting = new java.util.HashSet<java.util.UUID>();

    public void restoreAll() {
        for (Map.Entry<UUID, SpecState> e : spectating.entrySet()) {
            Player p = plugin.getServer().getPlayer(e.getKey());
            if (p != null) restore(p, e.getValue());
        }
        spectating.clear();
    }

    public void warn(Player target, CommandSender staff, String message) {
        WasabiConfig c = plugin.getConfiguration();
        String clean = Text.sanitize(message);
        for (String line : c.list("warn.lines")) {
            target.sendMessage(Text.color(line.replace("%staff%", plugin.getBans().issuer())).replace("%message%", clean));
        }
        if (c.bool("warn.title", true)) {
            target.sendTitle(Text.color(c.str("warn.title-text", "&2&lWARNING")), Text.color("&f") + clean);
        }
        final PunishmentRecord pr = new PunishmentRecord(target.getUniqueId(), target.getName(), "WARN", clean, staff.getName(), false, System.currentTimeMillis());
        plugin.getStorage().write("record warn", new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertPunishment(pr);
            }
        }, false);
        plugin.getLog().punishment("WARN " + target.getName() + " by " + staff.getName() + ": " + clean);
    }
}
