package dev.wasabi.detection;

/**
 * A simple leaky bucket used by checks to require repeated evidence before flagging.
 * Not thread-safe: use from the PlayerData lock (packet checks) or the main thread only.
 */
public final class Buffer {
    private double value;

    /** Adds {@code amount}, capped at {@code max}; returns the new value. */
    public double add(double amount, double max) {
        value = Math.min(max, value + amount);
        return value;
    }

    public double decay(double amount) {
        value = Math.max(0, value - amount);
        return value;
    }

    public double get() {
        return value;
    }

    public void set(double v) {
        value = v;
    }

    public void reset() {
        value = 0;
    }
}
