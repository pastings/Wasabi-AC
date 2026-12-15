package dev.wasabi.ml;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.ml.network.NetworkProtocol;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * The Wasabi network: servers running Wasabi share anonymous, labelled fight windows with a collector, which trains
 * one model on the fights of every participating server and publishes it signed. Each server downloads it, checks the
 * signature and uses it until it has a model trained on enough of its own labelled fights.
 * <p>
 * <b>Opt-out:</b> {@code ml.network.share: false} (or {@code /wasabi ml share off}) stops all uploads;
 * {@code ml.network.download-model: false} stops downloads; players with {@code wasabi.ml.noshare} are never shared.
 * What is shared is listed in {@link NetworkProtocol}: no names, UUIDs, IPs, chat, positions or times. Only windows
 * with a label are shared, and only once they are older than {@code ml.network.settle-hours} (a ban labels the hours
 * before it, so a window's label is final by then).
 * <p>
 * Network I/O runs asynchronously; results are applied without touching the Bukkit API off the main thread.
 */
public final class NetworkClient {

    /**
     * The project's collector and its public key. Forks and private networks set their own with
     * {@code ml.network.endpoint} and {@code ml.network.public-key}. Empty means this build has no default collector:
     * nothing is sent anywhere until a server sets one.
     */
    public static final String DEFAULT_ENDPOINT = "";
    public static final String DEFAULT_PUBLIC_KEY = "";

    private final Wasabi plugin;
    private final CombatData data;
    private final File file, modelFile;
    private String install;
    private byte[] secret;
    private volatile long cursor, lastUpload, lastDownload;
    private volatile int lastUploadCount, totalShared;
    private volatile String lastError, modelVersion;
    private BukkitTask uploadTask, downloadTask;

    public NetworkClient(Wasabi plugin, CombatData data, File dir) {
        this.plugin = plugin;
        this.data = data;
        this.file = new File(dir, "network.yml");
        this.modelFile = new File(dir, "network-model.txt");
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    public String endpoint() {
        String e = cfg().str("ml.network.endpoint", "").trim();
        if (e.isEmpty()) e = DEFAULT_ENDPOINT;
        while (e.endsWith("/")) e = e.substring(0, e.length() - 1);
        return e;
    }

    private String publicKey() {
        String k = cfg().str("ml.network.public-key", "").trim();
        return k.isEmpty() ? DEFAULT_PUBLIC_KEY : k;
    }

    /** Only HTTPS, or plain HTTP to this machine (testing a local collector). */
    static boolean safeEndpoint(String e) {
        String l = e.toLowerCase(java.util.Locale.ROOT);
        return l.startsWith("https://") || l.startsWith("http://localhost:") || l.startsWith("http://localhost/")
                || l.startsWith("http://127.0.0.1:") || l.startsWith("http://127.0.0.1/");
    }

    public boolean shareEnabled() {
        return cfg().bool("ml.network.share", true);
    }

    public boolean downloadEnabled() {
        return cfg().bool("ml.network.download-model", true);
    }

    public void start() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        install = y.getString("install");
        String s = y.getString("secret");
        if (install == null || !install.matches("[0-9a-f]{32}") || s == null) {
            SecureRandom r = new SecureRandom();
            byte[] id = new byte[16];
            r.nextBytes(id);
            StringBuilder b = new StringBuilder();
            for (byte x : id) b.append(String.format("%02x", x & 0xff));
            install = b.toString();
            secret = new byte[32];
            r.nextBytes(secret);
            // windows recorded before the first start are not shared retroactively
            cursor = System.currentTimeMillis();
        } else {
            secret = java.util.Base64.getDecoder().decode(s);
            cursor = y.getLong("cursor", System.currentTimeMillis());
            lastUpload = y.getLong("last-upload", 0);
            totalShared = y.getInt("total-shared", 0);
        }
        save();
        if (modelFile.exists()) loadCachedModel();
        String e = endpoint();
        if (shareEnabled() && !e.isEmpty()) {
            plugin.getLog().info("Wasabi network: sharing anonymous labelled fight data with " + e + " to improve cheat detection for every server"
                    + " (no names, UUIDs, IPs, chat or positions). Opt out with ml.network.share: false or /wasabi ml share off.");
        } else if (e.isEmpty()) {
            plugin.getLog().info("Wasabi network: no collector configured (ml.network.endpoint); nothing is shared or downloaded.");
        }
        if (!e.isEmpty() && !safeEndpoint(e)) {
            plugin.getLog().warn("Wasabi network: ml.network.endpoint must use https:// (plain http only to localhost); network disabled");
        }
        long minutes = Math.max(10, cfg().integer("ml.network.upload-minutes", 60));
        uploadTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::uploadSafely, 20L * 300, 20L * 60 * minutes);
        downloadTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::downloadSafely, 20L * 60, 20L * 3600 * 6);
    }

    public void stop() {
        if (uploadTask != null) uploadTask.cancel();
        if (downloadTask != null) downloadTask.cancel();
    }

    private synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().header("Wasabi network state. 'secret' turns player UUIDs into pseudonyms and is never sent; keep this file private.");
        y.set("install", install);
        y.set("secret", java.util.Base64.getEncoder().encodeToString(secret));
        y.set("cursor", cursor);
        y.set("last-upload", lastUpload);
        y.set("total-shared", totalShared);
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLog().error("Could not save ml/network.yml", e);
        }
    }

    private void uploadSafely() {
        try {
            upload();
            lastError = null;
        } catch (IOException | RuntimeException e) {
            lastError = e.getMessage();
            plugin.getLog().warn("Wasabi network upload failed (will retry): " + e.getMessage());
        }
    }

    /** Sends every settled labelled window since the last upload. Async. Returns windows sent. */
    public synchronized int upload() throws IOException {
        String e = endpoint();
        if (!shareEnabled() || e.isEmpty() || !safeEndpoint(e)) return 0;
        long settled = System.currentTimeMillis() - (long) (Math.max(1, cfg().num("ml.network.settle-hours", 26)) * 3600000L);
        if (settled <= cursor) return 0;
        int windowTicks = 40;
        dev.wasabi.detection.Check check = plugin.getDetection().getCheck("CombatModel");
        if (check != null) windowTicks = Math.max(20, Math.min(200, check.getSettings().getInt("window-ticks", 40)));
        List<CombatData.Label> labels = data.labelSnapshot();
        int sent = 0;
        for (int batch = 0; batch < 10; batch++) {
            long[] last = new long[1];
            List<NetworkProtocol.Sample> samples = data.shareable(labels, cursor, settled, NetworkProtocol.MAX_SAMPLES, secret, last);
            if (samples.isEmpty()) {
                cursor = settled; // nothing labelled in between: no need to read it again
                break;
            }
            NetworkProtocol.Upload u = new NetworkProtocol.Upload();
            u.install = install;
            u.plugin = plugin.getDescription().getVersion();
            u.schema = NetworkProtocol.schema();
            u.windowTicks = windowTicks;
            u.samples.addAll(samples);
            post(e + "/v1/upload", NetworkProtocol.gzip(NetworkProtocol.encode(u)));
            sent += samples.size();
            cursor = last[0];
            if (samples.size() < NetworkProtocol.MAX_SAMPLES) {
                cursor = settled;
                break;
            }
        }
        lastUpload = System.currentTimeMillis();
        lastUploadCount = sent;
        totalShared += sent;
        save();
        if (sent > 0) plugin.getLog().info("Wasabi network: shared " + sent + " anonymous labelled fight windows");
        return sent;
    }

    private void post(String url, byte[] body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Content-Encoding", "gzip");
            c.setRequestProperty("User-Agent", "Wasabi/" + plugin.getDescription().getVersion());
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("collector answered " + code + ": " + errorBody(c));
            try (InputStream in = c.getInputStream()) {
                NetworkProtocol.readLimited(in, 64 * 1024);
            }
        } finally {
            c.disconnect();
        }
    }

    private static String errorBody(HttpURLConnection c) {
        try (InputStream in = c.getErrorStream()) {
            if (in == null) return "(no details)";
            return Text.sanitize(new String(NetworkProtocol.readLimited(in, 2048), StandardCharsets.UTF_8)).trim();
        } catch (IOException e) {
            return "(details unreadable: " + e.getMessage() + ")";
        }
    }

    private void downloadSafely() {
        try {
            download();
        } catch (IOException | RuntimeException e) {
            lastError = e.getMessage();
            plugin.getLog().warn("Wasabi network model download failed (will retry): " + e.getMessage());
        }
    }

    /** Fetches the network model if it changed, verifies and installs it. Async. */
    public synchronized boolean download() throws IOException {
        String e = endpoint();
        if (!downloadEnabled() || e.isEmpty() || !safeEndpoint(e) || publicKey().isEmpty()) return false;
        HttpURLConnection c = (HttpURLConnection) new URL(e + "/v1/model?schema=" + NetworkProtocol.schema()).openConnection();
        String body;
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "Wasabi/" + plugin.getDescription().getVersion());
            int code = c.getResponseCode();
            if (code == 404) return false; // no model for this feature set yet
            if (code != 200) throw new IOException("collector answered " + code + ": " + errorBody(c));
            try (InputStream in = c.getInputStream()) {
                body = new String(NetworkProtocol.readLimited(in, 32 * 1024 * 1024), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
        lastDownload = System.currentTimeMillis();
        GradientBoosting m = verify(body);
        String version = m.meta.get("network-version");
        if (version != null && version.equals(modelVersion)) return false;
        java.nio.file.Files.write(modelFile.toPath(), body.getBytes(StandardCharsets.UTF_8));
        install(m);
        plugin.getLog().info("Wasabi network model " + version + " installed (" + m.meta.getOrDefault("servers", "?") + " servers, "
                + m.meta.getOrDefault("players", "?") + " cheating/legit players)");
        return true;
    }

    private GradientBoosting verify(String signed) throws IOException {
        PublicKey key;
        try {
            key = NetworkProtocol.publicKey(publicKey());
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IOException("ml.network.public-key is not a valid key: " + ex.getMessage(), ex);
        }
        GradientBoosting m = GradientBoosting.fromText(NetworkProtocol.verifyModel(signed, key));
        if (m.featureCount() != CombatFeatures.SIZE || !NetworkProtocol.schema().equals(m.meta.get("schema"))) {
            throw new IOException("network model was made for another Wasabi version");
        }
        return m;
    }

    private void loadCachedModel() {
        if (publicKey().isEmpty()) return;
        try {
            install(verify(new String(java.nio.file.Files.readAllBytes(modelFile.toPath()), StandardCharsets.UTF_8)));
        } catch (IOException e) {
            plugin.getLog().warn("Ignoring ml/network-model.txt: " + e.getMessage());
        }
    }

    private void install(GradientBoosting m) {
        modelVersion = m.meta.get("network-version");
        data.setNetworkModel(m);
    }

    /** Main thread: writes ml.network.share to config.yml. */
    public void setShare(boolean on) throws IOException {
        cfg().setAndSave("ml.network.share", on);
    }

    public List<String> status() {
        List<String> l = new ArrayList<String>();
        String e = endpoint();
        l.add(Style.row("Collector", e.isEmpty() ? "{m}none configured" : "{v}" + e + (safeEndpoint(e) ? "" : " {b}(refused: not https)")));
        l.add(Style.row("Sharing", shareEnabled() ? "{g}on {m}(opt out: /wasabi ml share off)" : "{b}off {m}(opted out)"));
        l.add(Style.row("Shared", "{v}" + totalShared + " {m}windows in total" + (lastUpload > 0 ? ", last " + lastUploadCount + " at "
                + dev.wasabi.util.TimeUtil.formatDate(lastUpload, "yyyy-MM-dd HH:mm") : "")));
        l.add(Style.row("Network model", modelVersion == null ? "{m}none" + (publicKey().isEmpty() ? " (no public key configured)" : "")
                : "{v}" + modelVersion + (data.usingNetworkModel() ? " {g}(in use)" : " {m}(this server's own model is in use)")));
        if (lastError != null) l.add(Style.row("Last error", "{b}" + Text.sanitize(lastError)));
        return l;
    }
}
