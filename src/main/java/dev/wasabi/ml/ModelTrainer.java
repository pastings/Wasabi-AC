package dev.wasabi.ml;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Trains and honestly evaluates the combat model.
 * <p>
 * Windows of one player are strongly alike, so evaluation is <b>grouped by player</b>: every fold holds out whole
 * players, and the reported numbers come from players the model never saw. The alert threshold is chosen from those
 * held-out scores so that at most {@code targetFalsePositiveRate} of legit windows would score above it; the model is
 * then retrained on everything. Player-level numbers count a player as flagged when at least {@code minWindows} of
 * their windows score above the threshold (how the CombatModel check decides).
 */
public final class ModelTrainer {

    public static final class Sample {
        public final String player;
        public final double[] features;
        public final int label;
        /** Training weight relative to other windows of the same class (real fights 1, simulated fights less). */
        public final double weight;
        /**
         * Evaluation group: folds hold out whole groups. The player by default; the server for network data, so the
         * numbers say how the model does on a server it has never seen.
         */
        public final String group;

        public Sample(String player, double[] features, int label) {
            this(player, features, label, 1.0);
        }

        public Sample(String player, double[] features, int label, double weight) {
            this(player, features, label, weight, player);
        }

        public Sample(String player, double[] features, int label, double weight, String group) {
            this.group = group;
            this.weight = weight;
            this.player = player;
            this.features = features;
            this.label = label;
        }
    }

    public static final class Result {
        public GradientBoosting model;
        /** threshold = max(windowThreshold, ruleThreshold). */
        public double windowThreshold, ruleThreshold;
        public double auc = Double.NaN, threshold, windowRecall, windowFalsePositiveRate;
        public int cheatWindows, legitWindows, cheatPlayers, legitPlayers, cheatPlayersCaught, legitPlayersFlagged;
        public String error;
        /** Out-of-fold score of every sample, in input order. */
        public double[] scores;
        /** The same player numbers for real players only (ids not starting with "sim:"); -1 when there are none. */
        public int realCheatPlayers, realLegitPlayers, realCheatPlayersCaught = -1, realLegitPlayersFlagged = -1;
        /** Out-of-fold raw log-odds of every sample, in input order. */
        public double[] logits;
        /** Evidence accumulation (CUSUM) rule fitted on the out-of-fold scores; stored in the model's metadata. */
        public EvidenceRule evidence;
        public int evidenceCaught, evidenceLegitFlagged;
        /** Legit players used only to set thresholds (never trained on). */
        public int calibrationPlayers;
        /**
         * Honest player-level numbers: the thresholds of both rules are chosen on the legit players of the other
         * folds only, then applied to this fold's players (no player is judged by a threshold fitted to itself).
         */
        public int honestRuleCaught, honestRuleLegitFlagged, honestEvidenceCaught, honestEvidenceLegitFlagged;
        /** Per player ("id#label"): caught by the old rule / by evidence under honest thresholds, and windows needed. */
        public final Map<String, Boolean> honestRuleHit = new LinkedHashMap<String, Boolean>(), honestEvidenceHit = new LinkedHashMap<String, Boolean>();
        public final Map<String, Integer> honestRuleWindows = new LinkedHashMap<String, Integer>(), honestEvidenceWindows = new LinkedHashMap<String, Integer>();
    }

    /** Margin (in evidence units, nats) added above the highest legit evidence when choosing h. */
    public static final double EVIDENCE_MARGIN = 2.0;

    private ModelTrainer() {
    }

    public static Result train(List<Sample> samples, GradientBoosting.Params params, int folds, double targetFalsePositiveRate,
                               int minPlayersPerClass, int minWindows) {
        return train(samples, params, folds, targetFalsePositiveRate, minPlayersPerClass, minWindows, 4);
    }

    /**
     * As above, with the live flag rule: a player is flagged when {@code minWindows} of {@code ruleWindows}
     * consecutive windows score at or over the threshold. The threshold is raised until no unseen legit player would
     * be flagged by that rule (a legit player is judged on many windows, so a per-window rate alone is not enough).
     */
    public static Result train(List<Sample> samples, GradientBoosting.Params params, int folds, double targetFalsePositiveRate,
                               int minPlayersPerClass, int minWindows, int ruleWindows) {
        return train(samples, params, folds, targetFalsePositiveRate, minPlayersPerClass, minWindows, ruleWindows, null);
    }

    /**
     * As above, plus a <b>calibration crowd</b>: legit players who are never trained on. Every model (each fold's and
     * the final one) scores them, and both rules' thresholds are raised until none of them would be flagged, alone or
     * stitched into long sessions. Unlike training players, they show how fresh legit players score, including the
     * rare ones in the tail of the population (skilled trackers) that a few training players do not cover.
     */
    public static Result train(List<Sample> samples, GradientBoosting.Params params, int folds, double targetFalsePositiveRate,
                               int minPlayersPerClass, int minWindows, int ruleWindows, List<Sample> calibration) {
        Result res = new Result();
        Set<String> cheaters = new HashSet<String>(), legits = new HashSet<String>();
        for (Sample s : samples) {
            if (s.label == 1) {
                res.cheatWindows++;
                cheaters.add(s.player);
            } else {
                res.legitWindows++;
                legits.add(s.player);
            }
        }
        res.cheatPlayers = cheaters.size();
        res.legitPlayers = legits.size();
        if (cheaters.size() < minPlayersPerClass || legits.size() < minPlayersPerClass) {
            res.error = "need fights of at least " + minPlayersPerClass + " cheating and " + minPlayersPerClass
                    + " legit players (have " + cheaters.size() + " and " + legits.size() + ")";
            return res;
        }
        // assign players to folds, cheaters and legits spread evenly
        List<String> cl = new ArrayList<String>(cheaters), ll = new ArrayList<String>(legits);
        Collections.sort(cl);
        Collections.sort(ll);
        Random rnd = new Random(params.seed);
        Collections.shuffle(cl, rnd);
        Collections.shuffle(ll, rnd);
        int k = Math.max(2, Math.min(folds, Math.min(cl.size(), ll.size())));
        Map<String, Integer> fold = new HashMap<String, Integer>();
        boolean grouped = false;
        for (Sample s : samples) if (!s.group.equals(s.player)) grouped = true;
        if (grouped) {
            java.util.TreeSet<String> groups = new java.util.TreeSet<String>();
            for (Sample s : samples) groups.add(s.group);
            List<String> gl = new ArrayList<String>(groups);
            Collections.shuffle(gl, rnd);
            k = Math.max(2, Math.min(folds, gl.size()));
            Map<String, Integer> gf = new HashMap<String, Integer>();
            for (int i = 0; i < gl.size(); i++) gf.put(gl.get(i), i % k);
            for (Sample s : samples) fold.put(s.player, gf.get(s.group));
        } else {
            for (int i = 0; i < cl.size(); i++) fold.put(cl.get(i), i % k);
            for (int i = 0; i < ll.size(); i++) if (!fold.containsKey(ll.get(i))) fold.put(ll.get(i), i % k);
        }

        double[] oof = new double[samples.size()], oofLogit = new double[samples.size()];
        GradientBoosting[] foldModels = new GradientBoosting[k];
        for (int f = 0; f < k; f++) {
            List<Sample> train = new ArrayList<Sample>();
            for (Sample s : samples) if (fold.get(s.player) != f) train.add(s);
            GradientBoosting m = fit(train, params);
            foldModels[f] = m;
            for (int i = 0; i < samples.size(); i++) {
                Sample s = samples.get(i);
                if (fold.get(s.player) == f) {
                    oofLogit[i] = m.predictLogit(s.features);
                    oof[i] = 1 / (1 + Math.exp(-oofLogit[i]));
                }
            }
        }
        int[] y = new int[samples.size()];
        for (int i = 0; i < y.length; i++) y[i] = samples.get(i).label;
        res.auc = GradientBoosting.auc(oof, y);

        double[] legitScores = new double[res.legitWindows];
        int li = 0;
        for (int i = 0; i < oof.length; i++) if (y[i] == 0) legitScores[li++] = oof[i];
        Arrays.sort(legitScores);
        int allowed = (int) Math.floor(targetFalsePositiveRate * legitScores.length);
        double thr = legitScores[Math.max(0, legitScores.length - 1 - allowed)];
        res.windowThreshold = Math.min(0.999, Math.max(0.5, Math.nextUp(thr)));
        // per player, in recorded order: the score at which the live rule would first fire
        Map<String, List<Double>> seq = new LinkedHashMap<String, List<Double>>();
        for (int i = 0; i < oof.length; i++) {
            String key = samples.get(i).player + (y[i] == 1 ? "#1" : "#0");
            List<Double> l = seq.get(key);
            if (l == null) seq.put(key, l = new ArrayList<Double>());
            l.add(oof[i]);
        }
        Map<String, Double> trigger = new HashMap<String, Double>();
        double legitMax = 0;
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            double tr = triggerScore(e.getValue(), Math.max(1, minWindows), Math.max(minWindows, ruleWindows));
            trigger.put(e.getKey(), tr);
            if (e.getKey().endsWith("#0")) legitMax = Math.max(legitMax, tr);
        }
        for (List<Double> l : longSessions(seq, null, -1, params.seed)) legitMax = Math.max(legitMax, triggerScore(l, Math.max(1, minWindows), Math.max(minWindows, ruleWindows)));
        res.ruleThreshold = Math.nextUp(legitMax);
        res.threshold = Math.min(0.9999, Math.max(res.windowThreshold, res.ruleThreshold));

        int tp = 0, fp = 0;
        for (int i = 0; i < oof.length; i++) {
            boolean hit = oof[i] >= res.threshold;
            if (hit && y[i] == 1) tp++;
            if (hit && y[i] == 0) fp++;
        }
        res.scores = oof;
        java.util.Set<String> rc = new HashSet<String>(), rl = new HashSet<String>();
        for (Sample s : samples) if (!s.player.startsWith("sim:")) (s.label == 1 ? rc : rl).add(s.player);
        res.realCheatPlayers = rc.size();
        res.realLegitPlayers = rl.size();
        if (!rc.isEmpty() || !rl.isEmpty()) {
            res.realCheatPlayersCaught = 0;
            res.realLegitPlayersFlagged = 0;
        }
        res.windowRecall = tp / (double) Math.max(1, res.cheatWindows);
        res.windowFalsePositiveRate = fp / (double) Math.max(1, res.legitWindows);
        for (Map.Entry<String, Double> e : trigger.entrySet()) {
            if (e.getValue() < res.threshold) continue;
            boolean real = !e.getKey().startsWith("sim:");
            if (e.getKey().endsWith("#1")) {
                res.cheatPlayersCaught++;
                if (real) res.realCheatPlayersCaught++;
            } else {
                res.legitPlayersFlagged++;
                if (real) res.realLegitPlayersFlagged++;
            }
        }
        res.logits = oofLogit;
        Map<String, List<double[]>> calib = new LinkedHashMap<String, List<double[]>>();
        if (calibration != null) {
            for (Sample s : calibration) {
                if (s.label != 0) continue;
                List<double[]> l = calib.get(s.player);
                if (l == null) calib.put(s.player, l = new ArrayList<double[]>());
                l.add(s.features);
            }
        }
        res.calibrationPlayers = calib.size();
        int need = Math.max(1, minWindows), of = Math.max(minWindows, ruleWindows);
        evidence(res, samples, y, oofLogit, fold, k, need, of, calib, foldModels);
        res.model = fit(samples, params);
        if (!calib.isEmpty()) {
            Map<String, List<Double>> cLogit = score(res.model, calib, false), cp = score(res.model, calib, true);
            res.evidence.h = Math.max(res.evidence.h, calibratedH(res.evidence, cLogit, params.seed + 99));
            double legit = 0;
            for (List<Double> l : cp.values()) legit = Math.max(legit, triggerScore(l, need, of));
            for (List<Double> l : longSessions(cp, null, -1, params.seed + 98)) legit = Math.max(legit, triggerScore(l, need, of));
            res.ruleThreshold = Math.max(res.ruleThreshold, Math.nextUp(legit));
            res.threshold = Math.min(0.9999, Math.max(res.windowThreshold, res.ruleThreshold));
        }
        res.evidence.toMeta(res.model.meta);
        return res;
    }

    /** Each calibration player's window scores (log-odds, or probabilities), keyed "player#0". */
    static Map<String, List<Double>> score(GradientBoosting m, Map<String, List<double[]>> calib, boolean probability) {
        Map<String, List<Double>> out = new LinkedHashMap<String, List<Double>>();
        for (Map.Entry<String, List<double[]>> e : calib.entrySet()) {
            List<Double> l = new ArrayList<Double>(e.getValue().size());
            for (double[] x : e.getValue()) {
                double v = m.predictLogit(x);
                l.add(probability ? 1 / (1 + Math.exp(-v)) : v);
            }
            out.put(e.getKey() + "#0", l);
        }
        return out;
    }

    /** h covering every calibration player and stitched long sessions of them, plus the margin. */
    static double calibratedH(EvidenceRule rule, Map<String, List<Double>> logits, long seed) {
        double max = 0;
        for (List<Double> l : logits.values()) max = Math.max(max, rule.peak(l));
        for (List<Double> l : longSessions(logits, null, -1, seed)) max = Math.max(max, rule.peak(l));
        return max + EVIDENCE_MARGIN;
    }

    private static void evidence(Result res, List<Sample> samples, int[] y, double[] logit, Map<String, Integer> fold, int k,
                                 int need, int of, Map<String, List<double[]>> calib, GradientBoosting[] foldModels) {
        Map<String, List<Double>> seq = new LinkedHashMap<String, List<Double>>(), seqP = new LinkedHashMap<String, List<Double>>();
        Map<String, Integer> playerFold = new HashMap<String, Integer>();
        for (int i = 0; i < logit.length; i++) {
            String key = samples.get(i).player + (y[i] == 1 ? "#1" : "#0");
            List<Double> l = seq.get(key);
            if (l == null) {
                seq.put(key, l = new ArrayList<Double>());
                seqP.put(key, new ArrayList<Double>());
                playerFold.put(key, fold.get(samples.get(i).player));
            }
            l.add(logit[i]);
            seqP.get(key).add(1 / (1 + Math.exp(-logit[i])));
        }
        // the rule used live: fitted on every out-of-fold score
        EvidenceRule rule = new EvidenceRule();
        rule.fitPlatt(logit, y);
        rule.h = evidenceThreshold(rule, seq, null, -1);
        res.evidence = rule;
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            if (rule.peak(e.getValue()) <= rule.h) continue;
            if (e.getKey().endsWith("#1")) res.evidenceCaught++;
            else res.evidenceLegitFlagged++;
        }
        // honest numbers: thresholds (and calibration) from the other folds only
        for (int f = 0; f < k; f++) {
            List<Double> lo = new ArrayList<Double>();
            List<Integer> yo = new ArrayList<Integer>();
            for (int i = 0; i < logit.length; i++) {
                if (fold.get(samples.get(i).player) != f) {
                    lo.add(logit[i]);
                    yo.add(y[i]);
                }
            }
            double[] la = new double[lo.size()];
            int[] ya = new int[yo.size()];
            for (int i = 0; i < la.length; i++) {
                la[i] = lo.get(i);
                ya[i] = yo.get(i);
            }
            EvidenceRule r = new EvidenceRule();
            r.fitPlatt(la, ya);
            r.h = evidenceThreshold(r, seq, playerFold, f);
            double legitMax = 0;
            for (Map.Entry<String, List<Double>> e : seqP.entrySet()) {
                if (e.getKey().endsWith("#0") && playerFold.get(e.getKey()) != f) legitMax = Math.max(legitMax, triggerScore(e.getValue(), need, of));
            }
            for (List<Double> l : longSessions(seqP, playerFold, f, f + 1)) legitMax = Math.max(legitMax, triggerScore(l, need, of));
            if (!calib.isEmpty()) {
                Map<String, List<Double>> cp = score(foldModels[f], calib, true);
                for (List<Double> l : cp.values()) legitMax = Math.max(legitMax, triggerScore(l, need, of));
                for (List<Double> l : longSessions(cp, null, -1, f + 50)) legitMax = Math.max(legitMax, triggerScore(l, need, of));
                r.h = Math.max(r.h, calibratedH(r, score(foldModels[f], calib, false), f + 60));
            }
            double thr = Math.min(0.9999, Math.max(res.windowThreshold, Math.nextUp(legitMax)));
            for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
                if (playerFold.get(e.getKey()) != f) continue;
                boolean cheat = e.getKey().endsWith("#1");
                int ef = r.firstFlag(e.getValue());
                int rf = firstRuleFlag(seqP.get(e.getKey()), thr, need, of);
                res.honestEvidenceHit.put(e.getKey(), ef >= 0);
                res.honestRuleHit.put(e.getKey(), rf >= 0);
                if (ef >= 0) res.honestEvidenceWindows.put(e.getKey(), ef + 1);
                if (rf >= 0) res.honestRuleWindows.put(e.getKey(), rf + 1);
                if (ef >= 0) {
                    if (cheat) res.honestEvidenceCaught++;
                    else res.honestEvidenceLegitFlagged++;
                }
                if (rf >= 0) {
                    if (cheat) res.honestRuleCaught++;
                    else res.honestRuleLegitFlagged++;
                }
            }
        }
    }

    /** Highest legit peak (excluding fold {@code skip} when a fold map is given) plus the margin, at least 4. */
    private static double evidenceThreshold(EvidenceRule rule, Map<String, List<Double>> seq, Map<String, Integer> playerFold, int skip) {
        double max = 0;
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            if (!e.getKey().endsWith("#0")) continue;
            if (playerFold != null && playerFold.get(e.getKey()) == skip) continue;
            max = Math.max(max, rule.peak(e.getValue()));
        }
        for (List<Double> l : longSessions(seq, playerFold, skip, skip + 2)) max = Math.max(max, rule.peak(l));
        return Math.max(4, max + EVIDENCE_MARGIN);
    }

    /** Windows in one stitched legit session (600 x 2 s = 20 minutes of fighting) and sessions per calibration. */
    public static final int SESSION_WINDOWS = 600, SESSIONS = 200;

    /**
     * Long legit sessions for threshold calibration: whole out-of-fold sequences of legit players (outside fold
     * {@code skip}) stitched end to end in random order (a block bootstrap: each player's windows stay in order, so
     * their correlation is kept). Thresholds fitted only on short per-player sequences let real players, who fight
     * for hours, cross them by sheer number of chances.
     */
    static List<List<Double>> longSessions(Map<String, List<Double>> seq, Map<String, Integer> playerFold, int skip, long seed) {
        List<List<Double>> legit = new ArrayList<List<Double>>();
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            if (!e.getKey().endsWith("#0")) continue;
            if (playerFold != null && playerFold.get(e.getKey()) == skip) continue;
            legit.add(e.getValue());
        }
        List<List<Double>> out = new ArrayList<List<Double>>();
        if (legit.isEmpty()) return out;
        Random r = new Random(seed * 7919L + 17);
        for (int i = 0; i < SESSIONS; i++) {
            List<Double> s = new ArrayList<Double>(SESSION_WINDOWS + 64);
            while (s.size() < SESSION_WINDOWS) s.addAll(legit.get(r.nextInt(legit.size())));
            out.add(s);
        }
        return out;
    }

    /** Index of the window at which "need of the last of windows at or over thr" first fires, or -1. */
    public static int firstRuleFlag(List<Double> scores, double thr, int need, int of) {
        for (int end = 0; end < scores.size(); end++) {
            int over = 0;
            for (int i = Math.max(0, end - of + 1); i <= end; i++) if (scores.get(i) >= thr) over++;
            if (over >= need && scores.get(end) >= thr) return end;
        }
        return -1;
    }

    /**
     * The highest threshold at which "{@code need} of {@code of} consecutive windows at or over it" fires for this
     * score sequence: the best {@code need}-th highest score of any run of {@code of} windows (fewer at the start).
     */
    public static double triggerScore(List<Double> scores, int need, int of) {
        double best = 0;
        double[] block = new double[of];
        for (int end = 0; end < scores.size(); end++) {
            int start = Math.max(0, end - of + 1), len = end - start + 1;
            if (len < need) continue;
            for (int i = 0; i < len; i++) block[i] = scores.get(start + i);
            Arrays.sort(block, 0, len);
            best = Math.max(best, block[len - need]);
        }
        return best;
    }

    /** Fits one model with the sample weights scaled so both classes have equal total weight (mean weight 1). */
    public static GradientBoosting fit(List<Sample> rows, GradientBoosting.Params params) {
        int n = rows.size();
        double[][] x = new double[n][];
        int[] y = new int[n];
        double sp = 0, sn = 0;
        for (int i = 0; i < n; i++) {
            Sample s = rows.get(i);
            x[i] = s.features;
            y[i] = s.label;
            if (y[i] == 1) sp += s.weight;
            else sn += s.weight;
        }
        double[] w = new double[n];
        double wp = sp <= 0 ? 1 : n / (2.0 * sp), wn = sn <= 0 ? 1 : n / (2.0 * sn);
        for (int i = 0; i < n; i++) w[i] = rows.get(i).weight * (y[i] == 1 ? wp : wn);
        return GradientBoosting.train(x, y, w, params);
    }
}
