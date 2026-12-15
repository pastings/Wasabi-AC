package dev.wasabi.util;

import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Measures server TPS from the real interval between main-thread ticks and remembers recent lag spikes.
 * Values are published through volatile fields so packet threads can read them safely.
 */
public final class TpsMonitor implements Runnable {

    private static final int SAMPLES = 100;
    private final long[] intervals = new long[SAMPLES];
    private int index;
    private int filled;
    private long lastTick;
    private volatile double tps = 20.0;
    private volatile double shortTps = 20.0;
    private volatile long lastLagSpike;
    private volatile long lastTickTime = System.currentTimeMillis();
    private volatile int tickCounter;
    private BukkitTask task;

    public void start(Plugin plugin) {
        lastTick = System.nanoTime();
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this, 1L, 1L);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    @Override
    public void run() {
        long now = System.nanoTime();
        long interval = now - lastTick;
        lastTick = now;
        lastTickTime = System.currentTimeMillis();
        tickCounter++;
        if (interval > 150_000_000L) lastLagSpike = lastTickTime; // a single tick longer than 150 ms
        intervals[index] = interval;
        index = (index + 1) % SAMPLES;
        if (filled < SAMPLES) filled++;
        long sum = 0, shortSum = 0;
        int shortN = Math.min(20, filled);
        for (int i = 0; i < filled; i++) {
            long v = intervals[(index - 1 - i + SAMPLES) % SAMPLES];
            sum += v;
            if (i < shortN) shortSum += v;
        }
        tps = Math.min(20.0, 1e9 / (sum / (double) filled));
        shortTps = Math.min(20.0, 1e9 / (shortSum / (double) shortN));
    }

    /** Average TPS over the last 5 seconds. */
    public double getTps() {
        return tps;
    }

    /** Average TPS over the last second. */
    public double getShortTps() {
        return shortTps;
    }

    public boolean recentlyLagged(long withinMs) {
        return System.currentTimeMillis() - lastLagSpike < withinMs;
    }

    /** True if the main thread has not ticked for longer than the given time (server freeze). */
    public boolean isFrozen(long ms) {
        return System.currentTimeMillis() - lastTickTime > ms;
    }

    public int getTick() {
        return tickCounter;
    }
}
