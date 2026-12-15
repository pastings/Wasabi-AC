package dev.wasabi.api;

import dev.wasabi.Wasabi;
import dev.wasabi.detection.Check;
import dev.wasabi.player.PlayerData;
import dev.wasabi.punishment.BanManager;
import dev.wasabi.storage.BanRecord;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Public API of Wasabi. Obtain it with {@code Bukkit.getServicesManager().load(WasabiAPI.class)} or
 * {@link WasabiProvider#get()}. All methods must be called on the main server thread unless stated otherwise.
 *
 * <p>Events (package {@code dev.wasabi.api.events}): WasabiFlagEvent (cancellable, VL adjustable),
 * WasabiPunishEvent (cancellable), WasabiBanEvent (cancellable, reason / duration adjustable),
 * WasabiUnbanEvent and WasabiFreezeEvent.</p>
 *
 * <p>Custom checks extend {@link Check} and implement one or more of PacketCheck, MoveCheck, AttackCheck,
 * EventCheck; register them with {@link #registerCheck(Check)}. Settings are read from
 * {@code checks.<category>.<name>} in config.yml (defaults apply when absent).</p>
 */
public final class WasabiAPI {

    private final Wasabi plugin;

    public WasabiAPI(Wasabi plugin) {
        this.plugin = plugin;
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Wasabi API calls must be made on the main thread");
    }

    /** Registers a custom check. Its name must be unique. */
    public void registerCheck(Check check) {
        requireMainThread();
        plugin.getDetection().register(check);
    }

    public void unregisterCheck(Check check) {
        requireMainThread();
        plugin.getDetection().unregister(check);
    }

    public List<Check> getChecks() {
        return Collections.unmodifiableList(new ArrayList<Check>(plugin.getDetection().getChecks()));
    }

    public Check getCheck(String name) {
        return plugin.getDetection().getCheck(name);
    }

    /** Current violation level of a player for a check (0 if none or offline). Thread-safe read. */
    public double getViolationLevel(Player player, String check) {
        PlayerData d = plugin.getPlayers().get(player);
        Check c = plugin.getDetection().getCheck(check);
        if (d == null || c == null) return 0;
        return plugin.getViolations().get(d, c);
    }

    /** All non-zero violation levels of a player by check name. */
    public Map<String, Double> getViolations(Player player) {
        PlayerData d = plugin.getPlayers().get(player);
        if (d == null) return Collections.emptyMap();
        return plugin.getDetection().violationsOf(d);
    }

    /** Clears one check (or all when {@code check} is null). */
    public void clearViolations(Player player, String check) {
        requireMainThread();
        PlayerData d = plugin.getPlayers().get(player);
        if (d == null) return;
        plugin.getViolations().clear(d, check == null ? null : plugin.getDetection().getCheck(check));
    }

    /** Estimated round trip latency (transaction based) in ms. */
    public int getPing(Player player) {
        PlayerData d = plugin.getPlayers().get(player);
        return d == null ? -1 : d.ping();
    }

    /** Trust score in [0, 1] (never an exemption: it only scales violation gain). */
    public double getTrust(Player player) {
        PlayerData d = plugin.getPlayers().get(player);
        return d == null ? 0 : plugin.getTrust().score(d);
    }

    public boolean isFrozen(UUID uuid) {
        return plugin.getModeration().isFrozen(uuid);
    }

    public boolean isBanned(UUID uuid) {
        return plugin.getBans().isBanned(uuid);
    }

    public BanRecord getActiveBan(UUID uuid) {
        return plugin.getBans().getActiveBan(uuid);
    }

    /**
     * Bans a player (persisted, broadcast and webhook as configured).
     * @param durationMs -1 for permanent
     */
    public BanManager.Result ban(UUID uuid, String name, String reason, long durationMs, String staff) {
        requireMainThread();
        return plugin.getBans().ban(uuid, name, reason, durationMs, staff, false);
    }

    public boolean unban(UUID uuid, String staff) {
        requireMainThread();
        return plugin.getBans().unban(uuid, staff);
    }

    /** Kicks with the configured kick animation (unless the player bypasses it). */
    public boolean kick(Player player, String reason, String staff) {
        requireMainThread();
        return plugin.getPunishments().kick(player, reason, staff, false, false);
    }

    /** True when Wasabi only alerts and never punishes automatically. */
    public boolean isAlertsOnly() {
        return plugin.getConfiguration().alertsOnly();
    }

    /**
     * Enables or disables a check at runtime.
     * @param persist also write the change to config.yml (otherwise it lasts until the next reload)
     * @return false if no check has that name, or saving config.yml failed
     */
    public boolean setCheckEnabled(String check, boolean enabled, boolean persist) {
        return setCheckFlag(check, "enabled", enabled, persist);
    }

    /** Makes a check silent (detect and alert only: no setbacks, no punishments) or normal again. */
    public boolean setCheckSilent(String check, boolean silent, boolean persist) {
        return setCheckFlag(check, "silent", silent, persist);
    }

    private boolean setCheckFlag(String check, String key, boolean value, boolean persist) {
        requireMainThread();
        Check c = plugin.getDetection().getCheck(check);
        if (c == null) return false;
        if (persist) {
            String path = "checks." + c.getCategory().configKey() + "." + c.getName().toLowerCase(java.util.Locale.ROOT) + "." + key;
            try {
                plugin.getConfiguration().setAndSave(path, value);
            } catch (java.io.IOException e) {
                plugin.getLog().error("API: saving " + path, e);
                return false;
            }
        }
        c.setSettings(key.equals("enabled") ? c.getSettings().withEnabled(value) : c.getSettings().withSilent(value));
        return true;
    }

    /** Freezes an online player (recorded as frozen by the console). */
    public boolean freeze(Player player) {
        requireMainThread();
        return plugin.getModeration().freeze(player, Bukkit.getConsoleSender());
    }

    public boolean thaw(UUID uuid, String name) {
        requireMainThread();
        return plugin.getModeration().thaw(uuid, name, Bukkit.getConsoleSender());
    }

    /** Immutable snapshot of what Wasabi knows about an online player. */
    public static final class PlayerInfo {
        public final UUID uuid;
        public final String name;
        public final int ping;
        public final int jitter;
        public final String clientBrand;
        public final double totalViolations;
        public final Map<String, Double> violations;
        public final long sessionFlags;
        public final double trust;
        public final boolean frozen;
        public final boolean sensitivityResolved;
        public final double sensitivity;

        PlayerInfo(UUID uuid, String name, int ping, int jitter, String clientBrand, double totalViolations, Map<String, Double> violations,
                   long sessionFlags, double trust, boolean frozen, boolean sensitivityResolved, double sensitivity) {
            this.uuid = uuid;
            this.name = name;
            this.ping = ping;
            this.jitter = jitter;
            this.clientBrand = clientBrand;
            this.totalViolations = totalViolations;
            this.violations = violations;
            this.sessionFlags = sessionFlags;
            this.trust = trust;
            this.frozen = frozen;
            this.sensitivityResolved = sensitivityResolved;
            this.sensitivity = sensitivity;
        }
    }

    /** Snapshot of a player's Wasabi data, or null when the player is offline or not tracked yet. Main thread. */
    public PlayerInfo getPlayerInfo(Player player) {
        requireMainThread();
        PlayerData d = plugin.getPlayers().get(player);
        if (d == null) return null;
        return new PlayerInfo(player.getUniqueId(), player.getName(), d.ping(), d.transactionJitter, d.brand, d.totalViolations(),
                Collections.unmodifiableMap(new java.util.HashMap<String, Double>(plugin.getDetection().violationsOf(d))), d.sessionFlags,
                plugin.getTrust().score(d), plugin.getModeration().isFrozen(player.getUniqueId()),
                d.sensitivity.isResolved(), d.sensitivity.isResolved() ? d.sensitivity.getSensitivity() : -1);
    }
}
