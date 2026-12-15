package dev.wasabi.checks.combat;

import dev.wasabi.util.MathUtil;

/**
 * Rotation heuristics of the Aim check, kept free of Bukkit so they can be tested offline. One instance per player,
 * fed one {@link Tick} per rotation packet. Every type is a different property of mouse-driven 1.8.9 rotations that
 * a family of aimbots / KillAura rotation modes breaks:
 * <ul>
 *   <li>A SubStep: a turn smaller than one mouse count is impossible (final-approach smoothing, micro jitter).</li>
 *   <li>B Linear: the same non-zero yaw step several ticks in a row (linear interpolation to the target).</li>
 *   <li>C Proportional: yaw and pitch both close the same share of their remaining error (2-D smoothing).</li>
 *   <li>D Pattern: few distinct turn sizes, against the sizes the sensitivity allows in that range, (randomisers drawing from small tables).</li>
 *   <li>E Rounded: rotation steps that are round decimal numbers (rotations computed and rounded).</li>
 *   <li>F Tracking: the error to the target, as the client sees it, stays nearly constant while the target strafes
 *   fast: the turns copy the target's movement (aim-lock auras, "perfect" aimbots).</li>
 *   <li>G Lock: a large snap that lands exactly on the target and stops dead (instant-aim / lock auras).</li>
 *   <li>H Wrap: the client's yaw is not wrapped to -180..180; aimbots that write wrapped yaw jump by about 360.</li>
 *   <li>I Jitter: turning direction flips almost every tick while tracking (rotation randomisation).</li>
 *   <li>J Easing: constant non-zero acceleration over several ticks (eased rotation curves).</li>
 * </ul>
 * The target as the client sees it: 1.8 clients move other players a third of the way to the newest server position
 * every tick, one trip later. The check feeds that view's bearing; the delay is searched (0 to ping + 4 ticks).
 */
public final class AimAnalyzer {

    /** Per-tick input. */
    public static final class Tick {
        public double yaw, pitch, dyaw, dpitch;
        /** Resolved mouse step in degrees, or NaN. */
        public double step = Double.NaN;
        /** In a fight (recent attack, target near). */
        public boolean combat;
        /** Bearing (yaw / pitch) from the eyes to the target as the client renders it; NaN without target. */
        public double targetYaw = Double.NaN, targetPitch = Double.NaN;
        public int pingTicks;
    }

    public interface Options {
        double get(String key, double def);
    }

    public interface Sink {
        void flag(char type, double weight, String info);
    }

    private static final int HIST = 64;

    // shared history (by tick)
    private final double[] hYaw = new double[HIST], hBear = new double[HIST], hBearP = new double[HIST], hDyaw = new double[HIST];
    private long t;
    private double prevYaw = Double.NaN, prevDyaw = Double.NaN, prevD1 = Double.NaN;
    private int targetTicks;

    private int roundN, roundHit, roundStreak;
    private double roundStepCached = -1;
    private boolean roundUnsafe;
    private double sub;
    // B, J
    private int linRun, easeRun;
    private double linEvents, easeEvents;
    private int propN, propStreak;
    private final int[] propHit = new int[HIST / 2];
    private final long[] patKeys = new long[200];
    private int pairN, patternStreak;
    private int trackN, trackStreak;
    private int lockStage = -1;
    private double lockEvents;
    private double wrapEvents;
    private int jitN, jitFlips, jitStreak;
    private double lastSignificant;

    /** Forget the previous rotation (teleports, respawns, vehicles): the next tick starts a new sequence. */
    public void reset() {
        prevYaw = prevDyaw = prevD1 = Double.NaN;
        linRun = easeRun = 0;
        lockStage = -1;
        targetTicks = 0;
        trackN = 0;
        lastSignificant = 0;
    }

    public void tick(Tick k, Options o, Sink sink) {
        t++;
        int i = (int) (t % HIST);
        hYaw[i] = k.yaw;
        hDyaw[i] = k.dyaw;
        boolean target = k.combat && !Double.isNaN(k.targetYaw);
        if (target) {
            hBear[i] = k.targetYaw;
            hBearP[i] = k.targetPitch;
            targetTicks++;
        } else {
            targetTicks = 0;
        }
        double ad = Math.abs(k.dyaw);
        double ulpYaw = Math.ulp((float) Math.abs(k.yaw));

        if (!Double.isNaN(prevYaw) && ad > 300 && Math.abs(k.yaw) <= 180 && Math.abs(prevYaw) <= 180) {
            wrapEvents += 1;
            if (wrapEvents > o.get("wrap-buffer", 1)) sink.flag('H', 1, "yaw wrapped from " + fmt(prevYaw) + " to " + fmt(k.yaw));
        }
        wrapEvents = Math.max(0, wrapEvents - 0.002);
        prevYaw = k.yaw;

        if (!k.combat) {
            prevDyaw = Double.NaN;
            prevD1 = Double.NaN;
            linRun = easeRun = 0;
            lockStage = -1;
            return;
        }
        boolean stepKnown = !Double.isNaN(k.step) && k.step > 1.0E-4;

        if (stepKnown) {
            boolean yawSub = ad > 8 * ulpYaw && ad < 0.3 * k.step;
            boolean pitchSub = Math.abs(k.dpitch) > 1.0E-4 && Math.abs(k.dpitch) < 0.3 * k.step && Math.abs(k.pitch) < 89.9;
            if (yawSub || pitchSub) {
                sub += 1;
                if (sub > o.get("substep-buffer", 4)) {
                    sink.flag('A', 1, (yawSub ? "yaw" : "pitch") + " turned " + fmt3(yawSub ? ad : Math.abs(k.dpitch))
                            + ", less than one mouse step (" + fmt3(k.step) + ")");
                    sub = o.get("substep-buffer", 4) - 1;
                }
            }
        }
        sub = Math.max(0, sub - 0.02);

        if (ad >= 1 && !Double.isNaN(prevDyaw) && Math.abs(k.dyaw - prevDyaw) < 1.0E-4) {
            if (++linRun == (int) o.get("linear-ticks", 5) - 1) {
                linEvents += 1;
                if (linEvents > o.get("linear-buffer", 1)) sink.flag('B', 1, "turned exactly " + fmt3(k.dyaw) + " for "
                        + (linRun + 1) + " ticks in a row");
            }
        } else {
            linRun = 0;
        }
        double d1 = Double.isNaN(prevDyaw) ? Double.NaN : k.dyaw - prevDyaw;
        if (ad >= 1 && !Double.isNaN(d1) && !Double.isNaN(prevD1) && Math.abs(d1) > 0.05 && Math.abs(d1 - prevD1) < 1.0E-3) {
            if (++easeRun == (int) o.get("easing-ticks", 4)) {
                easeEvents += 1;
                if (easeEvents > o.get("easing-buffer", 1)) sink.flag('J', 1, "accelerated exactly " + fmt3(d1) + " per tick for "
                        + (easeRun + 2) + " ticks");
            }
        } else {
            easeRun = 0;
        }
        linEvents = Math.max(0, linEvents - 0.005);
        easeEvents = Math.max(0, easeEvents - 0.005);
        prevD1 = d1;

        // produce in that range (flicks and stops are left out so they cannot stretch the range)
        if (ad > 1) {
            int n = (int) Math.max(20, Math.min(patKeys.length, o.get("pattern-samples", 60)));
            patKeys[pairN++] = stepKnown ? Math.round(ad / k.step) : Math.round(ad * 1000);
            if (pairN >= n) {
                java.util.Arrays.sort(patKeys, 0, n);
                int lo = n / 10, hi = n - 1 - n / 10, distinct = 1;
                for (int j = lo + 1; j <= hi; j++) if (patKeys[j] != patKeys[j - 1]) distinct++;
                double possible = Math.min(hi - lo + 1, patKeys[hi] - patKeys[lo] + 1);
                double ratio = distinct / possible;
                if (possible >= 8 && ratio < o.get("pattern-ratio", 0.25)) {
                    if (++patternStreak >= o.get("pattern-windows", 2)) {
                        sink.flag('D', 1, "only " + distinct + " different turn sizes in " + (hi - lo + 1) + " turns");
                    }
                } else {
                    patternStreak = Math.max(0, patternStreak - 1);
                }
                pairN = 0;
            }
        }

        if (stepKnown && k.step != roundStepCached) {
            roundStepCached = k.step;
            int aligned = 0;
            for (int n = 1; n <= 40; n++) if (Math.abs(n * k.step * 10 - Math.rint(n * k.step * 10)) < 0.01) aligned++;
            roundUnsafe = aligned > 4; // this sensitivity itself lands on round values
        }
        if (stepKnown && !roundUnsafe && ad >= 0.5) {
            double v = ad * 10;
            roundN++;
            if (Math.abs(v - Math.rint(v)) < 1.0E-3 + 100 * ulpYaw) roundHit++;
            if (roundN >= (int) o.get("rounded-samples", 40)) {
                double frac = roundHit / (double) roundN;
                if (frac > o.get("rounded-ratio", 0.5)) {
                    if (++roundStreak >= o.get("rounded-windows", 2)) sink.flag('E', 1, Math.round(frac * 100) + "% of turns are round numbers");
                } else {
                    roundStreak = Math.max(0, roundStreak - 1);
                }
                roundN = roundHit = 0;
            }
        }

        if (ad > 1) {
            if (lastSignificant != 0) {
                jitN++;
                if (Math.signum(k.dyaw) != Math.signum(lastSignificant)) jitFlips++;
            }
            lastSignificant = k.dyaw;
            if (jitN >= (int) o.get("jitter-samples", 30)) {
                double frac = jitFlips / (double) jitN;
                if (frac > o.get("jitter-ratio", 0.7)) {
                    if (++jitStreak >= o.get("jitter-windows", 2)) sink.flag('I', 1, "turned back and forth on " + Math.round(frac * 100) + "% of ticks");
                } else {
                    jitStreak = Math.max(0, jitStreak - 1);
                }
                jitN = jitFlips = 0;
            }
        }

        if (target && targetTicks > 2) {
            int maxLag = Math.max(0, Math.min(HIST / 2 - 2, k.pingTicks + 4));
            int window = (int) o.get("tracking-ticks", 30);
            if (++trackN >= window && targetTicks > window + maxLag) {
                trackN = 0;
                double speed = 0;
                for (int b = 0; b < window; b++) speed += Math.abs(MathUtil.wrapDegrees(hBear[idx(-b)] - hBear[idx(-b - 1)]));
                speed /= window;
                double bestStd = Double.MAX_VALUE, bestMean = 0;
                double[] e = new double[window];
                for (int L = 0; L <= maxLag; L++) {
                    for (int b = 0; b < window; b++) e[b] = MathUtil.wrapDegrees(hBear[idx(-b - L)] - hYaw[idx(-b)]);
                    double sd = MathUtil.stdDev(e, window);
                    if (sd < bestStd) {
                        bestStd = sd;
                        double m = 0;
                        for (double x : e) m += Math.abs(x);
                        bestMean = m / window;
                    }
                }
                if (speed > o.get("tracking-min-speed", 3.0) && bestStd < o.get("tracking-max-deviation", 0.6) && bestMean < 6) {
                    if (++trackStreak >= o.get("tracking-windows", 2)) {
                        sink.flag('F', 1, "aim error stayed within " + fmt3(bestStd) + " deg while the target moved " + fmt(speed) + " deg/tick");
                    }
                } else {
                    trackStreak = Math.max(0, trackStreak - 1);
                }
            }
            // C Proportional: the client turns toward what it renders this tick, from last tick's rotation. The render
            // delay is unknown, so the share of proportional turns is counted for every delay and the best one used.
            double epBase = k.pitch - k.dpitch;
            if (ad > 1 && Math.abs(k.dpitch) > 0.3) {
                boolean counted = false;
                for (int lagTicks = 0; lagTicks <= maxLag; lagTicks++) {
                    double eyBefore = MathUtil.wrapDegrees(hBear[idx(-lagTicks)] - hYaw[idx(-1)]);
                    double epBefore = hBearP[idx(-lagTicks)] - epBase;
                    if (Math.abs(eyBefore) > 3 && Math.abs(epBefore) > 1 && k.dyaw / eyBefore > 0 && k.dpitch / epBefore > 0) {
                        counted = true;
                        if (Math.abs((k.dpitch / k.dyaw) / (epBefore / eyBefore) - 1) < 0.1) propHit[lagTicks]++;
                    }
                }
                if (counted && ++propN >= (int) o.get("proportional-samples", 30)) {
                    int best = 0;
                    for (int lagTicks = 0; lagTicks <= maxLag; lagTicks++) best = Math.max(best, propHit[lagTicks]);
                    double frac = best / (double) propN;
                    if (frac > o.get("proportional-ratio", 0.55)) {
                        if (++propStreak >= o.get("proportional-windows", 2)) sink.flag('C', 1, Math.round(frac * 100)
                                + "% of turns move yaw and pitch in the exact ratio of the remaining error");
                    } else {
                        propStreak = Math.max(0, propStreak - 1);
                    }
                    propN = 0;
                    java.util.Arrays.fill(propHit, 0);
                }
            }

            // G Lock: a snap, then two dead-still ticks, ending within lock-error of the target (best render delay)
            if (ad > o.get("lock-snap", 25)) {
                lockStage = 0;
            } else if (lockStage >= 0) {
                if (ad < 0.05 && Math.abs(k.dpitch) < 0.05) {
                    if (++lockStage == 2) {
                        lockStage = -1;
                        double best = Double.MAX_VALUE;
                        for (int lagTicks = 0; lagTicks <= maxLag; lagTicks++) {
                            best = Math.min(best, Math.abs(MathUtil.wrapDegrees(hBear[idx(-lagTicks)] - k.yaw)));
                        }
                        if (best < o.get("lock-error", 0.5)) {
                            lockEvents += 1;
                            if (lockEvents > o.get("lock-buffer", 2)) sink.flag('G', 1, "snapped onto the target and stopped dead, "
                                    + fmt3(best) + " deg off");
                        }
                    }
                } else {
                    lockStage = -1;
                }
            }
        } else {
            trackN = 0;
            lockStage = -1;
        }
        lockEvents = Math.max(0, lockEvents - 0.002);
        prevDyaw = k.dyaw;
    }

    private int idx(int back) {
        return (int) (((t + back) % HIST + HIST) % HIST);
    }

    private static String fmt(double v) {
        return String.valueOf(Math.round(v * 10) / 10.0);
    }

    private static String fmt3(double v) {
        return String.valueOf(Math.round(v * 1000) / 1000.0);
    }
}
