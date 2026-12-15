package dev.wasabi.webhook;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Flag;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import dev.wasabi.violation.ViolationRecord;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Discord webhook delivery. Messages are built on the calling (main) thread from immutable values and sent from a
 * dedicated daemon thread, honouring a minimum interval and Discord's 429 retry-after. The queue is bounded: when it
 * is full new messages are dropped and counted rather than blocking the server.
 *
 * <p>By default no UUIDs, coordinates, IP addresses or client brands are sent; each must be enabled explicitly.</p>
 */
public final class WebhookManager {

    private final Wasabi plugin;
    private final BlockingQueue<String> queue = new ArrayBlockingQueue<String>(200);
    private final Map<String, Long> flagCooldown = new HashMap<String, Long>();
    private volatile Thread thread;
    private volatile boolean running;
    private volatile long dropped;
    private volatile long lastErrorHook;

    public WebhookManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (thread != null) return;
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "Wasabi-Webhooks");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public long getDropped() {
        return dropped;
    }

    private boolean enabled(String event) {
        WasabiConfig c = plugin.getConfiguration();
        if (!c.bool("webhooks.enabled", false)) return false;
        String url = c.str("webhooks.url", "");
        if (url == null || !url.startsWith("https://")) return false;
        return c.bool("webhooks.events." + event, false);
    }

    public void onFlag(Flag f, ViolationRecord rec) {
        if (!enabled("flags")) return;
        WasabiConfig c = plugin.getConfiguration();
        if (rec.vl < c.num("webhooks.flag-min-vl", 20)) return;
        String key = f.data.getUuid() + ":" + f.check.getName();
        long now = System.currentTimeMillis();
        Long last = flagCooldown.get(key);
        if (last != null && now - last < c.lng("webhooks.flag-cooldown-ms", 30000)) return;
        flagCooldown.put(key, now);
        if (flagCooldown.size() > 2000) flagCooldown.clear();

        StringBuilder desc = new StringBuilder();
        desc.append("**Player:** ").append(f.data.getName()).append('\n');
        if (c.bool("webhooks.include-uuid", false)) desc.append("**UUID:** ").append(f.data.getUuid()).append('\n');
        desc.append("**Check:** ").append(f.check.getName()).append(" (").append(f.check.getCategory().getDisplay()).append(")\n");
        desc.append("**VL:** ").append(Text.fmt(rec.vl)).append('\n');
        desc.append("**Ping:** ").append(f.ping).append("ms  **TPS:** ").append(Text.fmt(f.tps)).append('\n');
        if (c.bool("webhooks.include-coordinates", false)) {
            desc.append("**Location:** ").append(f.world).append(' ').append(Text.fmt(f.x)).append(' ')
                    .append(Text.fmt(f.y)).append(' ').append(Text.fmt(f.z)).append('\n');
        }
        if (c.bool("webhooks.include-details", true)) desc.append("**Details:** ").append(f.info).append('\n');
        if (!f.reliable) desc.append("*Unreliable conditions: ").append(f.unreliableReason).append("*\n");
        enqueue("Wasabi flag", desc.toString(), 0xE6A23C);
    }

    public void onBan(BanRecord b, boolean automatic) {
        if (!enabled("bans")) return;
        StringBuilder desc = new StringBuilder();
        desc.append("**Player:** ").append(b.getName()).append('\n');
        if (plugin.getConfiguration().bool("webhooks.include-uuid", false)) desc.append("**UUID:** ").append(b.getUuid()).append('\n');
        desc.append("**Reason:** ").append(b.getReason()).append('\n');
        desc.append("**Duration:** ").append(b.isPermanent() ? "Permanent" : TimeUtil.formatDuration(b.getDurationMs())).append('\n');
        desc.append("**Issued by:** ").append(plugin.getBans().issuer()).append('\n');
        desc.append("**Ban ID:** #").append(b.getId());
        enqueue("Player banned", desc.toString(), 0xD9534F);
    }

    public void onUnban(BanRecord b, String staff) {
        if (!enabled("unbans")) return;
        enqueue("Player unbanned", "**Player:** " + b.getName() + "\n**Issued by:** " + plugin.getBans().issuer() + "\n**Ban ID:** #" + b.getId(), 0x5CB85C);
    }

    public void onKick(String name, String reason, String staff, boolean automatic) {
        if (!enabled("kicks")) return;
        enqueue("Player kicked", "**Player:** " + name + "\n**Reason:** " + reason + "\n**Issued by:** " + plugin.getBans().issuer(), 0xF0AD4E);
    }

    public void onReport(int id, String target, String reporter, String reason, int stacked, String evidence) {
        if (!enabled("reports")) return;
        enqueue("Report #" + id, "**Reported:** " + target + "\n**Reporter:** " + reporter + "\n**Reason:** " + reason
                + (stacked > 1 ? "\n**Open reports on this player:** " + stacked : "")
                + "\n**Wasabi:** " + evidence, 0x3C9A3C);
    }

    public void onStaffAction(String staff, String action, String target, String details) {
        if (!enabled("staff-actions")) return;
        enqueue("Staff action", "**Issued by:** " + plugin.getBans().issuer() + "\n**Action:** " + action + "\n**Target:** " + target
                + (details == null || details.isEmpty() ? "" : "\n**Details:** " + details), 0x5BC0DE);
    }

    /** Thread-safe: may be called from any thread via the logger's error hook. */
    public void onError(String context, Throwable t) {
        if (!enabled("errors")) return;
        long now = System.currentTimeMillis();
        if (now - lastErrorHook < 60000) return;
        lastErrorHook = now;
        enqueue("Wasabi internal error", "**Context:** " + context + "\n**Error:** " + t.getClass().getName()
                + (t.getMessage() == null ? "" : ": " + t.getMessage()), 0x777777);
    }

    private void enqueue(String title, String description, int color) {
        WasabiConfig c = plugin.getConfiguration();
        String desc = Text.strip(description);
        if (desc.length() > 3900) desc = desc.substring(0, 3900) + "...";
        StringBuilder json = new StringBuilder(256);
        json.append("{\"username\":\"").append(Text.json(c.str("webhooks.username", "Wasabi"))).append('"');
        String avatar = c.str("webhooks.avatar-url", "");
        if (avatar != null && avatar.startsWith("https://")) json.append(",\"avatar_url\":\"").append(Text.json(avatar)).append('"');
        json.append(",\"allowed_mentions\":{\"parse\":[]}");
        json.append(",\"embeds\":[{\"title\":\"").append(Text.json(title)).append("\",\"description\":\"")
                .append(Text.json(desc)).append("\",\"color\":").append(color)
                .append(",\"footer\":{\"text\":\"").append(Text.json(c.str("webhooks.server-name", "Wasabi Anticheat"))).append("\"}")
                .append(",\"timestamp\":\"").append(isoNow()).append("\"}]}");
        if (!queue.offer(json.toString())) dropped++;
    }

    private static String isoNow() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date());
    }

    private void loop() {
        long nextAllowed = 0;
        while (running) {
            String payload;
            try {
                payload = queue.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (payload == null) continue;
            long wait = nextAllowed - System.currentTimeMillis();
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    return;
                }
            }
            long interval = 60000L / Math.max(1, Math.min(120, plugin.getConfiguration().integer("webhooks.rate-limit-per-minute", 20)));
            int attempts = 0;
            while (running && attempts < 3) {
                attempts++;
                long retryAfter;
                try {
                    retryAfter = send(payload);
                } catch (IOException e) {
                    // Do not route through the logger's error hook: that would recurse into webhooks.
                    plugin.getLog().warn("Webhook delivery failed (attempt " + attempts + "): " + e.getMessage());
                    retryAfter = 5000;
                }
                if (retryAfter <= 0) break;
                try {
                    Thread.sleep(Math.min(60000, retryAfter));
                } catch (InterruptedException e) {
                    return;
                }
            }
            nextAllowed = System.currentTimeMillis() + interval;
        }
    }

    /** @return 0 on success or permanent failure, otherwise milliseconds to wait before retrying. */
    private long send(String payload) throws IOException {
        String url = plugin.getConfiguration().str("webhooks.url", "");
        if (url == null || !url.startsWith("https://")) return 0;
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        try {
            con.setConnectTimeout(5000);
            con.setReadTimeout(8000);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            con.setRequestProperty("User-Agent", "Wasabi-Anticheat");
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            OutputStream out = con.getOutputStream();
            try {
                out.write(body);
            } finally {
                out.close();
            }
            int code = con.getResponseCode();
            if (code == 429) {
                String header = con.getHeaderField("Retry-After");
                long ms = 2000;
                if (header != null) {
                    try {
                        ms = (long) (Double.parseDouble(header.trim()) * 1000);
                    } catch (NumberFormatException ignored) {
                        // header was not numeric: fall back to the 2s default
                    }
                }
                return Math.max(500, ms);
            }
            if (code >= 500) return 5000;
            if (code >= 400) {
                plugin.getLog().warn("Webhook rejected with HTTP " + code + " (check webhooks.url); message dropped");
                return 0;
            }
            InputStream in = con.getInputStream();
            try {
                byte[] buf = new byte[512];
                while (in.read(buf) != -1) {
                    // drain so the connection can be reused
                }
            } finally {
                in.close();
            }
            return 0;
        } finally {
            con.disconnect();
        }
    }
}
