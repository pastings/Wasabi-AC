package dev.wasabi.logging;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Asynchronous file logger with separate channels (flags, punishments, staff, errors, config).
 * Writing happens on a dedicated daemon thread, never on the main or Netty threads.
 * Files rotate when they exceed the configured size.
 */
public final class WasabiLogger {

    public enum Channel {
        FLAGS("flags.log"), PUNISHMENTS("punishments.log"), STAFF("staff.log"), ERRORS("errors.log"), CONFIG("config.log");
        final String file;

        Channel(String file) {
            this.file = file;
        }
    }

    private static final class Entry {
        final Channel channel;
        final String line;

        Entry(Channel channel, String line) {
            this.channel = channel;
            this.line = line;
        }
    }

    private static final Entry POISON = new Entry(null, null);

    private final Logger console;
    private final File dir;
    private final BlockingQueue<Entry> queue = new LinkedBlockingQueue<Entry>(50_000);
    private final Map<Channel, BufferedWriter> writers = new EnumMap<Channel, BufferedWriter>(Channel.class);
    private final Map<Channel, Boolean> enabled = new EnumMap<Channel, Boolean>(Channel.class);
    private volatile long maxBytes = 10L * 1024 * 1024;
    private volatile ErrorHook errorHook;
    private Thread thread;
    private volatile long droppedEntries;
    private long lastErrorConsole;

    /** Optional hook invoked (on the calling thread) when an error is logged, e.g. for webhooks. */
    public interface ErrorHook {
        void onError(String context, Throwable t);
    }

    public WasabiLogger(Logger console, File dataFolder) {
        this.console = console;
        this.dir = new File(dataFolder, "logs");
        for (Channel c : Channel.values()) enabled.put(c, Boolean.TRUE);
    }

    public void start() {
        if (!dir.exists() && !dir.mkdirs()) {
            console.warning("[Wasabi] Could not create log directory " + dir.getAbsolutePath());
        }
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "Wasabi-Logger");
        thread.setDaemon(true);
        thread.start();
    }

    public void configure(boolean flags, boolean punishments, boolean staff, boolean errors, boolean config, long maxFileMb) {
        enabled.put(Channel.FLAGS, flags);
        enabled.put(Channel.PUNISHMENTS, punishments);
        enabled.put(Channel.STAFF, staff);
        enabled.put(Channel.ERRORS, errors);
        enabled.put(Channel.CONFIG, config);
        maxBytes = Math.max(1, maxFileMb) * 1024L * 1024L;
    }

    public void setErrorHook(ErrorHook hook) {
        this.errorHook = hook;
    }

    public void stop() {
        if (thread == null) return;
        queue.offer(POISON);
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        thread = null;
    }

    public void log(Channel channel, String message) {
        if (!Boolean.TRUE.equals(enabled.get(channel))) return;
        String line = "[" + timestamp() + "] " + message;
        if (!queue.offer(new Entry(channel, line))) droppedEntries++;
    }

    public void flag(String message) {
        log(Channel.FLAGS, message);
    }

    public void punishment(String message) {
        log(Channel.PUNISHMENTS, message);
    }

    public void staff(String message) {
        log(Channel.STAFF, message);
    }

    /** A configuration problem: console warning plus logs/config.log. */
    public void config(String message) {
        console.warning("[Config] " + message);
        log(Channel.CONFIG, message);
    }

    /** A configuration event that is not a problem: console info plus logs/config.log. */
    public void configInfo(String message) {
        console.info("[Config] " + message);
        log(Channel.CONFIG, message);
    }

    public void info(String message) {
        console.info(message);
    }

    public void warn(String message) {
        console.warning(message);
        log(Channel.ERRORS, "WARN " + message);
    }

    /**
     * Logs an error to console (rate limited for repeated packet errors) and errors.log (always, with stack trace).
     * Exceptions are never swallowed silently.
     */
    private final java.util.Map<String, long[]> repeated = new java.util.HashMap<String, long[]>();

    public void error(String context, Throwable t) {
        long now = System.currentTimeMillis();
        boolean printConsole;
        synchronized (this) {
            printConsole = now - lastErrorConsole > 2000;
            if (printConsole) lastErrorConsole = now;
        }
        // Identical errors (same context and exception type) are written with a stack trace at most every 10 s;
        // repeats in between are counted and the count is written with the next full entry.
        String key = context + "|" + (t == null ? "" : t.getClass().getName());
        int suppressed;
        synchronized (this) {
            long[] st = repeated.get(key);
            if (st == null) {
                if (repeated.size() > 500) repeated.clear();
                st = new long[2];
                repeated.put(key, st);
            } else if (now - st[0] < 10000) {
                st[1]++;
                return;
            }
            suppressed = (int) st[1];
            st[0] = now;
            st[1] = 0;
        }
        if (printConsole) console.log(Level.SEVERE, "[Wasabi] " + context + (suppressed > 0 ? " (repeated " + suppressed + "x since last report)" : ""), t);
        StringWriter sw = new StringWriter();
        if (t != null) t.printStackTrace(new PrintWriter(sw));
        log(Channel.ERRORS, "ERROR " + context + (suppressed > 0 ? " [" + suppressed + " identical errors suppressed in the last 10s]" : "")
                + (t != null ? "\n" + sw : ""));
        ErrorHook hook = errorHook;
        if (hook != null) {
            try {
                hook.onError(context, t);
            } catch (Throwable inner) {
                console.log(Level.WARNING, "[Wasabi] Error hook failed", inner);
            }
        }
    }

    public long getDroppedEntries() {
        return droppedEntries;
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date());
    }

    private void loop() {
        try {
            while (true) {
                Entry e = queue.poll(1, TimeUnit.SECONDS);
                if (e == POISON) break;
                if (e != null) {
                    write(e);
                    Entry more;
                    int n = 0;
                    while (n++ < 512 && (more = queue.poll()) != null) {
                        if (more == POISON) {
                            flushAll();
                            closeAll();
                            return;
                        }
                        write(more);
                    }
                }
                flushAll();
            }
            Entry rest;
            while ((rest = queue.poll()) != null) if (rest != POISON) write(rest);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            flushAll();
            closeAll();
        }
    }

    private void write(Entry e) {
        try {
            BufferedWriter w = writer(e.channel);
            w.write(e.line);
            w.newLine();
        } catch (IOException ex) {
            console.log(Level.WARNING, "[Wasabi] Failed to write " + e.channel.file, ex);
        }
    }

    private BufferedWriter writer(Channel c) throws IOException {
        File f = new File(dir, c.file);
        BufferedWriter w = writers.get(c);
        if (w != null && f.length() > maxBytes) {
            w.close();
            writers.remove(c);
            File rotated = new File(dir, c.file + "." + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()));
            if (!f.renameTo(rotated)) console.warning("[Wasabi] Could not rotate log " + f.getName());
            w = null;
        }
        if (w == null) {
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8));
            writers.put(c, w);
        }
        return w;
    }

    private void flushAll() {
        for (BufferedWriter w : writers.values()) {
            try {
                w.flush();
            } catch (IOException ex) {
                console.log(Level.WARNING, "[Wasabi] Failed to flush log", ex);
            }
        }
    }

    private void closeAll() {
        for (BufferedWriter w : writers.values()) {
            try {
                w.close();
            } catch (IOException ex) {
                console.log(Level.WARNING, "[Wasabi] Failed to close log", ex);
            }
        }
        writers.clear();
    }
}
