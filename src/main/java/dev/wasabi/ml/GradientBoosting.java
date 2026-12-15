package dev.wasabi.ml;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Gradient boosted decision trees for binary classification (logistic loss), written from scratch so Wasabi stays
 * dependency free. Features are bucketed into quantile bins once, trees are grown depth-first on bin histograms with
 * second-order (Newton) leaf values and L2 regularisation, and each tree sees a random subsample of the rows.
 * <p>
 * A trained model is immutable and thread-safe to evaluate; {@link #predict} costs a few hundred comparisons.
 */
public final class GradientBoosting {

    /** Training settings. */
    public static final class Params {
        public int trees = 200;
        public int depth = 3;
        public double learningRate = 0.1;
        public int minLeaf = 20;
        public int bins = 32;
        public double subsample = 0.8;
        /** Share of features each tree may split on (1 = all). Below 1 the model cannot lean on one feature alone. */
        public double colsample = 1.0;
        public double lambda = 1.0;
        public long seed = 1;
    }

    private static final class Tree {
        final int[] feature;     // -1 = leaf
        final double[] threshold;
        final int[] left, right;
        final double[] value;

        Tree(int[] feature, double[] threshold, int[] left, int[] right, double[] value) {
            this.feature = feature;
            this.threshold = threshold;
            this.left = left;
            this.right = right;
            this.value = value;
        }

        double eval(double[] x) {
            int node = 0;
            while (feature[node] >= 0) node = x[feature[node]] <= threshold[node] ? left[node] : right[node];
            return value[node];
        }
    }

    private final int features;
    private final double base;
    private final double learningRate;
    private final List<Tree> trees;
    private final double[] gain;
    /** Free-form metadata saved with the model (training date, metrics, threshold). */
    public final Map<String, String> meta = new LinkedHashMap<String, String>();

    private GradientBoosting(int features, double base, double learningRate, List<Tree> trees, double[] gain) {
        this.features = features;
        this.base = base;
        this.learningRate = learningRate;
        this.trees = trees;
        this.gain = gain;
    }

    public int featureCount() {
        return features;
    }

    public int treeCount() {
        return trees.size();
    }

    /** Probability (0..1) that the vector belongs to the positive class. */
    public double predict(double[] x) {
        return 1.0 / (1.0 + Math.exp(-predictLogit(x)));
    }

    /** The raw score (log-odds) behind {@link #predict}. */
    public double predictLogit(double[] x) {
        double raw = base;
        for (Tree t : trees) raw += learningRate * t.eval(x);
        return raw;
    }

    /** Total split gain per feature, normalised to sum to 1. */
    public double[] importance() {
        double sum = 0;
        for (double g : gain) sum += g;
        double[] out = new double[gain.length];
        for (int i = 0; i < gain.length; i++) out[i] = sum > 0 ? gain[i] / sum : 0;
        return out;
    }

    public double metaDouble(String key, double def) {
        String v = meta.get(key);
        if (v == null) return def;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /**
     * Trains on rows {@code x} with labels {@code y} (0 / 1) and per-row weights {@code w} (class balancing).
     */
    public static GradientBoosting train(double[][] x, int[] y, double[] w, Params p) {
        int n = x.length, f = n == 0 ? 0 : x[0].length;
        if (n == 0) throw new IllegalArgumentException("no training rows");
        // quantile bin edges per feature
        double[][] edges = new double[f][];
        byte[][] bin = new byte[f][n];
        int bins = Math.max(2, Math.min(127, p.bins));
        double[] col = new double[n];
        for (int j = 0; j < f; j++) {
            for (int i = 0; i < n; i++) col[i] = x[i][j];
            double[] sorted = col.clone();
            Arrays.sort(sorted);
            List<Double> e = new ArrayList<Double>();
            for (int b = 1; b < bins; b++) {
                double v = sorted[(int) ((long) b * (n - 1) / bins)];
                if (e.isEmpty() || v > e.get(e.size() - 1)) e.add(v);
            }
            edges[j] = new double[e.size()];
            for (int k = 0; k < e.size(); k++) edges[j][k] = e.get(k);
            for (int i = 0; i < n; i++) {
                int k = Arrays.binarySearch(edges[j], col[i]);
                bin[j][i] = (byte) (k >= 0 ? k : -k - 1); // values <= edge k fall in bin k
            }
        }
        double pos = 0, all = 0;
        for (int i = 0; i < n; i++) {
            pos += w[i] * y[i];
            all += w[i];
        }
        double prior = Math.min(1 - 1e-6, Math.max(1e-6, pos / all));
        double base = Math.log(prior / (1 - prior));
        double[] raw = new double[n];
        Arrays.fill(raw, base);
        double[] g = new double[n], h = new double[n];
        double[] gain = new double[f];
        List<Tree> trees = new ArrayList<Tree>();
        Random rnd = new Random(p.seed);
        int[] rows = new int[n];
        for (int t = 0; t < p.trees; t++) {
            int m = 0;
            for (int i = 0; i < n; i++) {
                double pr = 1.0 / (1.0 + Math.exp(-raw[i]));
                g[i] = (pr - y[i]) * w[i];
                h[i] = Math.max(1e-6, pr * (1 - pr)) * w[i];
                if (rnd.nextDouble() < p.subsample) rows[m++] = i;
            }
            boolean[] allowed = new boolean[f];
            int on = 0;
            for (int j = 0; j < f; j++) if (allowed[j] = p.colsample >= 1 || rnd.nextDouble() < p.colsample) on++;
            if (on == 0) allowed[rnd.nextInt(f)] = true;
            Builder b = new Builder(bin, edges, g, h, p, gain, allowed);
            b.grow(Arrays.copyOf(rows, m), m, 0);
            Tree tree = b.build();
            trees.add(tree);
            for (int i = 0; i < n; i++) raw[i] += p.learningRate * tree.eval(x[i]);
        }
        return new GradientBoosting(f, base, p.learningRate, trees, gain);
    }

    private static final class Builder {
        final byte[][] bin;
        final double[][] edges;
        final double[] g, h, gain;
        final Params p;
        final boolean[] allowed;
        final List<int[]> nodes = new ArrayList<int[]>();   // {feature, left, right}
        final List<double[]> data = new ArrayList<double[]>(); // {threshold, value}

        Builder(byte[][] bin, double[][] edges, double[] g, double[] h, Params p, double[] gain, boolean[] allowed) {
            this.allowed = allowed;
            this.bin = bin;
            this.edges = edges;
            this.g = g;
            this.h = h;
            this.p = p;
            this.gain = gain;
        }

        int grow(int[] rows, int m, int depth) {
            int id = nodes.size();
            nodes.add(new int[]{-1, -1, -1});
            double G = 0, H = 0;
            for (int i = 0; i < m; i++) {
                G += g[rows[i]];
                H += h[rows[i]];
            }
            data.add(new double[]{0, -G / (H + p.lambda)});
            if (depth >= p.depth || m < 2 * p.minLeaf) return id;
            double parent = G * G / (H + p.lambda);
            double bestGain = 1e-9;
            int bestF = -1, bestBin = -1;
            for (int j = 0; j < bin.length; j++) {
                int nb = edges[j].length + 1;
                if (nb < 2 || !allowed[j]) continue;
                double[] hg = new double[nb], hh = new double[nb];
                int[] hc = new int[nb];
                byte[] bj = bin[j];
                for (int i = 0; i < m; i++) {
                    int r = rows[i], k = bj[r];
                    hg[k] += g[r];
                    hh[k] += h[r];
                    hc[k]++;
                }
                double gl = 0, hl = 0;
                int cl = 0;
                for (int k = 0; k < nb - 1; k++) {
                    gl += hg[k];
                    hl += hh[k];
                    cl += hc[k];
                    int cr = m - cl;
                    if (cl < p.minLeaf || cr < p.minLeaf) continue;
                    double gr = G - gl, hr = H - hl;
                    double sg = gl * gl / (hl + p.lambda) + gr * gr / (hr + p.lambda) - parent;
                    if (sg > bestGain) {
                        bestGain = sg;
                        bestF = j;
                        bestBin = k;
                    }
                }
            }
            if (bestF < 0) return id;
            gain[bestF] += bestGain;
            int[] l = new int[m], r = new int[m];
            int lc = 0, rc = 0;
            for (int i = 0; i < m; i++) {
                int row = rows[i];
                if (bin[bestF][row] <= bestBin) l[lc++] = row;
                else r[rc++] = row;
            }
            nodes.get(id)[0] = bestF;
            data.get(id)[0] = edges[bestF][bestBin];
            int left = grow(l, lc, depth + 1);
            int right = grow(r, rc, depth + 1);
            nodes.get(id)[1] = left;
            nodes.get(id)[2] = right;
            return id;
        }

        Tree build() {
            int c = nodes.size();
            int[] fe = new int[c], le = new int[c], ri = new int[c];
            double[] th = new double[c], va = new double[c];
            for (int i = 0; i < c; i++) {
                fe[i] = nodes.get(i)[0];
                le[i] = nodes.get(i)[1];
                ri[i] = nodes.get(i)[2];
                th[i] = data.get(i)[0];
                va[i] = data.get(i)[1];
            }
            return new Tree(fe, th, le, ri, va);
        }
    }

    /** Area under the ROC curve of scores against labels (0.5 = guessing, 1 = perfect). */
    public static double auc(double[] score, int[] y) {
        int n = score.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        final double[] s = score;
        Arrays.sort(idx, (a, b) -> Double.compare(s[a], s[b]));
        double rankSum = 0;
        long pos = 0;
        int i = 0;
        while (i < n) {
            int j = i;
            while (j + 1 < n && score[idx[j + 1]] == score[idx[i]]) j++;
            double avgRank = (i + j) / 2.0 + 1;
            for (int k = i; k <= j; k++) if (y[idx[k]] == 1) {
                rankSum += avgRank;
                pos++;
            }
            i = j + 1;
        }
        long neg = n - pos;
        if (pos == 0 || neg == 0) return Double.NaN;
        return (rankSum - pos * (pos + 1) / 2.0) / (pos * (double) neg);
    }

    /** The model as text (the format of model files; also what the Wasabi network signs and serves). */
    public String toText() {
        StringBuilder out = new StringBuilder(64 * 1024);
        out.append("wasabi-gbdt 1\n");
        out.append("features ").append(features).append('\n');
        out.append("base ").append(base).append('\n');
        out.append("rate ").append(learningRate).append('\n');
        for (Map.Entry<String, String> e : meta.entrySet()) {
            out.append("meta ").append(e.getKey()).append(' ').append(e.getValue().replace('\n', ' ').replace('\r', ' ')).append('\n');
        }
        out.append("gain");
        for (double v : gain) out.append(' ').append(v);
        out.append('\n');
        out.append("trees ").append(trees.size()).append('\n');
        for (Tree t : trees) {
            out.append("tree ").append(t.feature.length).append('\n');
            for (int i = 0; i < t.feature.length; i++) {
                out.append(t.feature[i]).append(' ').append(Double.toString(t.threshold[i])).append(' ').append(t.left[i]).append(' ')
                        .append(t.right[i]).append(' ').append(Double.toString(t.value[i])).append('\n');
            }
        }
        return out.toString();
    }

    public void save(File file) throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            out.write(toText());
        }
        if (file.exists() && !file.delete()) throw new IOException("could not replace " + file);
        if (!tmp.renameTo(file)) throw new IOException("could not rename " + tmp + " to " + file);
    }

    public static GradientBoosting load(File file) throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            return read(in, file.getName());
        }
    }

    /** Parses {@link #toText()} output. */
    public static GradientBoosting fromText(String text) throws IOException {
        return read(new BufferedReader(new java.io.StringReader(text)), "model");
    }

    private static GradientBoosting read(BufferedReader in, String name) throws IOException {
        try {
            String head = in.readLine();
            if (!"wasabi-gbdt 1".equals(head)) throw new IOException("not a Wasabi model: " + head);
            int features = Integer.parseInt(value(in.readLine(), "features"));
            double base = Double.parseDouble(value(in.readLine(), "base"));
            double rate = Double.parseDouble(value(in.readLine(), "rate"));
            Map<String, String> meta = new LinkedHashMap<String, String>();
            String line;
            double[] gain = new double[features];
            while ((line = in.readLine()) != null && !line.startsWith("trees ")) {
                if (line.startsWith("meta ")) {
                    String[] kv = line.substring(5).split(" ", 2);
                    meta.put(kv[0], kv.length > 1 ? kv[1] : "");
                } else if (line.startsWith("gain")) {
                    String[] parts = line.trim().split(" ");
                    for (int i = 1; i < parts.length && i - 1 < features; i++) gain[i - 1] = Double.parseDouble(parts[i]);
                }
            }
            if (line == null) throw new IOException("model has no trees");
            int count = Integer.parseInt(value(line, "trees"));
            if (count < 0 || count > 100000) throw new IOException("implausible tree count " + count);
            List<Tree> trees = new ArrayList<Tree>(count);
            for (int t = 0; t < count; t++) {
                int c = Integer.parseInt(value(in.readLine(), "tree"));
                if (c < 1 || c > 1 << 16) throw new IOException("implausible tree size " + c);
                int[] fe = new int[c], le = new int[c], ri = new int[c];
                double[] th = new double[c], va = new double[c];
                for (int i = 0; i < c; i++) {
                    String l = in.readLine();
                    if (l == null) throw new IOException("model ends inside tree " + t);
                    String[] p = l.trim().split(" ");
                    fe[i] = Integer.parseInt(p[0]);
                    th[i] = Double.parseDouble(p[1]);
                    le[i] = Integer.parseInt(p[2]);
                    ri[i] = Integer.parseInt(p[3]);
                    va[i] = Double.parseDouble(p[4]);
                    if (fe[i] >= features) throw new IOException("tree uses feature " + fe[i] + " of " + features);
                }
                // children must point forward inside the tree, so evaluation always ends at a leaf
                for (int i = 0; i < c; i++) {
                    if (fe[i] >= 0 && (le[i] <= i || ri[i] <= i || le[i] >= c || ri[i] >= c)) throw new IOException("tree " + t + " has a bad link");
                }
                trees.add(new Tree(fe, th, le, ri, va));
            }
            GradientBoosting m = new GradientBoosting(features, base, rate, trees, gain);
            m.meta.putAll(meta);
            return m;
        } catch (RuntimeException e) {
            throw new IOException("corrupt model " + name + ": " + e.getMessage(), e);
        }
    }

    private static String value(String line, String key) throws IOException {
        if (line == null || !line.startsWith(key + " ")) throw new IOException("expected '" + key + "' but got '" + line + "'");
        return line.substring(key.length() + 1).trim();
    }
}
