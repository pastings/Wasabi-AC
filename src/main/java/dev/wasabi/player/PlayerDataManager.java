package dev.wasabi.player;

import dev.wasabi.Wasabi;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.DetectionManager;
import dev.wasabi.packet.NMS;
import dev.wasabi.storage.Records.PlayerProfile;
import dev.wasabi.storage.Storage;
import dev.wasabi.storage.StorageManager;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Creates / destroys {@link PlayerData}, injects the packet handler, loads and saves player profiles and keeps the
 * main-thread "sync" fields (game mode, potions, inventory snapshot, permissions) up to date.
 */
public final class PlayerDataManager implements Listener {

    private final Wasabi plugin;
    private final Map<UUID, PlayerData> players = new ConcurrentHashMap<UUID, PlayerData>();
    private int tick;

    public PlayerDataManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public PlayerData get(Player p) {
        return p == null ? null : players.get(p.getUniqueId());
    }

    public PlayerData get(UUID uuid) {
        return players.get(uuid);
    }

    public Collection<PlayerData> all() {
        return players.values();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        create(e.getPlayer());
    }

    /** Creates data for an online player (join or plugin enable). Main thread. */
    public PlayerData create(Player p) {
        PlayerData old = players.remove(p.getUniqueId());
        if (old != null) {
            old.quit = true;
            if (plugin.getInjector() != null) plugin.getInjector().uninject(old.getChannel());
        }
        final PlayerData d = new PlayerData(p);
        players.put(p.getUniqueId(), d);
        if (plugin.getReplays() != null) plugin.getReplays().onJoin(p);
        sync(d, p, true);
        refreshPermissions(d, p);
        d.protocol = dev.wasabi.util.ClientVersion.protocol(plugin, p);
        d.alertsEnabled = p.hasPermission("wasabi.alerts") && plugin.getConfiguration().bool("alerts.enabled-by-default", true);
        if (plugin.getInjector() != null) plugin.getInjector().inject(p, d);
        final UUID uuid = p.getUniqueId();
        final String name = p.getName();
        StorageManager sm = plugin.getStorage();
        sm.query("load profile " + name, new Callable<PlayerProfile>() {
            @Override
            public PlayerProfile call() throws Exception {
                PlayerProfile prof = sm.getStorage().loadProfile(uuid);
                if (prof == null) prof = new PlayerProfile(uuid, name);
                prof.name = name;
                prof.lastSeen = System.currentTimeMillis();
                prof.sessions++;
                return prof;
            }
        }, new Consumer<PlayerProfile>() {
            @Override
            public void accept(PlayerProfile prof) {
                d.profile = prof;
                Player online = d.getPlayer();
                if (online != null && online.hasPermission("wasabi.alerts")) d.alertsEnabled = prof.alerts;
                if (online != null && online.hasPermission("wasabi.verbose")) d.verboseEnabled = prof.verbose;
            }
        });
        if (plugin.getConfiguration().bool("storage.persist-violations", true)) {
            sm.query("load violations " + name, new Callable<Map<String, Double>>() {
                @Override
                public Map<String, Double> call() throws Exception {
                    return sm.getStorage().loadViolations(uuid);
                }
            }, new Consumer<Map<String, Double>>() {
                @Override
                public void accept(Map<String, Double> vls) {
                    plugin.getViolations().restore(d, vls);
                }
            });
        }
        return d;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        remove(e.getPlayer());
    }

    public void remove(Player p) {
        final PlayerData d = players.remove(p.getUniqueId());
        if (d == null) return;
        if (plugin.getFingerprints() != null && d.sessionFlags >= plugin.getConfiguration().integer("fingerprint.record-on-quit-flags", 15)) {
            plugin.getFingerprints().record(d, false);
        }
        d.quit = true;
        if (plugin.getInjector() != null) plugin.getInjector().uninject(d.getChannel());
        plugin.getEntityTracker().remove(p.getEntityId());
        plugin.getKicks().onQuit(p.getUniqueId());
        if (plugin.getReplays().isPlaying(p)) plugin.getReplays().stop(p, false);
        plugin.getReplays().onQuit(d);
        plugin.getHud().clear(p.getUniqueId());
        plugin.getBots().onQuit(p.getUniqueId());
        plugin.getAutoMod().forget(p.getUniqueId());
        plugin.getModeration().onQuit(p, d);
        save(d, true);
    }

    /** Persists profile and violations asynchronously. */
    public void save(final PlayerData d, boolean endSession) {
        final PlayerProfile prof = d.profile;
        long now = System.currentTimeMillis();
        if (prof != null) {
            if (endSession) {
                prof.playtimeMs += now - d.joinTime;
                if (d.sessionFlags == 0 && now - d.joinTime > 5 * 60_000L) prof.cleanSessions++;
            }
            prof.totalFlags += d.sessionFlags;
            d.sessionFlags = 0;
            prof.lastSeen = now;
            prof.alerts = d.alertsEnabled;
            prof.verbose = d.verboseEnabled;
            plugin.getStorage().write("save profile " + d.getName(), new StorageManager.Task() {
                @Override
                public void run(Storage s) throws Exception {
                    s.saveProfile(prof);
                }
            }, false);
        }
        if (plugin.getConfiguration().bool("storage.persist-violations", true)) {
            final Map<String, Double> vls = plugin.getDetection().violationsOf(d);
            final UUID uuid = d.getUuid();
            plugin.getStorage().write("save violations " + d.getName(), new StorageManager.Task() {
                @Override
                public void run(Storage s) throws Exception {
                    s.saveViolations(uuid, vls, System.currentTimeMillis());
                }
            }, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        PlayerData d = get(e.getPlayer());
        if (d != null) d.lastRespawn = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        PlayerData d = get(e.getPlayer());
        if (d != null) {
            d.lastWorldChange = System.currentTimeMillis();
            d.worldName = e.getPlayer().getWorld().getName();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent e) {
        if (e.getEntered() instanceof Player) {
            PlayerData d = get((Player) e.getEntered());
            if (d != null) {
                d.vehicleChange = System.currentTimeMillis();
                d.insideVehicle = true;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent e) {
        if (e.getExited() instanceof Player) {
            PlayerData d = get((Player) e.getExited());
            if (d != null) d.vehicleChange = System.currentTimeMillis();
        }
    }

    public void tick() {
        tick++;
        int interval = Math.max(1, plugin.getConfiguration().integer("performance.sync-interval-ticks", 1));
        if (tick % interval != 0) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            PlayerData d = players.get(p.getUniqueId());
            if (d == null) continue;
            sync(d, p, false);
            if (tick % 100 == 0) refreshPermissions(d, p);
        }
        if (tick % 1200 == 0) {
            // safety net: drop data of players that are no longer online
            for (PlayerData d : players.values()) {
                Player p = d.getPlayer();
                if (p == null || !p.isOnline()) {
                    players.remove(d.getUuid());
                    d.quit = true;
                    if (plugin.getInjector() != null) plugin.getInjector().uninject(d.getChannel());
                }
            }
        }
    }

    private void sync(PlayerData d, Player p, boolean initial) {
        long now = System.currentTimeMillis();
        int mode = DetectionManager.modeId(p.getGameMode());
        if (mode != d.gameMode && !initial) d.gameModeChange = now;
        d.gameMode = mode;
        boolean allow = p.getAllowFlight(), flying = p.isFlying();
        if ((allow != d.allowFlight || flying != d.serverFlying) && !initial) d.abilitiesChange = now;
        d.allowFlight = allow;
        d.serverFlying = flying;
        boolean vehicle = p.isInsideVehicle();
        if (vehicle != d.insideVehicle && !initial) d.vehicleChange = now;
        d.insideVehicle = vehicle;
        d.dead = p.isDead();
        d.health = p.getHealth();
        d.sleeping = p.isSleeping();
        float ws = p.getWalkSpeed();
        if (ws != d.walkSpeed && !initial) d.walkSpeedChange = now;
        d.walkSpeed = ws;
        int speed = -1, slow = -1, jump = -1, haste = -1, fatigue = -1;
        boolean blind = false;
        for (PotionEffect pe : p.getActivePotionEffects()) {
            PotionEffectType t = pe.getType();
            if (t.equals(PotionEffectType.SPEED)) speed = pe.getAmplifier();
            else if (t.equals(PotionEffectType.SLOW)) slow = pe.getAmplifier();
            else if (t.equals(PotionEffectType.JUMP)) jump = pe.getAmplifier();
            else if (t.equals(PotionEffectType.FAST_DIGGING)) haste = pe.getAmplifier();
            else if (t.equals(PotionEffectType.SLOW_DIGGING)) fatigue = pe.getAmplifier();
            else if (t.equals(PotionEffectType.BLINDNESS)) blind = true;
        }
        if (speed != d.speedAmp || slow != d.slowAmp || jump != d.jumpAmp) {
            d.prevSpeedAmp = d.speedAmp;
            d.prevSlowAmp = d.slowAmp;
            d.prevJumpAmp = d.jumpAmp;
            if (!initial) d.potionChange = now;
        }
        if (blind != d.blind && !initial) d.potionChange = now;
        d.blind = blind;
        d.speedAmp = speed;
        d.slowAmp = slow;
        d.jumpAmp = jump;
        d.hasteAmp = haste;
        d.fatigueAmp = fatigue;
        PlayerInventory inv = p.getInventory();
        ItemStack boots = inv.getBoots();
        d.depthStrider = boots == null ? 0 : boots.getEnchantmentLevel(Enchantment.DEPTH_STRIDER);
        ItemStack helmet = inv.getHelmet();
        d.aquaAffinity = helmet != null && helmet.getEnchantmentLevel(Enchantment.WATER_WORKER) > 0;
        int food = p.getFoodLevel();
        if (food != d.foodLevel && !initial) d.foodChange = now;
        d.foodLevel = food;
        ItemStack hand = p.getItemInHand();
        d.knockbackLevel = hand == null ? 0 : hand.getEnchantmentLevel(Enchantment.KNOCKBACK);
        boolean blocking = p.isBlocking();
        if (blocking != d.serverBlocking && !initial) d.serverBlockingChange = now;
        d.serverBlocking = blocking;
        if (initial || tick % 5 == 0) {
            int[] ids = new int[9], eff = new int[9];
            for (int i = 0; i < 9; i++) {
                ItemStack it = inv.getItem(i);
                if (it != null && it.getType() != Material.AIR) {
                    ids[i] = it.getTypeId();
                    eff[i] = it.getEnchantmentLevel(Enchantment.DIG_SPEED);
                }
            }
            d.hotbarIds = ids;
            d.hotbarEfficiency = eff;
        }
        if (initial || tick % 20 == 0) d.hasArrows = inv.contains(Material.ARROW);
        String world = p.getWorld().getName();
        if (!world.equals(d.worldName)) {
            d.lastWorldChange = now;
            d.worldName = world;
        }
        d.serverPing = NMS.getPing(p);
        d.openContainerSize = p.getOpenInventory() == null ? -1 : p.getOpenInventory().getTopInventory().getSize();
        d.refreshEntityId();
    }

    /** Resolves bypass permissions once on the main thread so packet threads never call hasPermission. */
    public void refreshPermissions(PlayerData d, Player p) {
        List<Check> checks = plugin.getDetection().getChecks();
        int max = 0;
        for (Check c : checks) max = Math.max(max, c.getId() + 1);
        boolean[] bypass = new boolean[max];
        boolean global = p.hasPermission("wasabi.bypass");
        boolean op = operatorBypass(p);
        java.util.Set<String> except = new java.util.HashSet<String>();
        if (op) for (String n : plugin.getConfiguration().list("bypass.operators.except")) except.add(n.toLowerCase(java.util.Locale.ROOT));
        for (Check c : checks) {
            if (c.getId() < 0) continue;
            bypass[c.getId()] = global || p.hasPermission(c.getBypassPermission())
                    || (op && !except.contains(c.getName().toLowerCase(java.util.Locale.ROOT)));
        }
        d.setBypass(bypass, global);
        d.mlTrusted = p.hasPermission("wasabi.ml.legit");
        d.mlNoShare = p.hasPermission("wasabi.ml.noshare");
        d.operatorBypass = op;
    }

    /** Operators who turned their own automatic bypass off with /wasabi bypass (until restart). */
    private final java.util.Set<UUID> opBypassOff = new java.util.HashSet<UUID>();

    /** Whether operator auto-bypass applies to this player right now. */
    public boolean operatorBypass(Player p) {
        return p.isOp() && plugin.getConfiguration().bool("bypass.operators.enabled", true) && !opBypassOff.contains(p.getUniqueId());
    }

    /** Toggles an operator's own automatic bypass; returns the new state (true = bypassing). */
    public boolean toggleOperatorBypass(Player p) {
        if (!opBypassOff.remove(p.getUniqueId())) opBypassOff.add(p.getUniqueId());
        PlayerData d = get(p);
        if (d != null) refreshPermissions(d, p);
        return operatorBypass(p);
    }

    public void saveAll() {
        for (PlayerData d : players.values()) save(d, false);
    }
}
