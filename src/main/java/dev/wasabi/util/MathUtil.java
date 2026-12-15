package dev.wasabi.util;

import java.util.Collection;

/**
 * Math helpers. The trigonometry replicates Minecraft 1.8.9's {@code MathHelper} lookup tables
 * bit-for-bit, which is required for exact movement prediction.
 */
public final class MathUtil {

    private static final float[] SIN_TABLE = new float[65536];

    static {
        for (int i = 0; i < 65536; ++i) {
            SIN_TABLE[i] = (float) Math.sin((double) i * Math.PI * 2.0D / 65536.0D);
        }
    }

    private MathUtil() {
    }

    /** Vanilla 1.8.9 MathHelper.sin. */
    public static float sin(float value) {
        return SIN_TABLE[(int) (value * 10430.378F) & 65535];
    }

    /** Vanilla 1.8.9 MathHelper.cos. */
    public static float cos(float value) {
        return SIN_TABLE[(int) (value * 10430.378F + 16384.0F) & 65535];
    }

    public static int floor(double value) {
        int i = (int) value;
        return value < (double) i ? i - 1 : i;
    }

    public static float wrapDegrees(float value) {
        value %= 360.0F;
        if (value >= 180.0F) value -= 360.0F;
        if (value < -180.0F) value += 360.0F;
        return value;
    }

    public static double wrapDegrees(double value) {
        value %= 360.0D;
        if (value >= 180.0D) value -= 360.0D;
        if (value < -180.0D) value += 360.0D;
        return value;
    }

    public static double hypot(double a, double b) {
        return Math.sqrt(a * a + b * b);
    }

    public static boolean isFinite(double d) {
        return !Double.isNaN(d) && !Double.isInfinite(d);
    }

    public static double mean(double[] v, int n) {
        if (n == 0) return 0;
        double s = 0;
        for (int i = 0; i < n; i++) s += v[i];
        return s / n;
    }

    public static double stdDev(double[] v, int n) {
        if (n < 2) return 0;
        double m = mean(v, n), s = 0;
        for (int i = 0; i < n; i++) s += (v[i] - m) * (v[i] - m);
        return Math.sqrt(s / (n - 1));
    }

    /** Excess kurtosis (0 for a normal distribution). */
    public static double kurtosis(double[] v, int n) {
        if (n < 4) return 0;
        double m = mean(v, n), m2 = 0, m4 = 0;
        for (int i = 0; i < n; i++) {
            double d = v[i] - m;
            m2 += d * d;
            m4 += d * d * d * d;
        }
        m2 /= n;
        m4 /= n;
        if (m2 == 0) return 0;
        return m4 / (m2 * m2) - 3.0;
    }

    public static double skewness(double[] v, int n) {
        if (n < 3) return 0;
        double m = mean(v, n), m2 = 0, m3 = 0;
        for (int i = 0; i < n; i++) {
            double d = v[i] - m;
            m2 += d * d;
            m3 += d * d * d;
        }
        m2 /= n;
        m3 /= n;
        if (m2 == 0) return 0;
        return m3 / Math.pow(m2, 1.5);
    }

    public static int distinct(double[] v, int n, double eps) {
        int count = 0;
        outer:
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < i; j++) {
                if (Math.abs(v[i] - v[j]) < eps) continue outer;
            }
            count++;
        }
        return count;
    }

    /**
     * Greatest common divisor of two positive floating point values using a tolerance.
     * Used to recover the per-mouse-count rotation step (sensitivity).
     */
    public static double gcd(double a, double b, double eps) {
        a = Math.abs(a);
        b = Math.abs(b);
        if (a < b) {
            double t = a;
            a = b;
            b = t;
        }
        int guard = 0;
        while (b > eps && guard++ < 64) {
            double t = a - Math.floor(a / b) * b;
            a = b;
            b = t;
        }
        return a;
    }

    public static double average(Collection<? extends Number> values) {
        if (values.isEmpty()) return 0;
        double s = 0;
        for (Number n : values) s += n.doubleValue();
        return s / values.size();
    }

    public static double clamp(double v, double min, double max) {
        return v < min ? min : (v > max ? max : v);
    }

    public static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }
}
