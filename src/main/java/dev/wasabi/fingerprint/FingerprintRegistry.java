package dev.wasabi.fingerprint;

import dev.wasabi.Wasabi;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Remembers behaviour signatures ({@link Fingerprint}) of banned and heavily flagged players in
 * plugins/Wasabi/fingerprints.yml and, once a minute, compares online players' signatures with them. A player whose
 * signature equals (or closely resembles) one of a banned player gets a staff notice: same cheat setup, possibly the
 * same person on another account. Main thread, saves asynchronously.
 */
public final class FingerprintRegistry {

    /** One player who showed a signature. */
    public static final class Sighting {
        public final String code, uuid, name;
        public final long time;
        public final boolean banned;
        public final double similarity;

        Sighting(String code, String uuid, String name, long time, boolean banned, double similarity) {
            this.code = code;
            this.uuid = uuid;
            this.name = name;
            this.time = time;
            this.banned = banned;
            this.similarity = similarity;
        }
    }

    private final Wasabi plugin;
    private final File file;
    private final YamlConfiguration data = new YamlConfiguration();
    private BukkitTask task;

    public FingerprintRegistry(Wasabi plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "fingerprints.yml");
    }

    public boolean enabled() {
        return plugin.getConfiguration().bool("fingerprint.enabled", true);
    }

    public void start() {
        if (file.exists()) {
            try {
                data.load(file);
            } catch (IOException | org.bukkit.configuration.InvalidConfigurationException e) {
                plugin.getLog().error("Could not read fingerprints.yml; starting with an empty registry", e);
            }
        }
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::scan, 1200L, 1200L);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    /** Traits of a player's current flag history. Main thread (the history is main-thread state). */
    public TreeSet<Fingerprint.Trait> traits(PlayerData d) {
        return Fingerprint.traits(d.history, Math.max(1, plugin.getConfiguration().integer("fingerprint.min-flags-per-trait", 2)));
    }

    private int minTraits() {
        return Math.max(1, plugin.getConfiguration().integer("fingerprint.min-traits", 2));
    }

    /** Stores a player's signature (on ban, or when they leave heavily flagged). */
    public void record(PlayerData d, boolean banned) {
        if (!enabled()) return;
        TreeSet<Fingerprint.Trait> t = traits(d);
        if (t.size() < minTraits()) return;
        String code = Fingerprint.code(t);
        String base = "codes." + code;
        data.set(base + ".traits", Fingerprint.keys(t));
        data.set(base + ".description", Fingerprint.describe(t));
        String p = base + ".players." + d.getUuid();
        data.set(p + ".name", d.getName());
        data.set(p + ".time", System.currentTimeMillis());
        data.set(p + ".banned", banned || data.getBoolean(p + ".banned", false));
        save();
    }

    private void save() {
        final String text = data.saveToString();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (file) {
                try {
                    File tmp = new File(file.getParentFile(), "fingerprints.yml.tmp");
                    java.nio.file.Files.write(tmp.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    plugin.getLog().error("Saving fingerprints.yml", e);
                }
            }
        });
    }

    /** Other players whose stored signature equals or resembles this trait set, most similar first. */
    public List<Sighting> matches(TreeSet<Fingerprint.Trait> traits, UUID exclude) {
        List<Sighting> out = new ArrayList<Sighting>();
        ConfigurationSection codes = data.getConfigurationSection("codes");
        if (codes == null || traits.isEmpty()) return out;
        List<String> keys = Fingerprint.keys(traits);
        double min = plugin.getConfiguration().num("fingerprint.similarity", 0.75);
        for (String code : codes.getKeys(false)) {
            double sim = Fingerprint.similarity(keys, codes.getStringList(code + ".traits"));
            if (sim < min) continue;
            ConfigurationSection players = codes.getConfigurationSection(code + ".players");
            if (players == null) continue;
            for (String uuid : players.getKeys(false)) {
                if (exclude != null && exclude.toString().equals(uuid)) continue;
                out.add(new Sighting(code, uuid, players.getString(uuid + ".name", "?"), players.getLong(uuid + ".time"),
                        players.getBoolean(uuid + ".banned"), sim));
            }
        }
        out.sort((a, b) -> a.similarity != b.similarity ? Double.compare(b.similarity, a.similarity) : Long.compare(b.time, a.time));
        return out;
    }

    /** Players stored under one code. */
    public List<Sighting> byCode(String code) {
        List<Sighting> out = new ArrayList<Sighting>();
        ConfigurationSection players = data.getConfigurationSection("codes." + code + ".players");
        if (players == null) return out;
        for (String uuid : players.getKeys(false)) {
            out.add(new Sighting(code, uuid, players.getString(uuid + ".name", "?"), players.getLong(uuid + ".time"), players.getBoolean(uuid + ".banned"), 1));
        }
        out.sort((a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    /** "WSB-7KQ2MD · Rotation: aim lock · Aura: autoblock" or null without enough traits. */
    public String summary(PlayerData d) {
        TreeSet<Fingerprint.Trait> t = traits(d);
        if (t.size() < minTraits()) return null;
        return Fingerprint.code(t) + " · " + Fingerprint.describe(t);
    }

    /** Once a minute: online flagged players whose signature matches a banned player's. */
    private void scan() {
        if (!enabled()) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            PlayerData d = plugin.getPlayers().get(p);
            if (d == null || d.sessionFlags == 0) continue;
            TreeSet<Fingerprint.Trait> t = traits(d);
            if (t.size() < minTraits()) continue;
            String code = Fingerprint.code(t);
            if (code.equals(d.announcedSignature)) continue;
            Sighting banned = null;
            int count = 0;
            for (Sighting s : matches(t, d.getUuid())) {
                if (!s.banned) continue;
                count++;
                if (banned == null) banned = s;
            }
            if (banned == null) continue;
            d.announcedSignature = code;
            String line = Style.info("{v}" + p.getName() + "{t}'s cheat signature {a}" + code + "{t} "
                    + (banned.similarity >= 0.999 ? "matches" : "resembles (" + Math.round(banned.similarity * 100) + "%)") + " {v}"
                    + Text.sanitize(banned.name) + "{t}" + (count > 1 ? " and " + (count - 1) + " more banned player" + (count > 2 ? "s" : "") : "")
                    + ". {m}/wasabi fingerprint " + p.getName());
            for (Player staff : plugin.getServer().getOnlinePlayers()) {
                if (staff.hasPermission("wasabi.fingerprint")) {
                    dev.wasabi.util.Chat.send(staff, line, Style.line("{m}Same techniques: same client setup or the same person.\n"
                            + Style.line("{t}" + Fingerprint.describe(t))), "/wasabi fingerprint " + p.getName(), false);
                }
            }
            plugin.getLog().info(p.getName() + " signature " + code + " matches banned " + banned.name);
        }
    }
}
