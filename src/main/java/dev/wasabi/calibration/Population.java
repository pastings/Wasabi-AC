package dev.wasabi.calibration;

import java.util.Locale;

/**
 * Distribution of one measurement over this server's legit players (a fixed-bin histogram with slowly fading
 * counts, so it follows the server as it changes). Gives percentiles of a value ("further than 99.97 % of hits
 * here") and quantiles for threshold suggestions. Thread-safe; recording is O(1).
 */
public final class Population {

    public final String name, unit, what;
    private final double min, width;
    private final double[] counts;
    private double total;

    /**
     * @param what plural noun for descriptions ("hits", "seconds of clicking")
     */
    public Population(String name, String unit, String what, double min, double max, int bins) {
        this.name = name;
        this.unit = unit;
        this.what = what;
        this.min = min;
        this.width = (max - min) / bins;
        this.counts = new double[bins];
    }

    private int bin(double v) {
        int b = (int) Math.floor((v - min) / width);
        return b < 0 ? 0 : b >= counts.length ? counts.length - 1 : b;
    }

    public synchronized void record(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return;
        counts[bin(v)]++;
        total++;
    }

    /** Multiplies every count by {@code factor} (fading old data). */
    public synchronized void fade(double factor) {
        total = 0;
        for (int i = 0; i < counts.length; i++) {
            counts[i] *= factor;
            if (counts[i] < 1.0E-3) counts[i] = 0;
            total += counts[i];
        }
    }

    public synchronized double samples() {
        return total;
    }

    /** Share of recorded values below {@code v} (values in the same bin count half), 0-1. */
    public synchronized double percentile(double v) {
        if (total <= 0) return Double.NaN;
        int b = bin(v);
        double below = 0;
        for (int i = 0; i < b; i++) below += counts[i];
        double inBin = counts[b];
        double frac = Math.max(0, Math.min(1, (v - (min + b * width)) / width));
        return (below + inBin * frac) / total;
    }

    /** Value below which a share {@code q} of the recorded values lies (linear inside the bin). */
    public synchronized double quantile(double q) {
        if (total <= 0) return Double.NaN;
        double target = q * total, acc = 0;
        for (int i = 0; i < counts.length; i++) {
            if (acc + counts[i] >= target && counts[i] > 0) {
                double frac = (target - acc) / counts[i];
                return min + (i + Math.max(0, Math.min(1, frac))) * width;
            }
            acc += counts[i];
        }
        return min + counts.length * width;
    }

    /**
     * "higher than 99.97% of 18,402 hits on this server", or null while fewer than {@code minSamples} are recorded or
     * the value is not unusual (below the 90th percentile).
     */
    public String describe(double v, double minSamples) {
        double n = samples();
        if (n < minSamples) return null;
        double p = percentile(v);
        if (Double.isNaN(p) || p < 0.9) return null;
        double top = (1 - p) * 100;
        String share = top <= 0.001 ? "higher than all" : "higher than " + trim(String.format(Locale.ROOT, top < 0.1 ? "%.3f" : "%.1f", 100 - top)) + "% of";
        return share + " " + String.format(Locale.ROOT, "%,d", Math.round(n)) + " " + what + " on this server";
    }

    private static String trim(String s) {
        if (s.indexOf('.') < 0) return s;
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /** Compact text form for saving: comma-separated counts. */
    public synchronized String save() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < counts.length; i++) {
            if (i > 0) b.append(',');
            double c = counts[i];
            b.append(c == Math.rint(c) ? Long.toString((long) c) : String.format(Locale.ROOT, "%.3f", c));
        }
        return b.toString();
    }

    /** Restores {@link #save()} output; ignored (returns false) when the bin count differs. */
    public synchronized boolean load(String s) {
        if (s == null || s.isEmpty()) return false;
        String[] p = s.split(",");
        if (p.length != counts.length) return false;
        total = 0;
        for (int i = 0; i < p.length; i++) {
            counts[i] = Double.parseDouble(p[i]);
            total += counts[i];
        }
        return true;
    }
}
