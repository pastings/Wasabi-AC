package dev.wasabi.storage;

import dev.wasabi.logging.WasabiLogger;
import dev.wasabi.storage.Records.FlagRecord;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Runs every storage operation on one dedicated worker thread, so the main thread and Netty threads never block
 * on disk or database I/O. Critical writes (bans, unbans, freeze state) that fail are retried and reported loudly;
 * enforcement itself always uses the in-memory caches, so a failing database never disables bans.
 */
public final class StorageManager {

    /** A unit of storage work. */
    public interface Task {
        void run(Storage storage) throws Exception;
    }

    private static final class Pending {
        final String description;
        final Task task;
        int attempts;

        Pending(String description, Task task) {
            this.description = description;
            this.task = task;
        }
    }

    private final Plugin plugin;
    private final WasabiLogger logger;
    private final Storage storage;
    private final ExecutorService executor;
    private final ConcurrentLinkedQueue<FlagRecord> flagQueue = new ConcurrentLinkedQueue<FlagRecord>();
    private final ConcurrentLinkedDeque<Pending> retry = new ConcurrentLinkedDeque<Pending>();
    private volatile boolean healthy = true;
    private volatile Consumer<String> failureNotifier;

    public StorageManager(Plugin plugin, WasabiLogger logger, Storage storage) {
        this.plugin = plugin;
        this.logger = logger;
        this.storage = storage;
        this.executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "Wasabi-Storage");
                t.setDaemon(true);
                return t;
            }
        });
    }

    public Storage getStorage() {
        return storage;
    }

    public boolean isHealthy() {
        return healthy;
    }

    /** Called (on the storage thread) with a human readable message whenever a critical write fails. */
    public void setFailureNotifier(Consumer<String> notifier) {
        this.failureNotifier = notifier;
    }

    /** Initialises the backend synchronously (startup only). */
    public void init() throws Exception {
        Future<?> f = executor.submit(new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                storage.init();
                return null;
            }
        });
        try {
            f.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    /** Runs a query synchronously with a timeout. Only for plugin startup. */
    public <T> T callBlocking(Callable<T> c, long timeoutSeconds) throws Exception {
        try {
            return executor.submit(c).get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    /** Fire-and-forget write. Critical writes are retried until they succeed. */
    public void write(final String description, final Task task, final boolean critical) {
        submit(new Pending(description, task), critical);
    }

    private void submit(final Pending p, final boolean critical) {
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        p.task.run(storage);
                        healthy = true;
                    } catch (Exception e) {
                        healthy = false;
                        p.attempts++;
                        logger.error("Storage write failed: " + p.description + " (attempt " + p.attempts + ")", e);
                        if (critical) {
                            retry.add(p);
                            Consumer<String> n = failureNotifier;
                            if (n != null) n.accept("Storage write failed (" + p.description + "); it is kept in memory and will be retried.");
                        }
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            logger.error("Storage executor rejected task (shutting down?): " + p.description, e);
        }
    }

    /** Asynchronous query; the callback runs on the main server thread. */
    public <T> void query(final String description, final Callable<T> query, final Consumer<T> mainThreadCallback) {
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    final T result;
                    try {
                        result = query.call();
                        healthy = true;
                    } catch (Exception e) {
                        healthy = false;
                        logger.error("Storage query failed: " + description, e);
                        return;
                    }
                    if (!plugin.isEnabled()) return;
                    plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
                        @Override
                        public void run() {
                            mainThreadCallback.accept(result);
                        }
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            logger.error("Storage executor rejected query: " + description, e);
        }
    }

    public void queueFlag(FlagRecord r) {
        flagQueue.add(r);
    }

    /** Periodic flush of buffered flags and retry of failed critical writes. */
    public void flush() {
        final List<FlagRecord> batch = new ArrayList<FlagRecord>();
        FlagRecord r;
        while ((r = flagQueue.poll()) != null) batch.add(r);
        if (!batch.isEmpty()) {
            write("flag batch (" + batch.size() + ")", new Task() {
                @Override
                public void run(Storage s) throws Exception {
                    s.insertFlags(batch);
                }
            }, false);
        }
        int n = retry.size();
        for (int i = 0; i < n; i++) {
            Pending p = retry.poll();
            if (p == null) break;
            submit(p, true);
        }
    }

    /** Flushes everything and stops the worker, waiting up to 10 seconds. */
    public void shutdown() {
        flush();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                logger.warn("[Wasabi] Storage did not finish within 10s; some pending writes may be lost.");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!retry.isEmpty()) {
            logger.warn("[Wasabi] " + retry.size() + " critical storage writes could not be completed before shutdown.");
        }
        try {
            storage.close();
        } catch (RuntimeException e) {
            logger.error("Failed to close storage", e);
        }
    }
}
