package dev.wasabi.evidence;

import dev.wasabi.Wasabi;
import dev.wasabi.moderation.ReplayManager;
import dev.wasabi.util.Style;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Evidence Files: writes {@link EvidenceExporter} pages to plugins/Wasabi/evidence/, keeps an index (id, player,
 * time, reason, SHA-256) and verifies copies. Recordings are captured on the main thread; pages are built and
 * written asynchronously. Ids are random 10-character codes, so links cannot be guessed.
 */
public final class EvidenceManager {

    /** Called on the main thread with the new id, or null and an error. */
    public interface Done {
        void done(String id, String error);
    }

    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private final Wasabi plugin;
    private final File dir, indexFile;
    private final SecureRandom random = new SecureRandom();
    private final YamlConfiguration index = new YamlConfiguration(); // guarded by itself
    private EvidenceServer server;

    public EvidenceManager(Wasabi plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "evidence");
        this.indexFile = new File(dir, "index.yml");
    }

    public void start() {
        if (!dir.exists() && !dir.mkdirs()) plugin.getLog().warn("Could not create " + dir.getAbsolutePath());
        if (indexFile.exists()) {
            try {
                synchronized (index) {
                    index.load(indexFile);
                }
            } catch (IOException | org.bukkit.configuration.InvalidConfigurationException e) {
                plugin.getLog().error("Could not read evidence/index.yml; new files are still indexed", e);
            }
        }
        if (plugin.getConfiguration().bool("evidence.web.enabled", false)) {
            server = new EvidenceServer(plugin, dir);
            server.start(plugin.getConfiguration().str("evidence.web.bind", "0.0.0.0"), plugin.getConfiguration().integer("evidence.web.port", 8765));
        }
    }

    public void stop() {
        if (server != null) server.stop();
        server = null;
    }

    public boolean enabled() {
        return plugin.getConfiguration().bool("evidence.enabled", true);
    }

    /** Link to a file when the web server is on, otherwise null. */
    public String link(String id) {
        if (server == null || !server.running()) return null;
        String base = plugin.getConfiguration().str("evidence.web.public-url", "");
        if (base == null || base.trim().isEmpty()) {
            base = "http://" + plugin.getServer().getIp().replace("0.0.0.0", "") + ":" + plugin.getConfiguration().integer("evidence.web.port", 8765);
            if (base.startsWith("http://:")) base = "http://localhost" + base.substring("http://".length());
        }
        return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + "/e/" + id;
    }

    public File file(String id) {
        return new File(dir, id + ".html");
    }

    /**
     * Captures the last {@code seconds} of a player's fight (main thread) and writes the page in the background.
     * Returns false when there is nothing recorded.
     */
    public boolean create(String name, UUID uuid, int seconds, String reason, Map<String, String> extra, final Done done) {
        ReplayManager replays = plugin.getReplays();
        final ReplayManager.Recording rec = replays == null ? null : replays.find(name, seconds);
        if (rec == null) return false;
        final List<EvidenceExporter.ActorData> actors = replays.evidenceActors(rec);
        final List<dev.wasabi.violation.FlagEntry> flags = replays.evidenceFlags(rec);
        final String id = newId();
        final long now = System.currentTimeMillis();
        final boolean anonymize = plugin.getConfiguration().bool("evidence.anonymize-players", false);
        final Map<String, String> ex = extra == null ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(extra);
        final String playerName = rec.getPlayer();
        final String uuidText = uuid == null ? "" : uuid.toString();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                String error = null;
                try {
                    EvidenceExporter.Page page = EvidenceExporter.export(id, reason, now, actors, flags, ex, anonymize);
                    File tmp = new File(dir, id + ".html.tmp");
                    Files.write(tmp.toPath(), page.html.getBytes(StandardCharsets.UTF_8));
                    Files.move(tmp.toPath(), file(id).toPath(), StandardCopyOption.REPLACE_EXISTING);
                    synchronized (index) {
                        index.set(id + ".player", playerName);
                        index.set(id + ".uuid", uuidText);
                        index.set(id + ".created", now);
                        index.set(id + ".reason", reason);
                        index.set(id + ".sha256", page.sha256);
                        index.save(indexFile);
                    }
                    plugin.getLog().info("Evidence file " + id + " written for " + playerName + " (" + reason + ")");
                } catch (IOException | RuntimeException e) {
                    plugin.getLog().error("Writing evidence file " + id, e);
                    error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                final String err = error;
                plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
                    @Override
                    public void run() {
                        if (done != null) done.done(err == null ? id : null, err);
                    }
                });
            }
        });
        return true;
    }

    /** Summary lines for a player's evidence page: AutoMod score, model score, client fingerprint. Main thread. */
    public Map<String, String> extras(UUID uuid) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        dev.wasabi.player.PlayerData d = uuid == null ? null : plugin.getPlayers().get(uuid);
        if (d == null) return m;
        if (plugin.getAutoMod() != null) m.put("AutoMod score", Long.toString(Math.round(plugin.getAutoMod().score(d))));
        if (!Double.isNaN(d.lastModelScore)) m.put("Combat model", Math.round(d.lastModelScore * 100) + "% cheating");
        if (plugin.getFingerprints() != null) {
            String sig = plugin.getFingerprints().summary(d);
            if (sig != null) m.put("Cheat signature", sig);
        }
        m.put("Ping", d.ping() + " ms");
        m.put("Client", d.legacyClient() ? "1.8.x" : "newer than 1.8 (protocol " + d.protocol + ")");
        return m;
    }

    /** Index entries, newest first, optionally of one player (name, case-insensitive). */
    public List<String[]> list(String player, int max) {
        List<String[]> out = new ArrayList<String[]>();
        synchronized (index) {
            for (String id : index.getKeys(false)) {
                ConfigurationSection c = index.getConfigurationSection(id);
                if (c == null) continue;
                if (player != null && !player.equalsIgnoreCase(c.getString("player", ""))) continue;
                out.add(new String[]{id, c.getString("player", "?"), Long.toString(c.getLong("created")), c.getString("reason", "")});
            }
        }
        out.sort((a, b) -> Long.compare(Long.parseLong(b[2]), Long.parseLong(a[2])));
        return out.size() > max ? out.subList(0, max) : out;
    }

    /**
     * Checks a stored file against the hash recorded when it was written: "ok", "modified", or an explanation.
     * Reads the file, so call it off the main thread.
     */
    public String verify(String id) {
        String expected;
        synchronized (index) {
            expected = index.getString(id + ".sha256");
        }
        if (expected == null) return "unknown id";
        File f = file(id);
        if (!f.exists()) return "file missing";
        try {
            String actual = EvidenceExporter.embeddedHash(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            if (actual == null) return "not an evidence file";
            return actual.equals(expected) ? "ok" : "modified";
        } catch (IOException e) {
            plugin.getLog().error("Reading evidence file " + id, e);
            return "unreadable (" + e.getMessage() + ")";
        }
    }

    /** Checks any page (for example one a player sent back) against the index by its embedded hash. */
    public String verifyHash(String hash) {
        synchronized (index) {
            for (String id : index.getKeys(false)) if (hash.equalsIgnoreCase(index.getString(id + ".sha256", ""))) return id;
        }
        return null;
    }

    public static boolean validId(String id) {
        if (id == null || id.length() != 10) return false;
        for (char c : id.toCharArray()) if (ALPHABET.indexOf(c) < 0) return false;
        return true;
    }

    private String newId() {
        StringBuilder b = new StringBuilder(10);
        for (int i = 0; i < 10; i++) b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return b.toString();
    }

    /** Sends a finished file to a sender: clickable link when the web server is on, else the path. */
    public void announce(CommandSender to, String id) {
        String link = link(id);
        if (link != null) {
            dev.wasabi.util.Chat.link(to, Style.info("Evidence file {v}" + id + "{t} ready: {a}" + link), Style.line("{m}Click to open in a browser"), link);
        } else {
            to.sendMessage(Style.info("Evidence file {v}" + id + "{t} written to {v}plugins/Wasabi/evidence/" + id + ".html"));
        }
    }

    public String status() {
        return server != null && server.running() ? "links on port " + plugin.getConfiguration().integer("evidence.web.port", 8765) : "files only";
    }

    static String upper(String s) {
        return s.toUpperCase(Locale.ROOT);
    }
}
