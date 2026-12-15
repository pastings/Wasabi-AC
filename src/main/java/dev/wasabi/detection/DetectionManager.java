package dev.wasabi.detection;

import dev.wasabi.Wasabi;
import dev.wasabi.api.events.WasabiFlagEvent;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.player.PlayerData.PendingAttack;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.storage.Records.FlagRecord;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;
import dev.wasabi.violation.FlagEntry;
import dev.wasabi.violation.ViolationRecord;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Central detection engine: owns the check registry, dispatches packets / movements / attacks / Bukkit events to
 * checks, and turns check flags into violations, alerts, logs and punishments on the main thread.
 */
public final class DetectionManager implements Listener {

    private final Wasabi plugin;
    private final List<Check> checks = new CopyOnWriteArrayList<Check>();
    private final Map<String, Check> byName = new ConcurrentHashMap<String, Check>();
    private final List<PacketCheck> packetChecks = new CopyOnWriteArrayList<PacketCheck>();
    private final List<MoveCheck> moveChecks = new CopyOnWriteArrayList<MoveCheck>();
    private final List<AttackCheck> attackChecks = new CopyOnWriteArrayList<AttackCheck>();
    private final List<EventCheck> eventChecks = new CopyOnWriteArrayList<EventCheck>();
    private final ConcurrentLinkedQueue<Flag> flagQueue = new ConcurrentLinkedQueue<Flag>();
    private final ConcurrentLinkedQueue<PlayerData> setbackQueue = new ConcurrentLinkedQueue<PlayerData>();
    private final ConcurrentLinkedQueue<String[]> debugQueue = new ConcurrentLinkedQueue<String[]>();
    private final Map<String, Long> debugLimiter = new ConcurrentHashMap<String, Long>();
    private int nextId;

    public DetectionManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    /** Registers a check (built-in or from the API). Settings are loaded from config if a section exists. */
    public synchronized void register(Check check) {
        if (byName.containsKey(check.getName().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("A check named " + check.getName() + " is already registered");
        }
        check.bind(plugin, nextId++);
        List<String> problems = new ArrayList<String>();
        check.setSettings(plugin.getConfiguration().checkSettings(check.getCategory().configKey(), check.getName(), problems));
        for (String p : problems) plugin.getLog().config(p);
        registerPermissions(check);
        checks.add(check);
        byName.put(check.getName().toLowerCase(Locale.ROOT), check);
        if (check instanceof PacketCheck) packetChecks.add((PacketCheck) check);
        if (check instanceof MoveCheck) moveChecks.add((MoveCheck) check);
        if (check instanceof AttackCheck) attackChecks.add((AttackCheck) check);
        if (check instanceof EventCheck) eventChecks.add((EventCheck) check);
    }

    /**
     * Declares wasabi.bypass.&lt;check&gt; (default: nobody, not even operators) as a child of wasabi.bypass, and
     * wasabi.silent.&lt;check&gt; (default: operators). Declaring them prevents Bukkit's "undeclared permission
     * defaults to op" rule from silently exempting operators from detection.
     */
    private void registerPermissions(Check check) {
        org.bukkit.plugin.PluginManager pm = plugin.getServer().getPluginManager();
        String bypass = check.getBypassPermission();
        if (pm.getPermission(bypass) == null) {
            org.bukkit.permissions.Permission perm = new org.bukkit.permissions.Permission(bypass,
                    "Bypass the " + check.getName() + " check", org.bukkit.permissions.PermissionDefault.FALSE);
            org.bukkit.permissions.Permission parent = pm.getPermission("wasabi.bypass");
            if (parent != null) perm.addParent(parent, true);
            pm.addPermission(perm);
        }
        String silent = check.getSilentPermission();
        if (pm.getPermission(silent) == null) {
            org.bukkit.permissions.Permission perm = new org.bukkit.permissions.Permission(silent,
                    "Toggle silent mode of the " + check.getName() + " check", org.bukkit.permissions.PermissionDefault.OP);
            org.bukkit.permissions.Permission parent = pm.getPermission("wasabi.silent");
            if (parent != null) perm.addParent(parent, true);
            pm.addPermission(perm);
        }
    }

    public synchronized void unregister(Check check) {
        checks.remove(check);
        byName.remove(check.getName().toLowerCase(Locale.ROOT));
        packetChecks.remove(check);
        moveChecks.remove(check);
        attackChecks.remove(check);
        eventChecks.remove(check);
    }

    public List<Check> getChecks() {
        return Collections.unmodifiableList(checks);
    }

    public Check getCheck(String name) {
        return name == null ? null : byName.get(name.toLowerCase(Locale.ROOT));
    }

    /** Re-reads every check's settings from the (already reloaded) configuration. */
    public void reloadSettings() {
        WasabiConfig cfg = plugin.getConfiguration();
        List<String> problems = new ArrayList<String>();
        for (Check c : checks) {
            c.setSettings(cfg.checkSettings(c.getCategory().configKey(), c.getName(), problems));
        }
        for (String p : problems) plugin.getLog().config(p);
    }

    public void dispatchPacket(PlayerData d, WrappedPacket p) {
        for (PacketCheck c : packetChecks) {
            Check check = (Check) c;
            if (!check.isEnabled() || d.isBypassing(check.getId())) continue;
            try {
                c.onPacket(d, p);
            } catch (RuntimeException e) {
                plugin.getLog().error("Check " + check.getName() + " failed on packet " + p.type, e);
            }
        }
    }

    public void dispatchMove(PlayerData d, MoveResult r) {
        for (MoveCheck c : moveChecks) {
            Check check = (Check) c;
            if (!check.isEnabled() || d.isBypassing(check.getId())) continue;
            try {
                c.onMove(d, r);
            } catch (RuntimeException e) {
                plugin.getLog().error("Check " + check.getName() + " failed on movement", e);
            }
        }
    }

    /**
     * Evaluates attacks received since the previous movement packet, now that the rotation following the click
     * is known. Builds a lag-compensated {@link AttackContext} per attack.
     */
    public void evaluateAttacks(PlayerData d) {
        if (d.pendingAttacks.isEmpty()) return;
        Set<Integer> distinct = new HashSet<Integer>();
        for (PendingAttack a : d.pendingAttacks) distinct.add(a.target);
        int n = d.pendingAttacks.size();
        int ping = d.ping();
        long compensation = ping + plugin.getConfiguration().lng("detection.attack-compensation-ms", 200);
        EntityTracker et = plugin.getEntityTracker();
        boolean creative = d.gameMode == 1;
        for (PendingAttack a : d.pendingAttacks) {
            EntityTracker.Tracked t = et.get(a.target);
            double eyeX = a.x, eyeY = a.y + (a.sneaking ? 1.54 : 1.62), eyeZ = a.z;
            List<double[]> positions = Collections.emptyList();
            double reach = -1, minAngle = 180;
            boolean hit = false;
            if (t != null && d.worldName != null && d.worldName.equals(t.world)) {
                positions = compensated(d, a, t, compensation);
                float midYaw = a.yaw + MathUtil.wrapDegrees(d.yaw - a.yaw) / 2.0F;
                float midPitch = (a.pitch + d.pitch) / 2.0F;
                double[][] looks = {AttackContext.look(a.yaw, a.pitch), AttackContext.look(d.yaw, d.pitch), AttackContext.look(midYaw, midPitch)};
                reach = Double.MAX_VALUE;
                for (double[] pos : positions) {
                    AABB box = t.box(pos).expand(0.1, 0.1, 0.1);
                    reach = Math.min(reach, box.distance(eyeX, eyeY, eyeZ));
                    for (double[] look : looks) {
                        if (box.rayTrace(eyeX, eyeY, eyeZ, look[0], look[1], look[2], 7.0) >= 0) hit = true;
                    }
                    double cx = box.centerX() - eyeX, cy = box.centerY() - eyeY, cz = box.centerZ() - eyeZ;
                    double len = Math.sqrt(cx * cx + cy * cy + cz * cz);
                    if (len > 1e-6) {
                        for (double[] look : looks) {
                            double dot = (look[0] * cx + look[1] * cy + look[2] * cz) / len;
                            minAngle = Math.min(minAngle, Math.toDegrees(Math.acos(MathUtil.clamp(dot, -1, 1))));
                        }
                    }
                }
                if (positions.isEmpty()) reach = -1;
            }
            AttackContext ctx = new AttackContext(a, t, positions, eyeX, eyeY, eyeZ, a.yaw, a.pitch, d.yaw, d.pitch,
                    reach, hit, minAngle, n, distinct.size(), creative);
            d.lastHitReach = reach;
            d.lastHitAngle = minAngle;
            d.lastHitRay = hit;
            d.lastHitTime = a.time;
            if (!creative && reach >= 0 && plugin.getCalibration() != null) {
                plugin.getCalibration().record("reach", reach, d);
                plugin.getCalibration().record("hit-angle", minAngle, d);
            }
            for (AttackCheck c : attackChecks) {
                Check check = (Check) c;
                if (!check.isEnabled() || d.isBypassing(check.getId())) continue;
                try {
                    c.onAttack(d, ctx);
                } catch (RuntimeException e) {
                    plugin.getLog().error("Check " + check.getName() + " failed on attack", e);
                }
            }
        }
        d.pendingAttacks.clear();
    }

    /**
     * Where the target could have been on the attacker's screen.
     * <p>
     * Transaction-confirmed (default): the client had answered the transaction sent after the entity snapshot
     * {@code confirmedSnapshot}, so it had those positions; it may also already have the ones up to the first
     * unanswered transaction. The 1.8 client interpolates other entities over 3 ticks and the server sends player
     * movement every 2 ticks, so positions up to {@code detection.interpolation-ms} older are possible too. This
     * window does not depend on ping at all: faking latency or lag-switching cannot widen it.
     * <p>
     * Fallback (no confirmed transaction yet, or too old): every position within ping + attack-compensation-ms.
     */
    private List<double[]> compensated(PlayerData d, PlayerData.PendingAttack a, EntityTracker.Tracked t, long compensation) {
        WasabiConfig cfg = plugin.getConfiguration();
        if (cfg.bool("detection.transaction-compensation", true) && a.confirmedSnapshot > 0 && a.time - a.confirmedSnapshot < 5000) {
            long from = a.confirmedSnapshot - cfg.lng("detection.interpolation-ms", 200);
            long to = a.nextSnapshot > a.confirmedSnapshot ? a.nextSnapshot : a.confirmedSnapshot + 50;
            List<double[]> w = t.window(from, to);
            if (!w.isEmpty()) return w;
        }
        return t.between(a.time - compensation, a.time + 50);
    }

    /** Called by checks. Thread-safe; the flag is processed on the next server tick. */
    public void flag(Check check, PlayerData d, double vl, String info) {
        long now = System.currentTimeMillis();
        WasabiConfig cfg = plugin.getConfiguration();
        double tps = plugin.getTps().getTps();
        int ping = d.ping();
        String unreliable = null;
        if (tps < cfg.num("detection.min-tps-for-punishment", 18.0)) unreliable = "low TPS (" + Text.fmt(tps) + ")";
        else if (plugin.getTps().recentlyLagged(cfg.lng("detection.lag-spike-grace-ms", 3000))) unreliable = "recent server lag spike";
        else if (ping > cfg.integer("detection.max-ping-for-punishment", 400)) unreliable = "high ping (" + ping + "ms)";
        else if (d.transactionJitter > cfg.integer("detection.max-jitter-for-punishment", 150)) unreliable = "unstable connection";
        flagQueue.add(new Flag(check, d, vl, info, now, ping, tps, d.x, d.y, d.z, d.worldName, unreliable == null, unreliable));
    }

    public void requestSetback(PlayerData d, String reason) {
        if (!plugin.getConfiguration().bool("movement.setbacks", true)) return;
        if (!d.setbackPending) {
            d.setbackPending = true;
            setbackQueue.add(d);
        }
    }

    public void debug(Check check, PlayerData d, String message) {
        boolean console = plugin.getConfiguration().debug();
        boolean staff = plugin.getConfiguration().bool("verbose.include-debug", false);
        if (!console && !staff) return;
        String key = d.getName() + ':' + check.getName();
        long now = System.currentTimeMillis();
        Long last = debugLimiter.get(key);
        if (last != null && now - last < 250) return;
        debugLimiter.put(key, now);
        debugQueue.add(new String[]{d.getName(), check.getName(), message});
    }

    /** Main thread, every tick. */
    public void tick() {
        Flag f;
        int processed = 0;
        while (processed++ < 2000 && (f = flagQueue.poll()) != null) {
            try {
                process(f);
            } catch (RuntimeException e) {
                plugin.getLog().error("Failed to process flag " + f.check.getName() + " for " + f.data.getName(), e);
            }
        }
        PlayerData d;
        while ((d = setbackQueue.poll()) != null) doSetback(d);
        String[] dbg;
        int n = 0;
        while (n++ < 200 && (dbg = debugQueue.poll()) != null) {
            if (plugin.getConfiguration().debug()) plugin.getLogger().info("[debug] " + dbg[0] + " " + dbg[1] + ": " + dbg[2]);
            plugin.getAlerts().debug(dbg[0], dbg[1], dbg[2]);
        }
        if (debugLimiter.size() > 5000) debugLimiter.clear();
    }

    private void process(Flag f) {
        PlayerData d = f.data;
        Check c = f.check;
        CheckSettings s = c.getSettings();
        Player player = d.getPlayer();
        if (player != null && !d.quit) {
            WasabiFlagEvent event = new WasabiFlagEvent(player, c, f.vlAdded, f.info);
            plugin.getServer().getPluginManager().callEvent(event);
            if (event.isCancelled()) return;
        }
        double add = f.vlAdded;
        if (!c.isExploitCheck()) add *= plugin.getTrust().multiplier(d);
        ViolationRecord rec = plugin.getViolations().add(d, c, add, f.time);
        if (!s.experimental) {
            d.sessionFlags++;
            d.lastRealFlag = f.time;
        }
        d.history.addFirst(new FlagEntry(c.getName(), c.getCategory().getDisplay(), rec.vl, f.info, f.time, f.ping, f.tps, s.experimental));
        int max = plugin.getConfiguration().integer("violations.history-size", 50);
        while (d.history.size() > max) d.history.pollLast();
        plugin.getLog().flag(d.getName() + " (" + d.getUuid() + ") " + c.getName() + " vl=" + Text.fmt(rec.vl)
                + " +" + Text.fmt(add) + " ping=" + f.ping + " tps=" + Text.fmt(f.tps)
                + (s.experimental ? " [experimental]" : "") + (s.silent ? " [silent]" : "")
                + (f.reliable ? "" : " [unreliable: " + f.unreliableReason + "]") + " | " + f.info);
        if (plugin.getConfiguration().bool("storage.store-flags", true)) {
            plugin.getStorage().queueFlag(new FlagRecord(d.getUuid(), d.getName(), c.getName(), rec.vl, f.info, f.ping,
                    f.tps, f.world, f.x, f.y, f.z, f.time));
        }
        plugin.getAlerts().handleFlag(f, rec);
        if (!s.experimental && !s.silent) {
            plugin.getPunishments().evaluate(d, c, rec, f);
            plugin.getPunishments().countFlag(d, c, f);
        }
        plugin.getWebhooks().onFlag(f, rec);
    }

    private void doSetback(PlayerData d) {
        d.setbackPending = false;
        Player p = d.getPlayer();
        if (p == null || !p.isOnline() || d.quit) return;
        long now = System.currentTimeMillis();
        if (now - d.lastSetback < plugin.getConfiguration().lng("movement.setback-cooldown-ms", 100)) return;
        double x, y, z;
        synchronized (d) {
            if (!d.safeValid) return;
            x = d.safeX;
            y = d.safeY;
            z = d.safeZ;
        }
        World w = p.getWorld();
        if (d.worldName == null || !d.worldName.equals(w.getName())) return;
        Location loc = new Location(w, x, y, z, p.getLocation().getYaw(), p.getLocation().getPitch());
        d.lastSetback = now;
        p.setVelocity(new Vector(0, 0, 0));
        p.teleport(loc, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    private boolean runs(Check c, PlayerData d) {
        return c.isEnabled() && !d.isBypassing(c.getId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onBlockBreak(d, e);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onBlockPlace(d, e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer().getUniqueId());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onChat(d, e);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onCommand(d, e);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onConsume(d, e);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        PlayerData d = plugin.getPlayers().get((Player) e.getEntity());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onShootBow(d, e);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        PlayerData d = plugin.getPlayers().get((Player) e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onInventoryOpen(d, e);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSign(SignChangeEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onSignChange(d, e);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent e) {
        PlayerData d = plugin.getPlayers().get(e.getPlayer());
        if (d == null) return;
        d.gameModeChange = System.currentTimeMillis();
        d.gameMode = modeId(e.getNewGameMode());
        for (EventCheck c : eventChecks) if (runs((Check) c, d)) c.onGameModeChange(d, e);
    }

    public static int modeId(GameMode m) {
        switch (m) {
            case CREATIVE: return 1;
            case ADVENTURE: return 2;
            case SPECTATOR: return 3;
            default: return 0;
        }
    }

    /** Snapshot of VLs by check name (main thread). */
    public Map<String, Double> violationsOf(PlayerData d) {
        Map<String, Double> out = new LinkedHashMap<String, Double>();
        for (Check c : checks) {
            ViolationRecord r = d.violationIfPresent(c.getId());
            if (r != null && r.vl > 0) out.put(c.getName(), r.vl);
        }
        return out;
    }
}
