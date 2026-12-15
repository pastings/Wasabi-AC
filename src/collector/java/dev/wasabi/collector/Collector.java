package dev.wasabi.collector;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wasabi.ml.network.Json;
import dev.wasabi.ml.network.NetworkProtocol;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The Wasabi network collector: receives anonymous labelled fight windows from Wasabi servers, trains one model on
 * all of them, and publishes it signed. Pure Java 8, no dependencies (WasabiCollector.jar).
 *
 * <pre>
 *   java -jar WasabiCollector.jar keygen &lt;dir&gt;   create the signing key; prints the public key for ml.network.public-key
 *   java -jar WasabiCollector.jar serve  &lt;dir&gt;   run the collector (settings in &lt;dir&gt;/collector.properties)
 *   java -jar WasabiCollector.jar train  &lt;dir&gt;   train once now and write &lt;dir&gt;/report.md
 * </pre>
 *
 * Privacy: IP addresses are used in memory for rate limiting only and are never written anywhere. Stored rows hold
 * exactly what the protocol carries (see {@link NetworkProtocol}).
 */
public final class Collector {

    private final File dir;
    private final Properties props = new Properties();
    private final Map<String, int[]> perInstall = new HashMap<String, int[]>(); // install -> {uploads today, samples today}
    private final Map<String, long[]> perAddress = new HashMap<String, long[]>(); // ip -> {window start, requests}
    private LocalDate day = LocalDate.now();

    private Collector(File dir) throws IOException {
        this.dir = dir;
        File pf = new File(dir, "collector.properties");
        if (!pf.exists()) {
            String defaults = "# Wasabi collector settings\n"
                    + "bind=0.0.0.0\nport=8766\n"
                    + "# hours between training runs\ntrain-hours=24\n"
                    + "# no server may contribute more than this share of the training weight\nserver-cap=0.2\n"
                    + "# servers needed before a model is published\nmin-servers=3\n"
                    + "# real labelled players per class needed before a model is published\nmin-players=20\n"
                    + "# weight of simulated fights next to real ones (they anchor known cheat families)\nsim-weight=0.3\n"
                    + "# most legit real players (share) the published rule may flag in evaluation\nmax-legit-flag-rate=0.005\n"
                    + "# per server per day\nmax-uploads-per-day=48\nmax-samples-per-day=60000\n"
                    + "# requests per IP per hour (kept in memory only)\nmax-requests-per-hour=120\n";
            Files.write(pf.toPath(), defaults.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStreamReader in = new InputStreamReader(new FileInputStream(pf), StandardCharsets.UTF_8)) {
            props.load(in);
        }
    }

    int intProp(String k, int def) {
        try {
            return Integer.parseInt(props.getProperty(k, Integer.toString(def)).trim());
        } catch (NumberFormatException e) {
            System.err.println("collector.properties: " + k + " is not a number; using " + def);
            return def;
        }
    }

    double numProp(String k, double def) {
        try {
            return Double.parseDouble(props.getProperty(k, Double.toString(def)).trim());
        } catch (NumberFormatException e) {
            System.err.println("collector.properties: " + k + " is not a number; using " + def);
            return def;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("Usage: java -jar WasabiCollector.jar <keygen|serve|train> <dir>");
            System.exit(2);
        }
        File dir = new File(args[1]);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        switch (args[0]) {
            case "keygen":
                keygen(dir);
                break;
            case "serve":
                new Collector(dir).serve();
                break;
            case "train":
                new CollectorTrainer(new Collector(dir), dir).run();
                break;
            default:
                System.out.println("Unknown command " + args[0]);
                System.exit(2);
        }
    }

    private static void keygen(File dir) throws Exception {
        File keys = new File(dir, "keys");
        File priv = new File(keys, "private.key");
        if (priv.exists()) {
            System.out.println("keys/private.key already exists; refusing to overwrite it (plugins trust its public key).");
            System.exit(1);
        }
        if (!keys.isDirectory() && !keys.mkdirs()) throw new IOException("cannot create " + keys);
        KeyPair kp = NetworkProtocol.generateKeys();
        Files.write(priv.toPath(), NetworkProtocol.encodeKey(kp.getPrivate()).getBytes(StandardCharsets.US_ASCII));
        Files.write(new File(keys, "public.key").toPath(), NetworkProtocol.encodeKey(kp.getPublic()).getBytes(StandardCharsets.US_ASCII));
        if (!priv.setReadable(false, false) || !priv.setReadable(true, true)) {
            System.out.println("Note: could not restrict keys/private.key to this user; do it by hand.");
        }
        System.out.println("Signing key written to " + priv + ". Keep it secret and backed up.");
        System.out.println("Public key (put it in NetworkClient.DEFAULT_PUBLIC_KEY or a server's ml.network.public-key):");
        System.out.println(NetworkProtocol.encodeKey(kp.getPublic()));
    }

    private void serve() throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress(props.getProperty("bind", "0.0.0.0"), intProp("port", 8766)), 64);
        http.createContext("/", this::handle);
        http.setExecutor(Executors.newFixedThreadPool(4));
        http.start();
        System.out.println("Wasabi collector listening on " + http.getAddress() + " (schema " + NetworkProtocol.schema() + ")");
        ScheduledExecutorService trainer = Executors.newSingleThreadScheduledExecutor();
        long hours = Math.max(1, intProp("train-hours", 24));
        trainer.scheduleWithFixedDelay(() -> {
            try {
                new CollectorTrainer(this, dir).run();
            } catch (Throwable e) { // a failed run must not stop later runs (the executor would drop the task)
                System.err.println("Training run failed:");
                e.printStackTrace();
            }
        }, 1, hours * 60, TimeUnit.MINUTES);
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath(), method = ex.getRequestMethod();
            if (!allowAddress(ex.getRemoteAddress().getAddress().getHostAddress())) {
                send(ex, 429, "text/plain", "too many requests");
            } else if (path.equals("/v1/upload") && method.equals("POST")) {
                upload(ex);
            } else if (path.equals("/v1/model") && method.equals("GET")) {
                model(ex);
            } else if (path.equals("/v1/stats") && method.equals("GET")) {
                File f = new File(dir, "public/stats.json");
                send(ex, 200, "application/json", f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "{}");
            } else if (path.equals("/") && method.equals("GET")) {
                send(ex, 200, "text/plain; charset=utf-8", "Wasabi anticheat network collector.\n\nWasabi servers share anonymous, labelled fight "
                        + "windows here (feature numbers, the label and a per-server pseudonym; no names, UUIDs, IPs, chat, positions or times) "
                        + "and download the model trained on all of them. Server owners opt out with ml.network.share: false.\n");
            } else {
                send(ex, 404, "text/plain", "not found");
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Request failed: " + e);
            send(ex, 500, "text/plain", "internal error");
        } finally {
            ex.close();
        }
    }

    private synchronized boolean allowAddress(String ip) {
        long now = System.currentTimeMillis();
        long[] w = perAddress.get(ip);
        if (w == null || now - w[0] > 3600000L) perAddress.put(ip, w = new long[]{now, 0});
        if (perAddress.size() > 100000) perAddress.clear(); // memory bound; the limit is a courtesy, not a guarantee
        return ++w[1] <= intProp("max-requests-per-hour", 120);
    }

    private void upload(HttpExchange ex) throws IOException {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = NetworkProtocol.readLimited(in, NetworkProtocol.MAX_COMPRESSED);
        } catch (IOException e) {
            send(ex, 413, "text/plain", "upload too large");
            return;
        }
        NetworkProtocol.Upload u;
        try {
            String json = "gzip".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Content-Encoding"))
                    ? NetworkProtocol.gunzip(body, NetworkProtocol.MAX_UNCOMPRESSED) : new String(body, StandardCharsets.UTF_8);
            u = NetworkProtocol.decode(json);
        } catch (IOException e) {
            send(ex, 400, "text/plain", "rejected: " + e.getMessage());
            return;
        }
        synchronized (this) {
            if (!LocalDate.now().equals(day)) {
                perInstall.clear();
                day = LocalDate.now();
            }
            int[] c = perInstall.get(u.install);
            if (c == null) perInstall.put(u.install, c = new int[2]);
            if (c[0] + 1 > intProp("max-uploads-per-day", 48) || c[1] + u.samples.size() > intProp("max-samples-per-day", 60000)) {
                send(ex, 429, "text/plain", "daily limit for this server reached");
                return;
            }
            c[0]++;
            c[1] += u.samples.size();
            store(u);
        }
        send(ex, 200, "application/json", "{\"accepted\":" + u.samples.size() + "}");
    }

    /** Appends rows: label,source,pseudonym,features... to data/&lt;install&gt;.csv (one file per server). */
    private void store(NetworkProtocol.Upload u) throws IOException {
        File data = new File(dir, "data");
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("cannot create " + data);
        File f = new File(data, u.install + ".csv");
        boolean fresh = !f.exists();
        try (Writer w = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            if (fresh) w.write("# schema " + NetworkProtocol.schema() + " windowTicks " + u.windowTicks + "\n");
            for (NetworkProtocol.Sample s : u.samples) {
                StringBuilder b = new StringBuilder();
                b.append(s.label).append(',').append(s.source).append(',').append(s.player);
                for (double v : s.x) b.append(',').append(String.format(Locale.ROOT, "%.4g", v));
                w.write(b.append('\n').toString());
            }
        }
    }

    private void model(HttpExchange ex) throws IOException {
        String q = ex.getRequestURI().getQuery();
        if (q != null && q.startsWith("schema=") && !q.substring(7).equals(NetworkProtocol.schema())) {
            send(ex, 404, "text/plain", "no model for that Wasabi version");
            return;
        }
        File f = new File(dir, "public/model.signed");
        if (!f.exists()) {
            send(ex, 404, "text/plain", "no model published yet");
            return;
        }
        send(ex, 200, "text/plain; charset=utf-8", new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }

    static String json(String s) {
        return Json.quote(s);
    }
}
