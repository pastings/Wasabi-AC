package dev.wasabi.ml;

import dev.wasabi.util.MathUtil;

import java.util.Arrays;

/**
 * Turns one fight window (a fixed number of combat ticks) into a feature vector for the learned combat model.
 * <p>
 * The features describe how the crosshair moves while a target is near (speed, acceleration, jerk, how the turn
 * relates to the remaining aim error, mouse-step alignment, repetition), how the player clicks, and the rotation
 * signatures of the Aim suite (sub-step and off-grid turns, linear runs, constant acceleration, rounded turns, turn-size
 * patterns, tracking spread, 2-D proportional turns, reaction delay). The target is given as the client renders it; the
 * render delay is unknown to the server, so aim errors are taken at the delay (0 to ping + 4 ticks) that explains the
 * player's aim best. Missing values (no samples of that kind in the window) are -1.
 * Not thread-safe: one instance per player, used under the player's lock.
 */
public final class CombatFeatures {

    public static final String[] NAMES = {
            "yaw_speed", "yaw_speed_cv", "pitch_speed", "pitch_yaw_ratio", "yaw_accel", "yaw_jerk",
            "aim_error", "aim_error_sd", "pitch_error", "smooth_ratio", "smooth_ratio_cv", "pitchless_turns",
            "mouse_misalign", "distinct_turns", "direction_flips", "big_snaps", "yaw_pitch_corr", "cps",
            "click_interval_cv", "click_kurtosis", "hit_ratio", "hit_aim_error", "target_distance", "error_turn_corr",
            "yaw_off_grid", "sub_step_turns", "linear_run", "constant_accel_run", "rounded_turns", "turn_size_pattern",
            "tracking_spread", "reaction_delay", "proportional_turns", "turn_target_corr", "target_speed",
            "click_hist_cv", "click_hist_kurtosis", "click_hist_skew", "click_hist_lag1", "click_hist_entropy", "click_hist_pauses"};
    public static final int SIZE = NAMES.length;

    private static final int RING = 256;
    private static final int MAX_LAG = 24;

    private final int window;
    // per tick ring (continuous across windows, for the render-delay search)
    private final double[] rYaw = new double[RING], rBear = new double[RING], rBearP = new double[RING];
    private long tick;
    private final double[] dyaw, dpitch, pitch, dist, step;
    private final boolean[] attack, swing;
    private final long[] at;
    private int n, ping;
    // click intervals (ticks) inside click streaks, kept across windows: one window holds too few clicks to judge
    private static final int CLICKS = 120;
    private final double[] clickRing = new double[CLICKS];
    private int clickCount, clickPos;
    private long lastSwingTick = -1;

    public CombatFeatures(int window) {
        this.window = Math.max(10, Math.min(RING - MAX_LAG - 2, window));
        dyaw = new double[this.window];
        dpitch = new double[this.window];
        pitch = new double[this.window];
        dist = new double[this.window];
        step = new double[this.window];
        attack = new boolean[this.window];
        swing = new boolean[this.window];
        at = new long[this.window];
    }

    public int window() {
        return window;
    }

    /** Forgets the partial window and the tick history (target lost, teleport). */
    public void reset() {
        n = 0;
        Arrays.fill(rBear, Double.NaN);
    }

    {
        Arrays.fill(rBear, Double.NaN);
        Arrays.fill(rBearP, Double.NaN);
    }

    /**
     * Adds one combat tick: the rotation change and the new rotation, the player's mouse step (NaN while unknown), the
     * bearing (yaw / pitch from the eyes) to the target as the client renders it (NaN when unknown), the distance,
     * whether an attack / swing was sent and the ping in ticks. Returns true when the window is full.
     */
    public boolean add(double deltaYaw, double deltaPitch, double yaw, double newPitch, double mouseStep, double targetYaw,
                       double targetPitch, double distance, boolean attacked, boolean swung, int pingTicks) {
        tick++;
        int r = (int) (tick % RING);
        rYaw[r] = yaw;
        rBear[r] = targetYaw;
        rBearP[r] = targetPitch;
        if (n >= window) n = 0;
        dyaw[n] = deltaYaw;
        dpitch[n] = deltaPitch;
        pitch[n] = newPitch;
        dist[n] = distance;
        step[n] = mouseStep;
        attack[n] = attacked;
        swing[n] = swung;
        at[n] = tick;
        ping = pingTicks;
        if (swung) {
            if (lastSwingTick >= 0 && tick - lastSwingTick <= 8) {
                clickRing[clickPos] = tick - lastSwingTick;
                clickPos = (clickPos + 1) % CLICKS;
                if (clickCount < CLICKS) clickCount++;
            }
            lastSwingTick = tick;
        }
        n++;
        return n >= window;
    }

    private int ri(long t) {
        return (int) (((t % RING) + RING) % RING);
    }

    /** Features of the current (full) window; the window is emptied. */
    public double[] compute() {
        int len = n;
        n = 0;
        double[] f = new double[SIZE];
        Arrays.fill(f, -1);
        if (len < 3) return f;

        int maxLag = Math.max(0, Math.min(MAX_LAG, ping + 4));
        int bestLag = -1;
        double bestSd = Double.MAX_VALUE;
        double[] e = new double[len];
        for (int lag = 0; lag <= maxLag; lag++) {
            int c = 0;
            for (int i = 0; i < len; i++) {
                double b = rBear[ri(at[i] - lag)];
                if (!Double.isNaN(b)) e[c++] = MathUtil.wrapDegrees(b - rYaw[ri(at[i])]);
            }
            if (c < len / 2 || c < 5) continue;
            double sd = MathUtil.stdDev(e, c);
            if (sd < bestSd) {
                bestSd = sd;
                bestLag = lag;
            }
        }
        double[] before = new double[len], errYaw = new double[len], errPitch = new double[len];
        for (int i = 0; i < len; i++) {
            double b = bestLag < 0 ? Double.NaN : rBear[ri(at[i] - bestLag)];
            double bp = bestLag < 0 ? Double.NaN : rBearP[ri(at[i] - bestLag)];
            double y = rYaw[ri(at[i])];
            before[i] = Double.isNaN(b) ? Double.NaN : MathUtil.wrapDegrees(b - (y - dyaw[i]));
            errYaw[i] = Double.isNaN(b) ? Double.NaN : MathUtil.wrapDegrees(b - y);
            errPitch[i] = Double.isNaN(bp) ? Double.NaN : bp - pitch[i];
        }

        double[] absYaw = new double[len], absPitch = new double[len];
        for (int i = 0; i < len; i++) {
            absYaw[i] = Math.abs(dyaw[i]);
            absPitch[i] = Math.abs(dpitch[i]);
        }
        double yawMean = MathUtil.mean(absYaw, len);
        f[0] = yawMean;
        f[1] = yawMean > 1.0E-3 ? MathUtil.stdDev(absYaw, len) / yawMean : -1;
        f[2] = MathUtil.mean(absPitch, len);
        f[3] = f[2] / (yawMean + 0.01);
        double accel = 0, jerk = 0;
        for (int i = 1; i < len; i++) accel += Math.abs(dyaw[i] - dyaw[i - 1]);
        for (int i = 2; i < len; i++) jerk += Math.abs(dyaw[i] - 2 * dyaw[i - 1] + dyaw[i - 2]);
        f[4] = accel / (len - 1) / (yawMean + 0.01);
        f[5] = jerk / (len - 2) / (yawMean + 0.01);

        double[] ae = new double[len];
        int ac = 0;
        double pe = 0;
        int pc = 0;
        for (int i = 0; i < len; i++) {
            if (!Double.isNaN(errYaw[i])) ae[ac++] = Math.abs(errYaw[i]);
            if (!Double.isNaN(errPitch[i])) {
                pe += Math.abs(errPitch[i]);
                pc++;
            }
        }
        if (ac >= 3) {
            f[6] = MathUtil.mean(ae, ac);
            f[7] = MathUtil.stdDev(ae, ac);
        }
        if (pc > 0) f[8] = pe / pc;

        double[] ratios = new double[len];
        int rc = 0;
        for (int i = 0; i < len; i++) {
            if (Double.isNaN(before[i]) || Math.abs(before[i]) < 3 || absYaw[i] < 0.2) continue;
            double r = dyaw[i] / before[i];
            if (r > 0 && r <= 1.5) ratios[rc++] = r;
        }
        double rMean = rc >= 5 ? MathUtil.mean(ratios, rc) : -1;
        f[9] = rMean;
        f[10] = rc >= 5 && rMean > 0 ? MathUtil.stdDev(ratios, rc) / rMean : -1;

        int pitchless = 0, flips = 0, snaps = 0, misCount = 0;
        double misSum = 0;
        for (int i = 0; i < len; i++) {
            if (absYaw[i] > 1 && dpitch[i] == 0) pitchless++;
            if (absYaw[i] > 30) snaps++;
            if (i > 0 && dyaw[i] * dyaw[i - 1] < 0 && absYaw[i] > 0.5 && absYaw[i - 1] > 0.5) flips++;
            if (known(step[i]) && absPitch[i] > 0 && Math.abs(pitch[i]) < 89.9) {
                double c = absPitch[i] / step[i];
                misSum += Math.abs(c - Math.rint(c));
                misCount++;
            }
        }
        f[11] = pitchless / (double) len;
        f[12] = misCount > 0 ? misSum / misCount : -1;
        f[13] = MathUtil.distinct(absYaw, len, 1.0E-3) / (double) len;
        f[14] = flips / (double) (len - 1);
        f[15] = snaps / (double) len;
        f[16] = correlation(absYaw, absPitch, len);

        int swings = 0, attacks = 0, last = -1, ic = 0;
        double[] intervals = new double[len];
        double hitErr = 0;
        int hitErrN = 0;
        for (int i = 0; i < len; i++) {
            if (swing[i]) {
                if (last >= 0) intervals[ic++] = i - last;
                last = i;
                swings++;
            }
            if (attack[i]) {
                attacks++;
                if (!Double.isNaN(before[i])) {
                    hitErr += Math.abs(before[i]); // aim error when the hit was sent
                    hitErrN++;
                }
            }
        }
        f[17] = swings * 20.0 / len;
        double iMean = ic >= 3 ? MathUtil.mean(intervals, ic) : 0;
        f[18] = ic >= 3 && iMean > 0 ? MathUtil.stdDev(intervals, ic) / iMean : -1;
        f[19] = ic >= 4 ? MathUtil.kurtosis(intervals, ic) : -1;
        f[20] = swings > 0 ? Math.min(1.5, attacks / (double) swings) : -1;
        f[21] = hitErrN > 0 ? hitErr / hitErrN : -1;
        f[22] = MathUtil.mean(dist, len);

        double[] b = new double[len], t = new double[len];
        int bc = 0;
        for (int i = 0; i < len; i++) {
            if (Double.isNaN(before[i])) continue;
            b[bc] = before[i];
            t[bc] = dyaw[i];
            bc++;
        }
        f[23] = correlation(b, t, bc);

        double s = medianStep(len);
        boolean stepKnown = known(s);
        if (stepKnown) {
            int gridN = 0, gridMiss = 0, subN = 0, sub = 0;
            for (int i = 0; i < len; i++) {
                double ulp = Math.ulp((float) Math.abs(rYaw[ri(at[i])]));
                if (absYaw[i] >= 2 * s && absYaw[i] < 40 && ulp / s < 0.05) {
                    double c = absYaw[i] / s;
                    gridN++;
                    if (Math.abs(c - Math.rint(c)) > 0.03 + 8 * ulp / s) gridMiss++;
                }
                boolean moved = absYaw[i] > 8 * ulp || absPitch[i] > 1.0E-4;
                if (moved) {
                    subN++;
                    if (absYaw[i] > 8 * ulp && absYaw[i] < 0.3 * s
                            || absPitch[i] > 1.0E-4 && absPitch[i] < 0.3 * s && Math.abs(pitch[i]) < 89.9) sub++;
                }
            }
            f[24] = gridN >= 5 ? gridMiss / (double) gridN : -1;
            f[25] = subN >= 5 ? sub / (double) subN : -1;
        }
        int run = 0, bestRun = 0, aRun = 0, bestARun = 0;
        for (int i = 1; i < len; i++) {
            if (absYaw[i] >= 1 && Math.abs(dyaw[i] - dyaw[i - 1]) < 1.0E-4) bestRun = Math.max(bestRun, ++run);
            else run = 0;
            if (i >= 2) {
                double d1 = dyaw[i] - dyaw[i - 1], d0 = dyaw[i - 1] - dyaw[i - 2];
                if (absYaw[i] >= 1 && Math.abs(d1) > 0.05 && Math.abs(d1 - d0) < 1.0E-3) bestARun = Math.max(bestARun, ++aRun);
                else aRun = 0;
            }
        }
        f[26] = bestRun;
        f[27] = bestARun;
        if (stepKnown && !roundSensitive(s)) {
            int rn = 0, rh = 0;
            for (int i = 0; i < len; i++) {
                if (absYaw[i] < 0.5) continue;
                rn++;
                double v = absYaw[i] * 10;
                if (Math.abs(v - Math.rint(v)) < 1.0E-3 + 100 * Math.ulp((float) Math.abs(rYaw[ri(at[i])]))) rh++;
            }
            f[28] = rn >= 5 ? rh / (double) rn : -1;
        }
        f[29] = pattern(absYaw, len, stepKnown ? s : Double.NaN);
        if (bestLag >= 0) {
            f[30] = bestSd;
            f[31] = bestLag - ping;
            // 2-D proportional turns at the best delay
            int pn = 0, ph = 0;
            for (int i = 0; i < len; i++) {
                double bp = rBearP[ri(at[i] - bestLag)];
                if (Double.isNaN(before[i]) || Double.isNaN(bp) || absYaw[i] <= 1 || absPitch[i] <= 0.3) continue;
                double epBefore = bp - (pitch[i] - dpitch[i]);
                if (Math.abs(before[i]) > 3 && Math.abs(epBefore) > 1 && dyaw[i] / before[i] > 0 && dpitch[i] / epBefore > 0) {
                    pn++;
                    if (Math.abs((dpitch[i] / dyaw[i]) / (epBefore / before[i]) - 1) < 0.1) ph++;
                }
            }
            f[32] = pn >= 5 ? ph / (double) pn : -1;
            // turns following the target's movement, and the target's own angular speed
            double[] tm = new double[len], tt = new double[len];
            int tc = 0;
            double speed = 0;
            for (int i = 0; i < len; i++) {
                double b1 = rBear[ri(at[i] - bestLag)], b0 = rBear[ri(at[i] - bestLag - 1)];
                if (Double.isNaN(b1) || Double.isNaN(b0)) continue;
                double mv = MathUtil.wrapDegrees(b1 - b0);
                tm[tc] = mv;
                tt[tc] = dyaw[i];
                speed += Math.abs(mv);
                tc++;
            }
            if (tc >= 5) {
                f[33] = correlation(tm, tt, tc);
                f[34] = speed / tc;
            }
        }
        clickHistory(f, 35);
        for (int i = 0; i < SIZE; i++) f[i] = clampFinite(f[i]);
        return f;
    }

    private static boolean known(double step) {
        return !Double.isNaN(step) && step > 1.0E-4;
    }

    private double medianStep(int len) {
        double[] v = new double[len];
        int c = 0;
        for (int i = 0; i < len; i++) if (known(step[i])) v[c++] = step[i];
        if (c == 0) return Double.NaN;
        Arrays.sort(v, 0, c);
        return v[c / 2];
    }

    /** True when this mouse step itself often lands on multiples of 0.1 (rounded turns are then normal). */
    static boolean roundSensitive(double step) {
        int aligned = 0;
        for (int k = 1; k <= 40; k++) if (Math.abs(k * step * 10 - Math.rint(k * step * 10)) < 0.01) aligned++;
        return aligned > 4;
    }

    /** Distinct turn sizes among the central 80 % of turns over 1 deg, against the sizes possible in that range. */
    static double pattern(double[] absYaw, int len, double step) {
        long[] keys = new long[len];
        int c = 0;
        for (int i = 0; i < len; i++) {
            if (absYaw[i] <= 1) continue;
            keys[c++] = known(step) ? Math.round(absYaw[i] / step) : Math.round(absYaw[i] * 1000);
        }
        if (c < 10) return -1;
        Arrays.sort(keys, 0, c);
        int lo = c / 10, hi = c - 1 - c / 10, distinct = 1;
        for (int j = lo + 1; j <= hi; j++) if (keys[j] != keys[j - 1]) distinct++;
        double possible = Math.min(hi - lo + 1, keys[hi] - keys[lo] + 1);
        return possible < 4 ? -1 : distinct / possible;
    }

    /** Long-horizon click statistics over the last {@value #CLICKS} intervals; -1 with fewer than 30. */
    void clickHistory(double[] f, int at) {
        if (clickCount < 30) {
            for (int i = 0; i < 6; i++) f[at + i] = -1;
            return;
        }
        int c = clickCount;
        double[] v = new double[c];
        for (int i = 0; i < c; i++) v[i] = clickRing[(clickPos - c + i + CLICKS) % CLICKS]; // oldest first
        double mean = MathUtil.mean(v, c), sd = MathUtil.stdDev(v, c);
        f[at] = mean > 0 ? sd / mean : -1;
        f[at + 1] = MathUtil.kurtosis(v, c);
        double m3 = 0;
        for (int i = 0; i < c; i++) m3 += Math.pow(v[i] - mean, 3);
        f[at + 2] = sd > 1e-9 ? m3 / c / (sd * sd * sd) : 0;
        double num = 0, den = 0;
        for (int i = 0; i < c; i++) {
            den += (v[i] - mean) * (v[i] - mean);
            if (i > 0) num += (v[i] - mean) * (v[i - 1] - mean);
        }
        f[at + 3] = den > 1e-12 ? num / den : 0;
        int[] hist = new int[9];
        for (int i = 0; i < c; i++) hist[(int) Math.max(0, Math.min(8, v[i]))]++;
        double h = 0;
        for (int k : hist) if (k > 0) h -= k / (double) c * Math.log(k / (double) c);
        f[at + 4] = h / Math.log(8);
        int pauses = 0;
        for (int i = 0; i < c; i++) if (v[i] > mean + 2 * sd) pauses++;
        f[at + 5] = pauses / (double) c;
    }

    private static double clampFinite(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return -1;
        return Math.max(-1.0E6, Math.min(1.0E6, v));
    }

    /** Pearson correlation of the first {@code n} values; 0 when either side does not vary. */
    static double correlation(double[] a, double[] b, int n) {
        if (n < 3) return 0;
        double ma = MathUtil.mean(a, n), mb = MathUtil.mean(b, n), sab = 0, saa = 0, sbb = 0;
        for (int i = 0; i < n; i++) {
            double x = a[i] - ma, y = b[i] - mb;
            sab += x * y;
            saa += x * x;
            sbb += y * y;
        }
        return saa < 1.0E-12 || sbb < 1.0E-12 ? 0 : sab / Math.sqrt(saa * sbb);
    }
}
