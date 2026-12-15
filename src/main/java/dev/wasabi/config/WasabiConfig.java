package dev.wasabi.config;

import dev.wasabi.util.Text;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Typed, validated view of config.yml.
 * <p>
 * A reload parses the file into a brand new {@link FileConfiguration} and swaps the reference atomically.
 * Readers (including packet threads) therefore always see a complete, never-mutated configuration.
 */
public final class WasabiConfig {

    private volatile FileConfiguration cfg;
    private volatile FileConfiguration defaults;
    private final File file;

    public WasabiConfig(File file) {
        this.file = file;
    }

    /** Loads (or reloads) the file. Returns a list of human-readable problems found during validation. */
    public List<String> load(InputStream defaultResource) {
        List<String> problems = new ArrayList<String>();
        YamlConfiguration loaded = new YamlConfiguration();
        try {
            loaded.load(file);
        } catch (Exception e) {
            if (cfg != null) {
                // reload: keep the configuration that is currently active
                problems.add("config.yml could not be parsed (" + e.getMessage() + "). The previous configuration stays active; nothing was reloaded.");
                return problems;
            }
            problems.add("config.yml could not be parsed (" + e.getMessage() + "). Using built-in defaults until it is fixed.");
            loaded = new YamlConfiguration();
        }
        if (defaultResource != null) {
            YamlConfiguration def = YamlConfiguration.loadConfiguration(new InputStreamReader(defaultResource, StandardCharsets.UTF_8));
            loaded.setDefaults(def);
            defaults = def;
        }
        validate(loaded, problems);
        cfg = loaded;
        dev.wasabi.util.Style.configure(this);
        return problems;
    }

    public FileConfiguration raw() {
        return cfg;
    }

    public File getFile() {
        return file;
    }

    public boolean bool(String path) {
        return cfg.getBoolean(path);
    }

    public boolean bool(String path, boolean def) {
        return cfg.getBoolean(path, def);
    }

    public int integer(String path, int def) {
        return cfg.getInt(path, def);
    }

    public double num(String path, double def) {
        return cfg.getDouble(path, def);
    }

    public long lng(String path, long def) {
        return cfg.getLong(path, def);
    }

    public String str(String path, String def) {
        String s = cfg.getString(path);
        return s == null ? def : s;
    }

    public List<String> list(String path) {
        List<String> l = cfg.getStringList(path);
        return l == null ? Collections.<String>emptyList() : l;
    }

    public ConfigurationSection section(String path) {
        return cfg.getConfigurationSection(path);
    }

    /** Coloured message from the messages section, with the configured prefix substituted for %prefix%. */
    public String msg(String key) {
        String raw = str("messages." + key, "&2Missing message: " + key);
        return dev.wasabi.util.Style.fmt(raw.replace("%prefix%", str("general.prefix", DEFAULT_PREFIX)));
    }

    /** Prefix of command replies and messages (theme tokens allowed). */
    public static final String DEFAULT_PREFIX = dev.wasabi.util.Style.DEFAULT_PREFIX;

    public boolean alertsOnly() {
        return bool("general.alerts-only", true);
    }

    public boolean debug() {
        return bool("general.debug", false);
    }

    public String prefix() {
        return dev.wasabi.util.Style.fmt(str("general.prefix", DEFAULT_PREFIX));
    }

    public double standardThreshold() {
        return num("alerts.standard-threshold", 12);
    }

    public double escalatedThreshold() {
        return num("alerts.escalated-threshold", 20);
    }

    /** Builds settings for one check from checks.&lt;category&gt;.&lt;name&gt;. */
    public CheckSettings checkSettings(String category, String name, List<String> problems) {
        String path = "checks." + category.toLowerCase(Locale.ROOT) + "." + name.toLowerCase(Locale.ROOT);
        return CheckSettings.load(cfg.getConfigurationSection(path), standardThreshold(), escalatedThreshold(), problems, path);
    }

    /** Persists a single value to disk (used by GUI toggles). Must be called on the main thread. */
    /**
     * Sets a scalar value and writes it to config.yml. The value is replaced in place in the file text, so the
     * comments and layout of config.yml survive; only when the key is not in the file yet is the file re-saved by
     * Bukkit (which drops comments).
     */
    public void setAndSave(String path, Object value) throws java.io.IOException {
        FileConfiguration current = cfg;
        current.set(path, value);
        java.nio.file.Path fp = file.toPath();
        if (file.isFile()) {
            List<String> lines = java.nio.file.Files.readAllLines(fp, java.nio.charset.StandardCharsets.UTF_8);
            if (replaceInPlace(lines, path.split("\\."), value)) {
                java.nio.file.Path tmp = fp.resolveSibling(file.getName() + ".tmp");
                java.nio.file.Files.write(tmp, lines, java.nio.charset.StandardCharsets.UTF_8);
                java.nio.file.Files.move(tmp, fp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return;
            }
        }
        current.save(file);
    }

    /** Finds {@code a: / b: / c: value} by indentation and replaces the value, keeping any trailing comment. */
    static boolean replaceInPlace(List<String> lines, String[] keys, Object value) {
        int depth = 0;
        int parentIndent = -1;
        int childIndent = 0; // indentation of the keys of the current section (0 at the top level)
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = line.length() - line.replaceAll("^ +", "").length();
            if (depth > 0 && indent <= parentIndent) return false; // left the section without finding the key
            if (childIndent < 0) childIndent = indent;              // first line inside the section
            if (indent != childIndent || trimmed.startsWith("-")) continue;
            String want = keys[depth] + ":";
            if (!trimmed.startsWith(want)) continue;
            if (depth == keys.length - 1) {
                String rest = trimmed.substring(want.length()).trim();
                if (rest.isEmpty()) return false; // a section, not a scalar
                String comment = "";
                int hash = rest.indexOf(" #");
                if (hash >= 0 && !rest.startsWith("\"") && !rest.startsWith("'")) comment = " " + rest.substring(hash).trim();
                lines.set(i, line.substring(0, indent) + want + " " + scalar(value) + comment);
                return true;
            }
            depth++;
            parentIndent = indent;
            childIndent = -1;
        }
        return false;
    }

    private static String scalar(Object v) {
        if (v instanceof Boolean || v instanceof Number) return v.toString();
        return "\"" + String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private void validate(FileConfiguration c, List<String> p) {
        range(c, p, "alerts.standard-threshold", 0, 100000);
        range(c, p, "alerts.escalated-threshold", 0, 100000);
        if (c.getDouble("alerts.escalated-threshold") < c.getDouble("alerts.standard-threshold")) {
            p.add("alerts.escalated-threshold is lower than alerts.standard-threshold");
        }
        range(c, p, "kick-animation.duration", 0, 200);
        range(c, p, "kick-animation.volume", 0, 10);
        range(c, p, "kick-animation.pitch", 0, 2);
        range(c, p, "broadcast.cooldown-ms", 0, 3_600_000);
        range(c, p, "storage.save-interval", 5, 86400);
        range(c, p, "detection.min-tps-for-punishment", 0, 20);
        range(c, p, "detection.max-ping-for-punishment", 0, 100000);
        range(c, p, "performance.world-cache-radius", 0, 3);
        range(c, p, "performance.transaction-interval-ticks", 1, 20);
        range(c, p, "performance.sync-interval-ticks", 1, 20);
        range(c, p, "trust.max-reduction", 0, 0.9);
        range(c, p, "webhooks.rate-limit-per-minute", 1, 120);
        String type = c.getString("storage.type", "sqlite").toLowerCase(Locale.ROOT);
        if (!type.equals("sqlite") && !type.equals("yaml")) {
            p.add("storage.type '" + type + "' is not supported (sqlite | yaml). Falling back to sqlite.");
        }
        if (c.getBoolean("webhooks.enabled")) {
            String url = c.getString("webhooks.url", "");
            if (url == null || !url.startsWith("https://")) p.add("webhooks.enabled is true but webhooks.url is not an https URL; webhooks disabled.");
        }
        try {
            new java.text.SimpleDateFormat(c.getString("ban-message.date-format", "yyyy-MM-dd HH:mm:ss z"));
        } catch (IllegalArgumentException e) {
            p.add("ban-message.date-format is invalid (" + e.getMessage() + "), default pattern will be used.");
        }
        String sound = c.getString("kick-animation.sound", "");
        if (sound != null && !sound.isEmpty() && resolveSound(sound) == null) {
            p.add("kick-animation.sound '" + sound + "' is not a 1.8 sound name; no sound will play.");
        }
        ConfigurationSection checks = c.getConfigurationSection("checks");
        if (checks == null) p.add("No 'checks' section found; all checks use built-in defaults.");
    }

    private static void range(FileConfiguration c, List<String> p, String path, double min, double max) {
        if (!c.contains(path)) return;
        Object o = c.get(path);
        if (!(o instanceof Number)) {
            p.add(path + " must be a number (found '" + o + "')");
            return;
        }
        double v = ((Number) o).doubleValue();
        if (v < min || v > max) p.add(path + " = " + v + " is outside the allowed range [" + min + ", " + max + "]");
    }

    /**
     * Resolves a sound name for 1.8. Accepts 1.8 names (BLAZE_DEATH) and, for convenience, 1.9+ style names
     * (ENTITY_BLAZE_DEATH) by stripping the category prefix.
     */
    public static org.bukkit.Sound resolveSound(String name) {
        if (name == null || name.isEmpty() || name.equalsIgnoreCase("none")) return null;
        String n = name.toUpperCase(Locale.ROOT);
        try {
            return org.bukkit.Sound.valueOf(n);
        } catch (IllegalArgumentException ignored) {
            // try modern -> legacy mapping below
        }
        String[] prefixes = {"ENTITY_", "BLOCK_", "ITEM_", "UI_", "MUSIC_", "AMBIENT_", "WEATHER_"};
        for (String pre : prefixes) {
            if (n.startsWith(pre)) {
                try {
                    return org.bukkit.Sound.valueOf(n.substring(pre.length()));
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }
        return null;
    }
}
