package dev.wasabi.prediction;

import dev.wasabi.util.MathUtil;

/**
 * Estimates the client's mouse sensitivity from pitch deltas.
 * <p>
 * In 1.8.9 every rotation change is {@code mouseCounts * (s*0.6+0.2)^3 * 8 * 0.15} degrees, so the pitch deltas of a
 * real mouse are integer multiples of one step. The pairwise GCD of deltas gives candidate steps, which are
 * converted back to a sensitivity and accumulated in a histogram; the dominant bucket is the resolved sensitivity.
 * <p>
 * The resolved value is only an input for rotation analysis. Unusual sensitivities are never flagged by themselves.
 */
public final class SensitivityResolver {

    private static final int BUCKETS = 201; // 0% .. 200%
    private final int[] histogram = new int[BUCKETS];
    private int samples;
    private double lastDelta = -1;
    private volatile double sensitivity = -1;
    private volatile double step = -1;
    private int smoothTicks;
    private double lastAbsPitch;
    private volatile boolean cinematic;

    /** Rotation step (degrees per mouse count) for a sensitivity in [0, 2]. Mirrors the client float math. */
    public static double stepFor(double sens) {
        float f = (float) sens * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        return f1 * 0.15D;
    }

    public void onRotation(float deltaYaw, float deltaPitch, float pitch) {
        double ad = Math.abs(deltaPitch);
        trackCinematic(ad, Math.abs(deltaYaw));
        if (ad < 0.005 || ad > 30 || Math.abs(pitch) >= 89.5) return;
        if (lastDelta > 0) {
            double g = MathUtil.gcd(ad, lastDelta, 0.0008);
            if (g >= 0.0045) {
                double f1 = g / 0.15;
                double f = Math.cbrt(f1 / 8.0);
                double s = (f - 0.2) / 0.6;
                if (s >= -0.005 && s <= 2.005) {
                    int bucket = (int) Math.round(MathUtil.clamp(s, 0, 2) * 100);
                    histogram[bucket]++;
                    samples++;
                    if (samples >= 400) {
                        for (int i = 0; i < BUCKETS; i++) histogram[i] >>= 1;
                        samples >>= 1;
                    }
                    resolve();
                }
            }
        }
        lastDelta = ad;
    }

    private void trackCinematic(double absPitch, double absYaw) {
        // Cinematic camera produces long runs of small, smoothly decaying deltas that do not fit any step.
        boolean smooth = absYaw > 0 && absYaw < 2.5 && Math.abs(absPitch - lastAbsPitch) < 0.05 && absPitch < 1.5;
        smoothTicks = smooth ? Math.min(smoothTicks + 1, 100) : Math.max(0, smoothTicks - 2);
        cinematic = smoothTicks > 40;
        lastAbsPitch = absPitch;
    }

    private void resolve() {
        int best = -1, bestCount = 0;
        for (int i = 0; i < BUCKETS; i++) {
            // smooth over neighbours: floating point error can shift a sample by one bucket
            int c = histogram[i] + (i > 0 ? histogram[i - 1] : 0) + (i < BUCKETS - 1 ? histogram[i + 1] : 0);
            if (c > bestCount) {
                bestCount = c;
                best = i;
            }
        }
        if (best >= 0 && bestCount >= 20 && bestCount >= samples * 0.3) {
            sensitivity = best / 100.0;
            step = stepFor(sensitivity);
        }
    }

    public boolean isResolved() {
        return sensitivity >= 0;
    }

    /** Resolved sensitivity in [0, 2] (displayed as 0-200%), or -1. */
    public double getSensitivity() {
        return sensitivity;
    }

    public double getStep() {
        return step;
    }

    public boolean isCinematic() {
        return cinematic;
    }

    /**
     * How far a pitch delta is from a whole number of mouse steps: 0 = perfect multiple, 0.5 = worst.
     * Returns -1 when no sensitivity is resolved or the delta is not meaningful.
     */
    public double misalignment(double deltaPitch) {
        double s = step;
        double ad = Math.abs(deltaPitch);
        if (s <= 0 || ad < s * 0.5) return -1;
        double r = ad / s;
        return Math.abs(r - Math.rint(r));
    }

    public int sampleCount() {
        return samples;
    }
}
