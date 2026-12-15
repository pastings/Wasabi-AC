package dev.wasabi.player;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Fixed-size ring buffer of recent movement samples (allocation-free), dumped into evidence snapshots.
 * Guarded by the PlayerData lock.
 */
public final class MovementLog {

    /** 30 seconds at 20 movement packets per second (also the replay length). */
    public static final int SIZE = 600;
    private final long[] time = new long[SIZE];
    private final double[] x = new double[SIZE], y = new double[SIZE], z = new double[SIZE], offset = new double[SIZE];
    private final float[] yaw = new float[SIZE], pitch = new float[SIZE];
    private final boolean[] ground = new boolean[SIZE];
    private final byte[] flags = new byte[SIZE];
    /** Per-sample actions for replays: {@link #SWING}, {@link #SNEAK}, {@link #SPRINT}, {@link #ATTACK}. */
    private final byte[] actions = new byte[SIZE];
    public static final int SWING = 1, SNEAK = 2, SPRINT = 4, ATTACK = 8;
    /** Entity id attacked in that sample (-1 for none). */
    private final int[] targets = new int[SIZE];
    private int head, size;

    public void add(long t, double px, double py, double pz, float pyaw, float ppitch, boolean pground, double off,
                    boolean exempt, boolean uncertain) {
        add(t, px, py, pz, pyaw, ppitch, pground, off, exempt, uncertain, 0, -1);
    }

    public void add(long t, double px, double py, double pz, float pyaw, float ppitch, boolean pground, double off,
                    boolean exempt, boolean uncertain, int act, int target) {
        actions[head] = (byte) act;
        targets[head] = target;
        time[head] = t;
        x[head] = px;
        y[head] = py;
        z[head] = pz;
        yaw[head] = pyaw;
        pitch[head] = ppitch;
        ground[head] = pground;
        offset[head] = off;
        flags[head] = (byte) ((exempt ? 1 : 0) | (uncertain ? 2 : 0));
        head = (head + 1) % SIZE;
        if (size < SIZE) size++;
    }

    /** Samples newer than {@code since}, oldest first: {time, x, y, z, yaw, pitch, actions, ground, target} rows. */
    public java.util.List<double[]> snapshot(long since) {
        java.util.List<double[]> out = new java.util.ArrayList<double[]>();
        for (int i = size - 1; i >= 0; i--) {
            int idx = (head - 1 - i + SIZE) % SIZE;
            if (time[idx] < since) continue;
            out.add(new double[]{time[idx], x[idx], y[idx], z[idx], yaw[idx], pitch[idx], actions[idx], ground[idx] ? 1 : 0, targets[idx]});
        }
        return out;
    }

    public void dump(StringBuilder sb) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
        for (int i = size - 1; i >= 0; i--) {
            int idx = (head - 1 - i + SIZE) % SIZE;
            sb.append("  ").append(f.format(new Date(time[idx])))
                    .append(String.format(Locale.ROOT, " %.4f %.4f %.4f yaw=%.2f pitch=%.2f ground=%s offset=%.5f%s%s%n",
                            x[idx], y[idx], z[idx], yaw[idx], pitch[idx], ground[idx], offset[idx],
                            (flags[idx] & 1) != 0 ? " exempt" : "", (flags[idx] & 2) != 0 ? " uncertain" : ""));
        }
    }
}
