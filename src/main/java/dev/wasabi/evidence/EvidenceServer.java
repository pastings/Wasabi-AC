package dev.wasabi.evidence;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wasabi.Wasabi;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional read-only web server for Evidence Files (the JDK's built-in HTTP server, no libraries). Serves exactly
 * GET /e/&lt;id&gt; for ids in the index format and nothing else: no listing, no other files, no uploads. Ids are
 * random, so a link is only known to whoever it was given to.
 */
final class EvidenceServer {

    private final Wasabi plugin;
    private final File dir;
    private HttpServer http;
    private ExecutorService pool;

    EvidenceServer(Wasabi plugin, File dir) {
        this.plugin = plugin;
        this.dir = dir;
    }

    void start(String bind, int port) {
        try {
            http = HttpServer.create(new InetSocketAddress(bind, port), 16);
            pool = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "Wasabi-Evidence-Web");
                t.setDaemon(true);
                return t;
            });
            http.setExecutor(pool);
            http.createContext("/", this::handle);
            http.start();
            plugin.getLog().info("Evidence links served on " + bind + ":" + port);
        } catch (IOException | RuntimeException e) {
            plugin.getLog().error("Could not start the evidence web server on " + bind + ":" + port
                    + " (port in use or not allowed?); evidence files are still written to disk", e);
            http = null;
            if (pool != null) pool.shutdownNow();
        }
    }

    boolean running() {
        return http != null;
    }

    void stop() {
        if (http != null) http.stop(0);
        if (pool != null) pool.shutdownNow();
        http = null;
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (!"GET".equals(ex.getRequestMethod()) && !"HEAD".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain", "Method not allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String id = path.startsWith("/e/") ? path.substring(3) : null;
            File f = id != null && EvidenceManager.validId(id) ? new File(dir, id + ".html") : null;
            if (f == null || !f.isFile()) {
                send(ex, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            ex.getResponseHeaders().set("X-Robots-Tag", "noindex");
            send(ex, 200, "text/html; charset=utf-8", Files.readAllBytes(f.toPath()));
        } catch (IOException | RuntimeException e) {
            plugin.getLog().error("Serving an evidence file", e);
            send(ex, 500, "text/plain", "Error".getBytes(StandardCharsets.UTF_8));
        } finally {
            ex.close();
        }
    }

    private static void send(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        boolean head = "HEAD".equals(ex.getRequestMethod());
        ex.sendResponseHeaders(code, head ? -1 : body.length);
        if (!head) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }
}
