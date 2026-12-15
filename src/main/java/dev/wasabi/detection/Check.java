package dev.wasabi.detection;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.player.PlayerData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Base class of every Wasabi check (built-in or registered through the API).
 * <p>
 * A check implements one or more listener interfaces ({@link PacketCheck}, {@link MoveCheck}, {@link AttackCheck},
 * {@link EventCheck}). Packet/move/attack callbacks run on the player's Netty thread with the PlayerData lock held;
 * {@link EventCheck} callbacks run on the thread of the Bukkit event (main thread, or async for chat).
 * <p>
 * Checks call {@link #flag} when they have evidence. VL accounting, alerts, logging and punishments are handled
 * centrally by the {@link DetectionManager} on the main thread.
 */
public abstract class Check {

    private final String name;
    private final CheckCategory category;
    private final String description;
    private final boolean exploit;
    private int id = -1;
    protected Wasabi plugin;
    private volatile CheckSettings settings = CheckSettings.defaults(12, 20);
    private final List<Type> types = new ArrayList<Type>();

    /**
     * One lettered detection inside a check ("KillAura (B)"). Every type targets a different way of cheating or
     * bypassing, shares the check's VL and settings, and can be switched off on its own with
     * {@code options.disabled-types: [B]}.
     */
    public static final class Type {
        public final char letter;
        public final String name;
        public final String description;

        Type(char letter, String name, String description) {
            this.letter = letter;
            this.name = name;
            this.description = description;
        }
    }

    /**
     * @param exploit true when a flag is hard evidence of a modified client (impossible packets, crash exploits).
     *                The trust system never reduces such flags.
     */
    protected Check(String name, CheckCategory category, String description, boolean exploit) {
        this.name = name;
        this.category = category;
        this.description = description;
        this.exploit = exploit;
    }

    /** Gives a check that is not registered a per-player state slot (offline tests; no-op once registered). */
    public final void bindOffline(int slot) {
        if (plugin == null && id < 0) this.id = slot;
    }

    final void bind(Wasabi plugin, int id) {
        this.plugin = plugin;
        this.id = id;
    }

    public final String getName() {
        return name;
    }

    public final CheckCategory getCategory() {
        return category;
    }

    public final String getDescription() {
        return description;
    }

    public final boolean isExploitCheck() {
        return exploit;
    }

    public final int getId() {
        return id;
    }

    public final CheckSettings getSettings() {
        return settings;
    }

    public final void setSettings(CheckSettings settings) {
        this.settings = settings;
    }

    public final boolean isEnabled() {
        return settings.enabled;
    }

    public final String getBypassPermission() {
        return "wasabi.bypass." + name.toLowerCase(Locale.ROOT);
    }

    public final String getSilentPermission() {
        return "wasabi.silent." + name.toLowerCase(Locale.ROOT);
    }

    /** True if the check should run for this player right now. */
    protected final boolean active(PlayerData d) {
        return settings.enabled && !d.isBypassing(id);
    }

    /** Declares a lettered type (call from the constructor, in letter order). */
    protected final void type(char letter, String typeName, String typeDescription) {
        types.add(new Type(letter, typeName, typeDescription));
    }

    public final List<Type> getTypes() {
        return Collections.unmodifiableList(types);
    }

    /** The declared type with this letter, or null. */
    public final Type getType(String letter) {
        if (letter == null || letter.length() != 1) return null;
        for (Type t : types) if (t.letter == letter.charAt(0)) return t;
        return null;
    }

    /** False when the type is listed in options.disabled-types. */
    public final boolean typeEnabled(char letter) {
        for (String s : settings.getStringList("disabled-types")) {
            if (s.length() == 1 && Character.toUpperCase(s.charAt(0)) == letter) return false;
        }
        return true;
    }

    /** Flags type {@code type} (shown as "Check (X)") with the configured vl-per-flag. */
    protected final void flag(PlayerData d, char type, String info) {
        flag(d, type, 1.0, info);
    }

    /** Flags type {@code type} (shown as "Check (X)") with vl-per-flag multiplied by {@code weight}. */
    protected final void flag(PlayerData d, char type, double weight, String info) {
        if (!typeEnabled(type)) return;
        flag(d, weight, "[" + type + "] " + info);
    }

    /** Flags with the configured vl-per-flag. */
    protected final void flag(PlayerData d, String info) {
        flag(d, 1.0, info);
    }

    /** Flags with vl-per-flag multiplied by {@code weight} (e.g. proportional to how far over the limit). */
    protected final void flag(PlayerData d, double weight, String info) {
        if (!active(d)) return;
        Wasabi p = plugin;
        if (p == null) { // not registered: offline tests read flags through the sink
            Sink sink = offlineSink;
            if (sink != null) sink.flag(this, d, info);
            return;
        }
        p.getDetection().flag(this, d, settings.vlPerFlag * Math.max(0.1, weight), info);
    }

    /** Receives the flags of checks that are not registered with the plugin (offline tests only). */
    public interface Sink {
        void flag(Check check, PlayerData d, String info);
    }

    private static volatile Sink offlineSink;

    public static void setOfflineSink(Sink sink) {
        offlineSink = sink;
    }

    /** True if the check may actively counter the cheat (setback / cancel). False in silent mode. */
    protected final boolean mitigates() {
        CheckSettings s = settings;
        return s.mitigation && !s.silent && s.enabled;
    }

    /** Requests a setback to the last legitimate position (movement checks). */
    protected final void setback(PlayerData d) {
        if (mitigates() && plugin != null) plugin.getDetection().requestSetback(d, name);
    }

    @SuppressWarnings("unchecked")
    protected final <T> T state(PlayerData d) {
        Object s = d.getCheckState(id);
        if (s == null) {
            s = createState();
            d.setCheckState(id, s);
        }
        return (T) s;
    }

    /** Override to provide a per-player state object for {@link #state(PlayerData)}. */
    protected Object createState() {
        return null;
    }

    protected final double opt(String key, double def) {
        return settings.getDouble(key, def);
    }

    protected final int optInt(String key, int def) {
        return settings.getInt(key, def);
    }

    protected final boolean optBool(String key, boolean def) {
        return settings.getBoolean(key, def);
    }

    /** Debug output for staff in verbose mode / console when general.debug is on. */
    protected final void debug(PlayerData d, String message) {
        plugin.getDetection().debug(this, d, message);
    }
}
