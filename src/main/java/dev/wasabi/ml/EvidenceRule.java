package dev.wasabi.ml;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns a player's stream of window scores into one decision by accumulating evidence (a CUSUM test).
 * <p>
 * Each window's raw model score (log-odds) is first calibrated with Platt scaling, fitted on scores of players the
 * model never saw and with both classes weighted equally, so the calibrated log-odds are an estimate of the
 * log-likelihood ratio "how much more likely is this window from a cheater than from a legit player". The ratio is
 * capped (one window can never decide alone), a drift allowance {@code k} is subtracted, and the running sum, floored
 * at zero, is compared to {@code h}:
 * <pre>  S = max(0, S + min(cap, max(-cap, llr)) - k)      flag when S &gt; h</pre>
 * Legit players hover at zero however long they play (the drift pulls them down), while a cheater whose windows are
 * only moderately suspicious still climbs steadily: the "2 of 4 windows over a threshold" rule throws that away.
 * {@code h} is chosen from legit players the model never saw (their highest S plus a margin).
 */
public final class EvidenceRule {

    /** Defaults for new rules (drift allowance and per-window cap), chosen by the experiment in report.md. */
    public static double defaultK = 1.0, defaultCap = 4.0;

    public double plattA = 1, plattB = 0;
    public double k = defaultK, cap = defaultCap, h = 8.0;

    /** Calibrated log-likelihood ratio of one window from its raw model log-odds. */
    public double llr(double logit) {
        return plattA * logit + plattB;
    }

    /** Calibrated probability that a window is from a cheater (equal priors). */
    public double probability(double logit) {
        return 1 / (1 + Math.exp(-llr(logit)));
    }

    public double step(double s, double logit) {
        double l = Math.max(-cap, Math.min(cap, llr(logit)));
        return Math.max(0, s + l - k);
    }

    /** Highest S reached over a sequence of raw log-odds. */
    public double peak(List<Double> logits) {
        double s = 0, peak = 0;
        for (double v : logits) {
            s = step(s, v);
            peak = Math.max(peak, s);
        }
        return peak;
    }

    /** Index of the window at which the rule first fires, or -1. */
    public int firstFlag(List<Double> logits) {
        double s = 0;
        for (int i = 0; i < logits.size(); i++) {
            s = step(s, logits.get(i));
            if (s > h) return i;
        }
        return -1;
    }

    /**
     * Fits {@code plattA, plattB} by Newton's method on logistic loss with both classes weighted equally (so the
     * result is a likelihood ratio, independent of how many cheaters happened to be in the data).
     */
    public void fitPlatt(double[] logits, int[] y) {
        double np = 0, nn = 0;
        for (int v : y) if (v == 1) np++; else nn++;
        if (np == 0 || nn == 0) return;
        double wp = 0.5 / np, wn = 0.5 / nn;
        double a = 1, b = 0;
        for (int it = 0; it < 50; it++) {
            double ga = 0, gb = 0, haa = 1e-9, hab = 0, hbb = 1e-9;
            for (int i = 0; i < logits.length; i++) {
                double w = y[i] == 1 ? wp : wn;
                double p = 1 / (1 + Math.exp(-(a * logits[i] + b)));
                double e = (p - y[i]) * w, q = p * (1 - p) * w;
                ga += e * logits[i];
                gb += e;
                haa += q * logits[i] * logits[i];
                hab += q * logits[i];
                hbb += q;
            }
            // small ridge keeps the step finite when the classes separate perfectly
            haa += 1e-4;
            hbb += 1e-4;
            double det = haa * hbb - hab * hab;
            if (det <= 0) break;
            double da = (hbb * ga - hab * gb) / det, db = (haa * gb - hab * ga) / det;
            a -= da;
            b -= db;
            if (Math.abs(da) + Math.abs(db) < 1e-9) break;
        }
        // perfect separation would drive the slope to infinity; a bounded slope keeps the evidence honest
        plattA = Math.max(0.05, Math.min(3, a));
        plattB = Math.max(-20, Math.min(20, b));
    }

    public void toMeta(Map<String, String> meta) {
        meta.put("evidence-platt-a", fmt(plattA));
        meta.put("evidence-platt-b", fmt(plattB));
        meta.put("evidence-k", fmt(k));
        meta.put("evidence-cap", fmt(cap));
        meta.put("evidence-h", fmt(h));
    }

    /** The rule stored in a model, or null for models trained before it existed. */
    public static EvidenceRule fromModel(GradientBoosting m) {
        if (m == null || !m.meta.containsKey("evidence-h")) return null;
        EvidenceRule r = new EvidenceRule();
        r.plattA = m.metaDouble("evidence-platt-a", 1);
        r.plattB = m.metaDouble("evidence-platt-b", 0);
        r.k = m.metaDouble("evidence-k", 1);
        r.cap = m.metaDouble("evidence-cap", 4);
        r.h = m.metaDouble("evidence-h", 8);
        return r;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.6g", v);
    }
}
