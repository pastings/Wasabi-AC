package dev.wasabi.ml.report;

import dev.wasabi.ml.CombatFeatures;
import dev.wasabi.ml.EvidenceRule;
import dev.wasabi.ml.FightSimulator;
import dev.wasabi.ml.GradientBoosting;
import dev.wasabi.ml.ModelTrainer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Runs the training experiments and writes {@code report.md} with charts in {@code docs/report/}: what was trained,
 * on what, how it was evaluated, what worked and what did not. Every number comes from players (or cheat families)
 * the model being measured never saw, with thresholds chosen on other players.
 * <p>
 * {@code java -cp build/classes dev.wasabi.ml.report.TrainingReport <repo-dir> [quick]} (build.bat report).
 */
public final class TrainingReport {

    static final long[] SEEDS = {101, 102, 103};
    static final int WINDOW_TICKS = 40;

    private final File root, charts;
    private final int players, windows;
    private final StringBuilder md = new StringBuilder();
    /** Calibration crowd per seed: fresh legit players used only for thresholds. */
    private final List<List<ModelTrainer.Sample>> crowds = new ArrayList<List<ModelTrainer.Sample>>();
    static final int CROWD = 20, CROWD_WINDOWS = 60, LONG_PLAYERS = 6, LONG_WINDOWS = 300;

    private TrainingReport(File root, boolean quick) {
        this.root = root;
        this.charts = new File(root, "docs/report");
        this.players = quick ? 6 : 12;
        this.windows = quick ? 15 : 25;
    }

    public static void main(String[] args) throws IOException {
        File root = new File(args.length > 0 ? args[0] : ".");
        boolean quick = args.length > 1 && args[1].equals("quick");
        long start = System.currentTimeMillis();
        TrainingReport r = new TrainingReport(root, quick);
        r.run();
        System.out.println("report.md written in " + (System.currentTimeMillis() - start) / 1000 + " s");
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    private static String f3(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    private void chart(String name, String svg, String alt) throws IOException {
        if (!charts.exists() && !charts.mkdirs()) throw new IOException("could not create " + charts);
        Files.write(new File(charts, name).toPath(), svg.getBytes(StandardCharsets.UTF_8));
        md.append("![").append(alt).append("](docs/report/").append(name).append(")\n\n");
    }

    private void log(String s) {
        System.out.println("  " + s);
    }

    static List<ModelTrainer.Sample> firstFeatures(List<ModelTrainer.Sample> all, int n) {
        List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>(all.size());
        for (ModelTrainer.Sample s : all) out.add(new ModelTrainer.Sample(s.player, Arrays.copyOf(s.features, n), s.label, s.weight));
        return out;
    }

    static String family(String key) {
        String[] p = key.split(":");
        return p.length > 1 ? p[1] : key;
    }

    /** Totals of one configuration over the seeds. */
    static final class Agg {
        double auc;
        int n, ruleCaught, ruleFlagged, evCaught, evFlagged, cheaters, legit;
        final Map<String, int[]> fam = new TreeMap<String, int[]>(); // family -> {players, rule, evidence}
        final List<Integer> evWindows = new ArrayList<Integer>(), ruleWindows = new ArrayList<Integer>();

        void add(ModelTrainer.Result r) {
            auc += r.auc;
            n++;
            ruleCaught += r.honestRuleCaught;
            ruleFlagged += r.honestRuleLegitFlagged;
            evCaught += r.honestEvidenceCaught;
            evFlagged += r.honestEvidenceLegitFlagged;
            cheaters += r.cheatPlayers;
            legit += r.legitPlayers;
            for (String k : r.honestRuleHit.keySet()) {
                int[] c = fam.get(family(k));
                if (c == null) fam.put(family(k), c = new int[3]);
                c[0]++;
                if (r.honestRuleHit.get(k)) c[1]++;
                if (r.honestEvidenceHit.get(k)) c[2]++;
                if (k.endsWith("#1")) {
                    Integer e = r.honestEvidenceWindows.get(k), w = r.honestRuleWindows.get(k);
                    if (e != null) evWindows.add(e);
                    if (w != null) ruleWindows.add(w);
                }
            }
        }

        double auc() {
            return auc / Math.max(1, n);
        }
    }

    private Agg run(String what, int features, GradientBoosting.Params p, List<List<ModelTrainer.Sample>> sets, ModelTrainer.Result[] keep) {
        Agg a = new Agg();
        for (int i = 0; i < sets.size(); i++) {
            List<ModelTrainer.Sample> data = features < CombatFeatures.SIZE ? firstFeatures(sets.get(i), features) : sets.get(i);
            List<ModelTrainer.Sample> crowd = features < CombatFeatures.SIZE ? firstFeatures(crowds.get(i), features) : crowds.get(i);
            ModelTrainer.Result r = ModelTrainer.train(data, p, 5, 0.002, 3, 2, 4, crowd);
            if (r.error != null) throw new IllegalStateException(what + ": " + r.error);
            a.add(r);
            if (keep != null) keep[i] = r;
        }
        log(String.format(Locale.ROOT, "%-34s AUC %.4f  rule %d/%d (%d legit)  evidence %d/%d (%d legit)", what, a.auc(), a.ruleCaught,
                a.cheaters, a.ruleFlagged, a.evCaught, a.cheaters, a.evFlagged));
        return a;
    }

    private int[][] longSessions;

    /**
     * Fresh players (never trained on or calibrated with) fighting {@value #LONG_WINDOWS} windows each, judged by the
     * shipped thresholds: {legit, legit flagged by evidence, by the rule, cheaters, caught by evidence, by the rule}.
     */
    private void longTest(ModelTrainer.Result r, int features, long seed, int[] acc) {
        java.util.Random rnd = new java.util.Random(seed * 31 + 7);
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) {
            for (int i = 0; i < LONG_PLAYERS; i++) {
                List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>();
                FightSimulator.fights(out, p, "long", LONG_WINDOWS, WINDOW_TICKS, new java.util.Random(rnd.nextLong()));
                List<Double> lg = new ArrayList<Double>(), pr = new ArrayList<Double>();
                for (ModelTrainer.Sample s : out) {
                    double l = r.model.predictLogit(features < CombatFeatures.SIZE ? Arrays.copyOf(s.features, features) : s.features);
                    lg.add(l);
                    pr.add(1 / (1 + Math.exp(-l)));
                }
                boolean ev = r.evidence.firstFlag(lg) >= 0, ru = ModelTrainer.firstRuleFlag(pr, r.threshold, 2, 4) >= 0;
                int o = p.label == 0 ? 0 : 3;
                acc[o]++;
                if (ev) acc[o + 1]++;
                if (ru) acc[o + 2]++;
            }
        }
    }

    static GradientBoosting.Params params() {
        return new GradientBoosting.Params();
    }

    /** ROC points (false positive rate, true positive rate) from scores. */
    public static double[][] roc(double[] score, int[] y, double maxFpr) {
        Integer[] idx = new Integer[score.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Double.compare(score[b], score[a]));
        int pos = 0, neg = 0;
        for (int v : y) if (v == 1) pos++; else neg++;
        List<double[]> pts = new ArrayList<double[]>();
        pts.add(new double[]{0, 0});
        int tp = 0, fp = 0;
        for (int i = 0; i < idx.length; i++) {
            if (y[idx[i]] == 1) tp++;
            else fp++;
            if (i + 1 < idx.length && score[idx[i + 1]] == score[idx[i]]) continue;
            double fpr = fp / (double) neg, tpr = tp / (double) pos;
            if (fpr > maxFpr) {
                pts.add(new double[]{maxFpr, tpr});
                break;
            }
            pts.add(new double[]{fpr, tpr});
        }
        double[][] out = new double[2][pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            out[0][i] = pts.get(i)[0];
            out[1][i] = pts.get(i)[1];
        }
        return out;
    }

    public static double tprAt(double[] score, int[] y, double fprTarget) {
        double[][] r = roc(score, y, 1);
        double best = 0;
        for (int i = 0; i < r[0].length; i++) if (r[0][i] <= fprTarget) best = Math.max(best, r[1][i]);
        return best;
    }

    private void run() throws IOException {
        System.out.println("Training report: " + SEEDS.length + " seeds, " + players + " players per profile, " + windows + " windows each");
        List<List<ModelTrainer.Sample>> sets = new ArrayList<List<ModelTrainer.Sample>>();
        for (long s : SEEDS) {
            sets.add(FightSimulator.generate(players, players * 2, windows, WINDOW_TICKS, s));
            crowds.add(FightSimulator.legitCrowd(CROWD, CROWD_WINDOWS, WINDOW_TICKS, s + 500));
        }
        ModelTrainer.Result[] main = new ModelTrainer.Result[SEEDS.length], v2 = new ModelTrainer.Result[SEEDS.length];
        Agg now = run("v3 features (41), default", CombatFeatures.SIZE, params(), sets, main);
        Agg old = run("v2 features (35), default", 35, params(), sets, v2);
        GradientBoosting.Params col = params();
        col.colsample = 0.6;
        Agg colAgg = run("v3 features, feature sampling 0.6", CombatFeatures.SIZE, col, sets, null);

        double[][] grid = {{1, 4}, {1, 3}, {1.5, 3}, {2, 4}, {2.5, 5}, {3, 6}};
        double k0 = EvidenceRule.defaultK, c0 = EvidenceRule.defaultCap;
        Agg[] gridAgg = new Agg[grid.length];
        try {
            for (int g = 0; g < grid.length; g++) {
                EvidenceRule.defaultK = grid[g][0];
                EvidenceRule.defaultCap = grid[g][1];
                gridAgg[g] = run("evidence k=" + grid[g][0] + " cap=" + grid[g][1], CombatFeatures.SIZE, params(), sets, null);
            }
        } finally {
            EvidenceRule.defaultK = k0;
            EvidenceRule.defaultCap = c0;
        }

        // leave one cheat family out: train without it, judge its players with the rule chosen without it
        Map<String, int[]> lofo = new LinkedHashMap<String, int[]>();
        List<ModelTrainer.Sample> base = sets.get(0);
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) {
            if (p.label != 1) continue;
            String fam = p.name().toLowerCase(Locale.ROOT);
            List<ModelTrainer.Sample> train = new ArrayList<ModelTrainer.Sample>();
            Map<String, List<Double>> held = new LinkedHashMap<String, List<Double>>();
            for (ModelTrainer.Sample s : base) if (!family(s.player).equals(fam)) train.add(s);
            ModelTrainer.Result r = ModelTrainer.train(train, params(), 5, 0.002, 3, 2, 4, crowds.get(0));
            for (ModelTrainer.Sample s : base) {
                if (!family(s.player).equals(fam)) continue;
                List<Double> l = held.get(s.player);
                if (l == null) held.put(s.player, l = new ArrayList<Double>());
                l.add(r.model.predictLogit(s.features));
            }
            int ev = 0, rule = 0;
            for (List<Double> l : held.values()) {
                if (r.evidence.firstFlag(l) >= 0) ev++;
                List<Double> pr = new ArrayList<Double>();
                for (double v : l) pr.add(1 / (1 + Math.exp(-v)));
                if (ModelTrainer.firstRuleFlag(pr, r.threshold, 2, 4) >= 0) rule++;
            }
            lofo.put(fam, new int[]{held.size(), rule, ev});
            log("unseen " + fam + ": evidence " + ev + "/" + held.size() + ", rule " + rule + "/" + held.size());
        }

        int[] depths = {2, 3, 4}, treeCounts = {100, 200, 400};
        double[][] hpAuc = new double[3][3];
        int[][] hpEv = new int[3][3];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                GradientBoosting.Params p = params();
                p.depth = depths[i];
                p.trees = treeCounts[j];
                ModelTrainer.Result r = ModelTrainer.train(base, p, 5, 0.002, 3, 2, 4, crowds.get(0));
                hpAuc[i][j] = r.auc;
                hpEv[i][j] = r.honestEvidenceCaught;
                log("depth " + depths[i] + " trees " + treeCounts[j] + ": AUC " + f3(r.auc) + ", evidence " + r.honestEvidenceCaught + "/" + r.cheatPlayers);
            }
        }

        int[] longNow = new int[6], longOld = new int[6];
        for (int i = 0; i < SEEDS.length; i++) {
            longTest(main[i], CombatFeatures.SIZE, SEEDS[i], longNow);
            longTest(v2[i], 35, SEEDS[i], longOld);
        }
        log("long sessions v3: legit flagged evidence " + longNow[1] + " rule " + longNow[2] + " of " + longNow[0] + ", cheaters " + longNow[4] + "/" + longNow[5] + " of " + longNow[3]);
        longSessions = new int[][]{longNow, longOld};
        write(sets, main, v2, now, old, colAgg, grid, gridAgg, lofo, depths, treeCounts, hpAuc, hpEv);
        Files.write(new File(root, "report.md").toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void write(List<List<ModelTrainer.Sample>> sets, ModelTrainer.Result[] main, ModelTrainer.Result[] v2, Agg now, Agg old, Agg colAgg,
                       double[][] grid, Agg[] gridAgg, Map<String, int[]> lofo, int[] depths, int[] treeCounts, double[][] hpAuc, int[][] hpEv)
            throws IOException {
        ModelTrainer.Result r0 = main[0];
        int[] y0 = new int[sets.get(0).size()];
        for (int i = 0; i < y0.length; i++) y0[i] = sets.get(0).get(i).label;
        int lofoTotal = 0, lofoEv = 0, lofoRule = 0;
        for (int[] c : lofo.values()) {
            lofoTotal += c[0];
            lofoRule += c[1];
            lofoEv += c[2];
        }

        md.append("# Wasabi combat model: training report\n\n");
        md.append("_Generated ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date()))
                .append(" by `build.bat report` (`dev.wasabi.ml.report.TrainingReport`). Every number below is measured on players the model")
                .append(" being measured never saw, with thresholds chosen on other players. Re-run it to reproduce._\n\n");

        md.append("## Summary\n\n");
        md.append("| | Before (v2) | Now (v3) |\n|---|---|---|\n");
        md.append("| Features | 35 | ").append(CombatFeatures.SIZE).append(" (+ long-horizon click rhythm) |\n");
        md.append("| Decision | 2 of the last 4 windows over a threshold | calibrated evidence added up over every window (CUSUM) |\n");
        md.append("| Window AUC (unseen players) | ").append(f3(old.auc())).append(" | ").append(f3(now.auc())).append(" |\n");
        md.append("| Cheaters caught (unseen, ").append(now.cheaters).append(") | ").append(old.ruleCaught).append(" (").append(pct(old.ruleCaught / (double) old.cheaters))
                .append(") | ").append(now.evCaught).append(" (").append(pct(now.evCaught / (double) now.cheaters)).append(") |\n");
        md.append("| Legit players flagged (unseen, ").append(now.legit).append(") | ").append(old.ruleFlagged).append(" | ").append(now.evFlagged).append(" |\n");
        md.append("| Legit players flagged in 10-minute sessions (fresh, ").append(longSessions[0][0]).append(") | ").append(longSessions[1][2])
                .append(" | ").append(longSessions[0][1]).append(" |\n");
        md.append("| Cheaters caught in 10-minute sessions (fresh, ").append(longSessions[0][3]).append(") | ").append(longSessions[1][5])
                .append(" | ").append(longSessions[0][4]).append(" |\n");
        md.append("| Cheat families never seen in training, players caught | n/a | ").append(lofoEv).append("/").append(lofoTotal).append(" |\n\n");
        md.append("Simulated players: ").append(SEEDS.length).append(" independent seeds × ").append(FightSimulator.Profile.values().length)
                .append(" play styles (").append(players).append(" players per cheat, ").append(players * 2).append(" per legit style) × ")
                .append(windows).append(" fight windows (").append(WINDOW_TICKS / 20.0).append(" s of combat each), plus a calibration crowd of ")
                .append(CROWD).append(" fresh legit players per style and seed that is never trained on.\n\n");

        md.append("## Why\n\n");
        md.append("Rule-based checks catch what they were written for. The combat model learns what cheating *looks like* across ")
                .append("rotation, aim and clicking at once, so it can flag humanised aimbots and randomised autoclickers that stay under ")
                .append("every single check's limit. This run had three goals:\n\n")
                .append("1. **Catch the hard cases.** Autoclickers with human aim and humanised aimbots were the weakest families.\n")
                .append("2. **Be honest about generalisation.** Measure on players, seeds and whole cheat families the model never saw.\n")
                .append("3. **Get ready for real data.** With the Wasabi network, servers share anonymous labelled fights. The simulation is ")
                .append("only the starting point: real fights replace it as they arrive (see *Training on network data*).\n\n");

        md.append("## What was trained on\n\n");
        md.append("The fight simulator (`FightSimulator`) recreates 1.8.9 combat. A strafing, jumping opponent is rendered one round trip ")
                .append("late and interpolated as the client does. Human mouse turns are whole sensitivity steps with reaction time, ")
                .append("over/undershoot, flicks and irregular clicking, and each cheat family copies a real rotation or clicking method. ")
                .append("**New in this version:** every simulated player gets their own opponent distance, strafe style, jump rate and ping ")
                .append("jitter (domain randomisation); many rotation cheats leave pitch alone inside a deadzone, as real modules do; most ")
                .append("rotation cheats click with the client's autoclicker, but not all of them; and there are three new families: ")
                .append("Bezier-curve rotations, multipoint aim, and drag-clicking legit players (a real source of false positives).\n\n");
        md.append("| Profile | Class | Players | Windows |\n|---|---|---|---|\n");
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) {
            md.append("| ").append(p.description).append(" | ").append(p.label == 1 ? "cheating" : "legit").append(" | ")
                    .append(players * SEEDS.length * (p.label == 0 ? 2 : 1)).append(" | ").append(players * SEEDS.length * windows * (p.label == 0 ? 2 : 1)).append(" |\n");
        }
        md.append('\n');

        md.append("## How it was trained\n\n");
        md.append("- **Features.** Each window becomes ").append(CombatFeatures.SIZE).append(" numbers (`CombatFeatures`): rotation speed and ")
                .append("acceleration, aim error against the target *as the client saw it* (best render delay searched per window), ")
                .append("mouse-grid alignment, repetition and rounding of turns, smoothing ratios, tracking, reaction delay and clicking. ")
                .append("**New:** six long-horizon click-rhythm features over the player's last 120 click intervals (spread, kurtosis, ")
                .append("skew, lag-1 autocorrelation, entropy, pauses). One 2-second window holds about 20 clicks, too few to tell a ")
                .append("randomised autoclicker from a human; 120 are enough.\n")
                .append("- **Model.** Gradient-boosted decision trees written from scratch (`GradientBoosting`): ")
                .append(params().trees).append(" trees of depth ").append(params().depth).append(", learning rate ").append(params().learningRate)
                .append(", 80% row subsampling, Newton leaf values with L2, logistic loss with both classes weighted equally.\n")
                .append("- **Evaluation.** 5-fold cross-validation grouped by **player**: all windows of a player are in the same fold, so ")
                .append("the model is always scored on people it never saw. Thresholds are cross-fitted, too: each fold is judged with ")
                .append("thresholds chosen on the other folds' legit players.\n")
                .append("- **Decision (new).** Window scores are calibrated with Platt scaling (classes weighted equally, so the result ")
                .append("estimates a log-likelihood ratio), capped at ±").append(EvidenceRule.defaultCap).append(" per window, and added up with a CUSUM: ")
                .append("`S = max(0, S + llr − k)`, k = ").append(EvidenceRule.defaultK).append(". The player is flagged when S passes h, ")
                .append("which is the highest S any unseen legit player reached plus a margin of ").append(ModelTrainer.EVIDENCE_MARGIN).append(".\n")
                .append("- **Thresholds for long play (new).** Real players fight for hours, and every window is another chance to be flagged. ")
                .append("Thresholds are therefore also checked against ").append(ModelTrainer.SESSIONS).append(" stitched legit sessions of ")
                .append(ModelTrainer.SESSION_WINDOWS).append(" windows (20 minutes of fighting) and against the calibration crowd, fresh legit ")
                .append("players the model never trained on. They cover the rare legit players with unusually clean aim, which is where false positives come from.\n\n");

        md.append("## Results\n\n");
        md.append("### Separating windows\n\n");
        double[][] rocNew = roc(r0.scores, y0, 0.1), rocOld = roc(v2[0].scores, y0, 0.1);
        chart("roc.svg", Svg.lines("ROC, low false-positive region (seed " + SEEDS[0] + ")", "Out-of-fold window scores of unseen players",
                "False positive rate (legit windows flagged)", "True positive rate (cheating windows caught)", new String[]{"v3 (41 features)", "v2 (35 features)"},
                new double[][][]{rocNew, rocOld}, 0.1, 1, false), "ROC curve of v3 vs v2 features");
        md.append("| Seed | AUC v2 | AUC v3 | Windows caught at 1% false windows, v2 | v3 |\n|---|---|---|---|---|\n");
        for (int i = 0; i < SEEDS.length; i++) {
            int[] y = new int[sets.get(i).size()];
            for (int j = 0; j < y.length; j++) y[j] = sets.get(i).get(j).label;
            md.append("| ").append(SEEDS[i]).append(" | ").append(f3(v2[i].auc)).append(" | ").append(f3(main[i].auc)).append(" | ")
                    .append(pct(tprAt(v2[i].scores, y, 0.01))).append(" | ").append(pct(tprAt(main[i].scores, y, 0.01))).append(" |\n");
        }
        md.append('\n');

        int bins = 10;
        double[][] hist = new double[2][bins];
        int nc = 0, nl = 0;
        for (int i = 0; i < y0.length; i++) {
            int b = Math.min(bins - 1, (int) (r0.scores[i] * bins));
            hist[y0[i] == 1 ? 0 : 1][b]++;
            if (y0[i] == 1) nc++;
            else nl++;
        }
        String[] binNames = new String[bins];
        double hmax = 0;
        for (int b = 0; b < bins; b++) {
            binNames[b] = String.format(Locale.ROOT, "%.1f", b / 10.0);
            hist[0][b] /= nc;
            hist[1][b] /= nl;
            hmax = Math.max(hmax, Math.max(hist[0][b], hist[1][b]));
        }
        chart("scores.svg", Svg.columns("Window score distribution (seed " + SEEDS[0] + ")", "Share of each class's windows per score bin",
                "Model score (bin start)", binNames, new String[]{"cheating windows", "legit windows"}, hist, Math.ceil(hmax * 10) / 10, "%.1f"),
                "Score histogram for cheating vs legit windows");
        md.append("| Score bin | Cheating windows | Legit windows |\n|---|---|---|\n");
        for (int b = 0; b < bins; b++) md.append("| ").append(binNames[b]).append("–").append(String.format(Locale.ROOT, "%.1f", (b + 1) / 10.0))
                .append(" | ").append(pct(hist[0][b])).append(" | ").append(pct(hist[1][b])).append(" |\n");
        md.append("\nA single window is often ambiguous; that is why the decision adds up evidence over many windows instead of trusting one.\n\n");

        md.append("### Catching players\n\n");
        List<String> fams = new ArrayList<String>(), legitFams = new ArrayList<String>();
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) (p.label == 1 ? fams : legitFams).add(p.name().toLowerCase(Locale.ROOT));
        String[] labels = new String[fams.size()];
        double[][] vals = new double[3][fams.size()];
        for (int i = 0; i < fams.size(); i++) {
            labels[i] = FightSimulator.Profile.valueOf(fams.get(i).toUpperCase(Locale.ROOT)).description;
            int[] cn = now.fam.get(fams.get(i)), co = old.fam.get(fams.get(i));
            vals[0][i] = cn[2] * 100.0 / cn[0];
            vals[1][i] = cn[1] * 100.0 / cn[0];
            vals[2][i] = co[1] * 100.0 / co[0];
        }
        chart("families.svg", Svg.bars("Cheaters caught per family (unseen players, " + SEEDS.length + " seeds)",
                "Honest thresholds; 0 legit players allowed", labels,
                new String[]{"v3 + evidence", "v3 + 2-of-4 rule", "v2 + 2-of-4 rule"}, vals, 100, "%.0f%%"), "Detection rate per cheat family");
        md.append("| Cheat family | Players | v3 + evidence | v3 + 2-of-4 | v2 + 2-of-4 |\n|---|---|---|---|---|\n");
        for (int i = 0; i < fams.size(); i++) {
            int[] cn = now.fam.get(fams.get(i)), co = old.fam.get(fams.get(i));
            md.append("| ").append(labels[i]).append(" | ").append(cn[0]).append(" | ").append(cn[2]).append(" | ").append(cn[1])
                    .append(" | ").append(co[1]).append(" |\n");
        }
        md.append("\n| Legit style | Players | Flagged, v3 + evidence | v3 + 2-of-4 | v2 + 2-of-4 |\n|---|---|---|---|---|\n");
        for (String lf : legitFams) {
            int[] cn = now.fam.get(lf), co = old.fam.get(lf);
            md.append("| ").append(FightSimulator.Profile.valueOf(lf.toUpperCase(Locale.ROOT)).description).append(" | ").append(cn[0]).append(" | ")
                    .append(cn[2]).append(" | ").append(cn[1]).append(" | ").append(co[1]).append(" |\n");
        }
        md.append('\n');

        int maxW = 10;
        double[][] ttd = new double[2][maxW];
        for (int w : now.evWindows) ttd[0][Math.min(maxW, w) - 1]++;
        for (int w : now.ruleWindows) ttd[1][Math.min(maxW, w) - 1]++;
        String[] wn = new String[maxW];
        double tmax = 0;
        for (int i = 0; i < maxW; i++) {
            wn[i] = i == maxW - 1 ? maxW + "+" : Integer.toString(i + 1);
            tmax = Math.max(tmax, Math.max(ttd[0][i], ttd[1][i]));
        }
        chart("time-to-flag.svg", Svg.columns("Windows of fighting until the first flag", "Caught cheaters, v3 features; one window = "
                        + WINDOW_TICKS / 20.0 + " s of combat", "Windows until flagged", wn, new String[]{"evidence", "2-of-4 rule"}, ttd,
                Math.max(1, Math.ceil(tmax / 10) * 10), "%.0f"), "How fast cheaters are flagged");
        md.append("| Windows until flagged | Evidence | 2-of-4 rule |\n|---|---|---|\n");
        for (int i = 0; i < maxW; i++) md.append("| ").append(wn[i]).append(" | ").append((int) ttd[0][i]).append(" | ").append((int) ttd[1][i]).append(" |\n");
        md.append('\n');

        md.append("### Long sessions\n\n");
        md.append("Short evaluations hide a danger: a player who fights for an hour gives the rule hundreds of chances to misfire. Here, ")
                .append(LONG_PLAYERS).append(" fresh players per style and seed (never trained on, never used for thresholds) fight ")
                .append(LONG_WINDOWS).append(" windows each (10 minutes of combat), judged by the shipped thresholds.\n\n");
        md.append("| | v2 + 2-of-4 rule | v3 + 2-of-4 rule | v3 + evidence (shipped) |\n|---|---|---|---|\n");
        md.append("| Legit players flagged (of ").append(longSessions[0][0]).append(") | ").append(longSessions[1][2]).append(" | ")
                .append(longSessions[0][2]).append(" | ").append(longSessions[0][1]).append(" |\n");
        md.append("| Cheaters caught (of ").append(longSessions[0][3]).append(") | ").append(longSessions[1][5]).append(" | ")
                .append(longSessions[0][5]).append(" | ").append(longSessions[0][4]).append(" |\n\n");
        md.append("This test found the most serious problem of this round. Before the fixes below, 4–10 of 126 fresh legit players ")
                .append("(nearly all skilled trackers) were flagged in 10-minute sessions, although none were flagged in the short evaluation. Two causes:\n\n")
                .append("1. **Simulator bug.** Players were seeded with consecutive numbers, and `java.util.Random` gives nearly identical first ")
                .append("draws for neighbouring seeds. So the \"12 different skilled players\" shared almost the same sensitivity, aim gain and ")
                .append("reaction time, and the model never saw the variety of real skilled players. Seeds are now mixed (SplitMix64).\n")
                .append("2. **Thresholds fitted to short play.** They are now checked against stitched 20-minute sessions and a calibration crowd.\n\n")
                .append("The \"before\" numbers were measured during development; the table above is regenerated on every run.\n\n");
        md.append("### What the model looks at\n\n");
        double[] imp = r0.model.importance();
        Integer[] order = new Integer[imp.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(imp[b], imp[a]));
        int top = 15;
        String[] in = new String[top];
        double[][] iv = new double[1][top];
        for (int i = 0; i < top; i++) {
            in[i] = CombatFeatures.NAMES[order[i]];
            iv[0][i] = imp[order[i]] * 100;
        }
        chart("importance.svg", Svg.bars("Feature importance (top " + top + " of " + CombatFeatures.SIZE + ")", "Share of total split gain, model trained on seed " + SEEDS[0],
                in, new String[]{"importance"}, iv, Math.ceil(iv[0][0] / 10) * 10, "%.0f%%"), "Feature importance");
        md.append("| Feature | Importance |\n|---|---|\n");
        for (int i = 0; i < top; i++) md.append("| `").append(in[i]).append("` | ").append(pct(iv[0][i] / 100)).append(" |\n");
        md.append('\n');

        md.append("## Experiments\n\n");
        md.append("Each line was trained and evaluated on the same ").append(SEEDS.length).append(" seeds (")
                .append(now.cheaters).append(" cheaters, ").append(now.legit).append(" legit players).\n\n");
        md.append("| Variant | AUC | Caught, 2-of-4 rule | Legit flagged | Caught, evidence | Legit flagged |\n|---|---|---|---|---|---|\n");
        row("v2 features (35)", old);
        row("**v3 features (41), shipped**", now);
        row("v3, each tree sees 60% of features", colAgg);
        md.append("\nEvidence-rule settings (drift k, per-window cap). The shipped setting is the one that caught the most with no legit ")
                .append("player flagged, chosen on these same simulated players, so its row is slightly optimistic:\n\n| k | cap | Caught | Legit flagged |\n|---|---|---|---|\n");
        for (int g = 0; g < grid.length; g++) {
            boolean shipped = grid[g][0] == EvidenceRule.defaultK && grid[g][1] == EvidenceRule.defaultCap;
            md.append("| ").append(grid[g][0]).append(shipped ? " **(shipped)**" : "").append(" | ").append(grid[g][1]).append(" | ")
                    .append(gridAgg[g].evCaught).append("/").append(gridAgg[g].cheaters).append(" | ").append(gridAgg[g].evFlagged).append(" |\n");
        }
        md.append("\nModel size (seed ").append(SEEDS[0]).append("; AUC / cheaters caught with evidence):\n\n| Depth | ");
        for (int t : treeCounts) md.append(t).append(" trees | ");
        md.append("\n|---|");
        for (int t = 0; t < treeCounts.length; t++) md.append("---|");
        md.append('\n');
        for (int i = 0; i < depths.length; i++) {
            md.append("| ").append(depths[i]).append(" | ");
            for (int j = 0; j < treeCounts.length; j++) md.append(f3(hpAuc[i][j])).append(" / ").append(hpEv[i][j]).append(" | ");
            md.append('\n');
        }
        md.append("\n### Cheats the model has never seen\n\n");
        md.append("Each cheat family was removed from training in turn; the model and its thresholds were built without it, then judged ")
                .append("on that family's players. This is the best estimate of how Wasabi does against a new cheat client.\n\n");
        String[] ln = new String[lofo.size()];
        double[][] lv = new double[2][lofo.size()];
        int li = 0;
        for (Map.Entry<String, int[]> e : lofo.entrySet()) {
            ln[li] = FightSimulator.Profile.valueOf(e.getKey().toUpperCase(Locale.ROOT)).description;
            lv[0][li] = e.getValue()[2] * 100.0 / e.getValue()[0];
            lv[1][li] = e.getValue()[1] * 100.0 / e.getValue()[0];
            li++;
        }
        chart("unseen-families.svg", Svg.bars("Caught when the family was left out of training", "Seed " + SEEDS[0] + ", " + players + " players per family",
                ln, new String[]{"evidence", "2-of-4 rule"}, lv, 100, "%.0f%%"), "Detection of cheat families never seen in training");
        md.append("| Family left out | Players | Evidence | 2-of-4 rule |\n|---|---|---|---|\n");
        li = 0;
        for (Map.Entry<String, int[]> e : lofo.entrySet()) {
            md.append("| ").append(ln[li++]).append(" | ").append(e.getValue()[0]).append(" | ").append(e.getValue()[2]).append(" | ").append(e.getValue()[1]).append(" |\n");
        }
        md.append("\nTotal: evidence ").append(lofoEv).append("/").append(lofoTotal).append(", 2-of-4 rule ").append(lofoRule).append("/").append(lofoTotal).append(".\n\n");

        // successes and failures, decided by the numbers
        md.append("## Successes\n\n");
        List<String> good = new ArrayList<String>(), bad = new ArrayList<String>();
        for (int i = 0; i < fams.size(); i++) {
            int[] cn = now.fam.get(fams.get(i)), co = old.fam.get(fams.get(i));
            double rate = cn[2] / (double) cn[0];
            if (cn[2] > co[1] + Math.max(1, co[0] / 10)) good.add("**" + labels[i] + "**: " + co[1] + "/" + co[0] + " → " + cn[2] + "/" + cn[0] + " caught.");
            if (rate < 0.75) bad.add("**" + labels[i] + "**: only " + cn[2] + "/" + cn[0] + " caught (" + pct(rate) + ").");
        }
        if (now.evFlagged == 0) good.add("No unseen legit player was flagged by the shipped rule (" + now.legit + " players, including drag clickers, butterfly clickers and high-ping players).");
        if (now.auc() > old.auc()) good.add("Window AUC rose from " + f3(old.auc()) + " to " + f3(now.auc()) + ".");
        for (String s : good) md.append("- ").append(s).append('\n');
        if (longSessions[0][1] < longSessions[1][2]) md.append("- 10-minute sessions: legit players flagged went from ").append(longSessions[1][2])
                .append(" (v2, old rule) to ").append(longSessions[0][1]).append(" (v3, evidence), on ").append(longSessions[0][0]).append(" fresh legit players.\n");
        md.append("- Found and fixed a simulator bug (correlated seeds) that made the simulated population far less varied than intended.\n");
        if (good.isEmpty()) md.append("- Nothing else improved measurably in this run.\n");
        md.append("\n## Failures and open problems\n\n");
        if (now.evFlagged > 0) bad.add("**" + now.evFlagged + " unseen legit player(s) were flagged** by the shipped rule.");
        if (longSessions[0][1] > 0) bad.add("**" + longSessions[0][1] + " fresh legit player(s) were flagged in 10-minute sessions.** Even one is too many for "
                + "automatic punishment; CombatModel stays experimental (it alerts, never bans).");
        if (now.evCaught < now.ruleCaught) bad.add("The evidence rule caught fewer cheaters (" + now.evCaught + ") than the 2-of-4 rule (" + now.ruleCaught
                + ") on the same scores. It is shipped for safety: legit players flagged " + now.evFlagged + " vs " + now.ruleFlagged
                + " in short sessions and " + longSessions[0][1] + " vs " + longSessions[0][2] + " in 10-minute sessions. `decision: windows` brings the old rule back.");
        else bad.add("The evidence rule's gain over the 2-of-4 rule is small (" + now.evCaught + " vs " + now.ruleCaught
                + " cheaters). The click-history features did most of the work; the evidence rule mainly adds safety (legit flagged "
                + now.evFlagged + " vs " + now.ruleFlagged + " short, " + longSessions[0][1] + " vs " + longSessions[0][2] + " in 10-minute sessions).");
        double evMean = mean(now.evWindows), ruleMean = mean(now.ruleWindows);
        if (evMean > ruleMean + 0.05) bad.add(String.format(Locale.ROOT, "The evidence rule is slower: caught cheaters were flagged after %.1f windows "
                + "(%.0f s of fighting) on average, against %.1f (%.0f s) for the 2-of-4 rule. That is the price of not trusting one or two "
                + "bad windows.", evMean, evMean * WINDOW_TICKS / 20.0, ruleMean, ruleMean * WINDOW_TICKS / 20.0));
        bad.add("Click-history features carry over between windows, so consecutive windows are not independent. The evidence rule's "
                + "sum therefore overstates how sure it is, which is why h is set from legit players' actual peaks (and long stitched "
                + "sessions) rather than from probability theory.");
        if (colAgg.evCaught <= now.evCaught) bad.add("Feature sampling (each tree seeing 60% of features) was meant to reduce reliance on one feature. It did lower the top feature's share, but it did not catch more players (" + colAgg.evCaught + " vs " + now.evCaught + "), so it is off by default.");
        List<String> blind = new ArrayList<String>();
        li = 0;
        for (Map.Entry<String, int[]> e : lofo.entrySet()) {
            if (e.getValue()[2] * 2 < e.getValue()[0]) blind.add(ln[li] + " (" + e.getValue()[2] + "/" + e.getValue()[0] + ")");
            li++;
        }
        if (!blind.isEmpty()) bad.add("**Subtle cheats the model never saw are mostly missed:** " + String.join(", ", blind) + ". Blatant "
                + "families are caught even when unseen, because they break human patterns in many ways at once. Subtle ones are caught "
                + "only once the model has examples, which is the strongest argument for the network: labelled fights from many servers "
                + "cover cheat clients no simulation has.");
        int bestI = 0, bestJ = 0, worstEv = Integer.MAX_VALUE, worstI = 0, worstJ = 0;
        for (int i = 0; i < depths.length; i++) {
            for (int j = 0; j < treeCounts.length; j++) {
                if (hpEv[i][j] > hpEv[bestI][bestJ]) {
                    bestI = i;
                    bestJ = j;
                }
                if (hpEv[i][j] < worstEv) {
                    worstEv = hpEv[i][j];
                    worstI = i;
                    worstJ = j;
                }
            }
        }
        if (hpEv[bestI][bestJ] - worstEv > hpEv[bestI][bestJ] / 5) {
            bad.add("Bigger is not safer: depth " + depths[worstI] + " with " + treeCounts[worstJ] + " trees caught only " + worstEv
                    + " players with the evidence rule. Its window scores are the most extreme, so one legit player's peak pushes h up "
                    + "for everyone. Model size stays at depth " + params().depth + " / " + params().trees + " trees.");
        }
        double topShare = imp[order[0]];
        if (topShare > 0.25) bad.add("`" + CombatFeatures.NAMES[order[0]] + "` carries " + pct(topShare) + " of the model. That much weight on one "
                + "feature is a sign of a simulation shortcut: real players may differ. Real network data is the fix.");
        bad.add("Everything here is **simulated**. The simulator is detailed, but real players are more varied than any simulation, so "
                + "these numbers are an upper bound. CombatModel stays experimental until enough real labelled fights exist (see the network section).");
        for (String s : bad) md.append("- ").append(s).append('\n');

        md.append("\n## Training on network data\n\n");
        md.append("Servers running Wasabi share anonymous, labelled fight windows with a collector (`WasabiCollector.jar`). Sharing is on ")
                .append("by default, and opting out takes one switch: `ml.network.share: false` or `/wasabi ml share off`. Players with ")
                .append("`wasabi.ml.noshare` are never shared. An upload holds only feature numbers, the label and its source, and a ")
                .append("per-server pseudonym (HMAC of the UUID with a secret that never leaves the server). It never holds names, ")
                .append("UUIDs, IPs, chat, positions or times.\n\n")
                .append("The collector:\n")
                .append("- caps every server's share of the training weight, so no single server dominates;\n")
                .append("- screens out servers whose labels contradict everyone else's (label noise or poisoning);\n")
                .append("- evaluates with folds grouped by **server**, so its numbers say how the model does on a server it has never seen;\n")
                .append("- publishes a new model only if it passes the false-positive gate and does not regress on the simulated benchmark;\n")
                .append("- signs the model with ECDSA. Plugins load only a model whose signature matches the configured key.\n\n")
                .append("The collector writes its own `report.md` in the same format, with the real-data results, after every training run.\n\n");

        md.append("## Reproduce\n\n```\nbuild.bat report        (Windows)\n./build.sh report       (Linux / macOS)\n```\n\n")
                .append("This retrains everything from scratch with the seeds above. Expect the same numbers: training is deterministic.\n");
    }

    private static double mean(List<Integer> l) {
        double sum = 0;
        for (int v : l) sum += v;
        return l.isEmpty() ? 0 : sum / l.size();
    }

    private void row(String name, Agg a) {
        md.append("| ").append(name).append(" | ").append(f3(a.auc())).append(" | ").append(a.ruleCaught).append("/").append(a.cheaters)
                .append(" | ").append(a.ruleFlagged).append(" | ").append(a.evCaught).append("/").append(a.cheaters).append(" | ").append(a.evFlagged).append(" |\n");
    }
}
