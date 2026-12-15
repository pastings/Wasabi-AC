package dev.wasabi.prediction;

import dev.wasabi.ml.CombatFeatures;
import dev.wasabi.ml.FightSimulator;
import dev.wasabi.ml.GradientBoosting;
import dev.wasabi.ml.ModelTrainer;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Offline test of the learned combat model: simulated fights ({@link FightSimulator}: 6 legit styles, 11 cheat
 * families) -> {@link CombatFeatures} -> gradient boosting evaluated on players it never saw. It also measures what
 * the aim-signature features add over the original 24, how well the model catches a cheat family it was never trained
 * on, and that a saved model reloads exactly. Passing proves the pipeline; accuracy on real cheats depends on the
 * server's own labelled fights.
 */
public class MLTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    static GradientBoosting.Params params() {
        GradientBoosting.Params p = new GradientBoosting.Params();
        p.trees = 150;
        return p;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Learned combat model (simulated fights: " + FightSimulator.Profile.values().length + " profiles)");
        long t0 = System.currentTimeMillis();
        List<ModelTrainer.Sample> all = FightSimulator.generate(8, 20, 40, 1);
        System.out.println("        " + all.size() + " windows simulated in " + (System.currentTimeMillis() - t0) + " ms");

        ModelTrainer.Result old = ModelTrainer.train(firstFeatures(all, 24), params(), 5, 0.002, 3, 2);
        ModelTrainer.Result res = ModelTrainer.train(all, params(), 5, 0.002, 3, 2);
        check(res.error == null && old.error == null, "training ran");
        System.out.println("        original 24 features: AUC " + f3(old.auc) + ", window recall " + pct(old.windowRecall)
                + ", cheaters caught " + old.cheatPlayersCaught + "/" + old.cheatPlayers + ", legit flagged " + old.legitPlayersFlagged + "/" + old.legitPlayers);
        System.out.println("        all " + CombatFeatures.SIZE + " features:      AUC " + f3(res.auc) + ", window recall " + pct(res.windowRecall)
                + ", cheaters caught " + res.cheatPlayersCaught + "/" + res.cheatPlayers + ", legit flagged " + res.legitPlayersFlagged + "/" + res.legitPlayers);
        check(res.auc > 0.97 && res.auc >= old.auc, "all features separate unseen players at least as well as the original 24 (AUC "
                + f3(old.auc) + " -> " + f3(res.auc) + ")");
        System.out.println("        thresholds: per window " + f3(res.windowThreshold) + ", live rule (2 of 4 windows) " + f3(res.ruleThreshold)
                + " -> " + f3(res.threshold));
        check(res.legitPlayersFlagged == 0, "no unseen legit player is flagged (" + res.legitPlayersFlagged + "/" + res.legitPlayers + ")");

        Map<String, int[]> per = perProfile(all, res.scores, res.threshold);
        int blatantMissed = 0;
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) {
            int[] c = per.get(p.name().toLowerCase(java.util.Locale.ROOT));
            System.out.println("        " + pad(p.description, 30) + (p.label == 1 ? "caught " : "flagged ") + c[0] + "/" + c[1]
                    + "  (" + pct(c[2] / (double) c[3]) + " of windows over)");
            // humanised aimbots, aim assist, autoclicker-only and Bezier rotations are made to look human: not "blatant"
            if (p.label == 1 && p != FightSimulator.Profile.HUMANISED_AIMBOT && p != FightSimulator.Profile.AIM_ASSIST
                    && p != FightSimulator.Profile.AUTOCLICKER && p != FightSimulator.Profile.BEZIER) blatantMissed += c[1] - c[0];
        }
        check(blatantMissed == 0, "every blatant cheater is caught (" + blatantMissed + " missed)");
        int[] h = per.get("humanised_aimbot"), a = per.get("aim_assist"), bz = per.get("bezier");
        check(h[0] + a[0] + bz[0] >= (h[1] + a[1] + bz[1]) * 0.6, "most humanised aimbot / aim assist / Bezier users are caught ("
                + (h[0] + a[0] + bz[0]) + "/" + (h[1] + a[1] + bz[1]) + ")");

        int unseenCaught = 0, unseenTotal = 0;
        StringBuilder sb = new StringBuilder();
        for (FightSimulator.Profile p : FightSimulator.Profile.values()) {
            if (p.label == 0) continue;
            String tag = "sim:" + p.name().toLowerCase(java.util.Locale.ROOT) + ":";
            List<ModelTrainer.Sample> train = new ArrayList<ModelTrainer.Sample>(), test = new ArrayList<ModelTrainer.Sample>();
            for (ModelTrainer.Sample s : all) (s.player.startsWith(tag) ? test : train).add(s);
            ModelTrainer.Result r = ModelTrainer.train(train, params(), 5, 0.002, 3, 2);
            double[] sc = new double[test.size()];
            for (int i = 0; i < sc.length; i++) sc[i] = r.model.predict(test.get(i).features);
            int caught = perProfile(test, sc, r.threshold).get(p.name().toLowerCase(java.util.Locale.ROOT))[0];
            unseenCaught += caught;
            unseenTotal += 8;
            sb.append(' ').append(p.name().toLowerCase(java.util.Locale.ROOT)).append(' ').append(caught).append("/8");
        }
        System.out.println("        never-seen families:" + sb);
        check(unseenCaught >= unseenTotal / 2, "cheat families left out of training are still mostly caught (" + unseenCaught + "/" + unseenTotal + ")");

        List<ModelTrainer.Sample> mixed = new ArrayList<ModelTrainer.Sample>();
        for (ModelTrainer.Sample s : all) mixed.add(new ModelTrainer.Sample(s.player, s.features, s.label, 0.5));
        Random rr = new Random(99);
        for (int i = 0; i < 6; i++) {
            List<ModelTrainer.Sample> tmp = new ArrayList<ModelTrainer.Sample>();
            FightSimulator.fights(tmp, FightSimulator.Profile.CASUAL, "real-legit-" + i, 20, 40, rr);
            FightSimulator.fights(tmp, FightSimulator.Profile.SMOOTH_AIMBOT, "real-cheat-" + i, 20, 40, rr);
            mixed.addAll(tmp);
        }
        ModelTrainer.Result m = ModelTrainer.train(mixed, params(), 5, 0.002, 3, 2);
        check(m.error == null && m.realCheatPlayers == 6 && m.realLegitPlayers == 6 && m.realLegitPlayersFlagged == 0,
                "real fights are reported apart: " + m.realCheatPlayersCaught + "/6 real cheaters caught, " + m.realLegitPlayersFlagged + "/6 real legit flagged");

        File f = File.createTempFile("wasabi-model", ".txt");
        try {
            res.model.meta.put("threshold", Double.toString(res.threshold));
            res.model.save(f);
            GradientBoosting loaded = GradientBoosting.load(f);
            double maxDiff = 0;
            for (ModelTrainer.Sample s : all) maxDiff = Math.max(maxDiff, Math.abs(loaded.predict(s.features) - res.model.predict(s.features)));
            check(maxDiff < 1e-12 && loaded.metaDouble("threshold", 0) == res.threshold, "saved model reloads with identical scores");
        } finally {
            if (!f.delete()) System.out.println("        (could not delete " + f + ")");
        }
        check(Math.abs(GradientBoosting.auc(new double[]{0.1, 0.4, 0.35, 0.8}, new int[]{0, 0, 1, 1}) - 0.75) < 1e-9, "AUC of a known ranking is 0.75");
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    /** Per profile: players the live rule (2 of 4 windows) flags, players, windows over, windows. */
    static Map<String, int[]> perProfile(List<ModelTrainer.Sample> all, double[] scores, double thr) {
        Map<String, int[]> per = new HashMap<String, int[]>();
        Map<String, List<Double>> seq = new java.util.LinkedHashMap<String, List<Double>>();
        Set<String> players = new HashSet<String>();
        for (int i = 0; i < all.size(); i++) {
            ModelTrainer.Sample s = all.get(i);
            String prof = s.player.split(":")[1];
            int[] c = per.get(prof);
            if (c == null) per.put(prof, c = new int[4]);
            c[3]++;
            if (players.add(s.player)) c[1]++;
            if (scores[i] >= thr) c[2]++;
            List<Double> l = seq.get(s.player);
            if (l == null) seq.put(s.player, l = new ArrayList<Double>());
            l.add(scores[i]);
        }
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            if (ModelTrainer.triggerScore(e.getValue(), 2, 4) >= thr) per.get(e.getKey().split(":")[1])[0]++;
        }
        return per;
    }

    static List<ModelTrainer.Sample> firstFeatures(List<ModelTrainer.Sample> all, int k) {
        List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>();
        for (ModelTrainer.Sample s : all) out.add(new ModelTrainer.Sample(s.player, java.util.Arrays.copyOf(s.features, k), s.label));
        return out;
    }

    static String f3(double v) {
        return String.format("%.3f", v);
    }

    static String pct(double v) {
        return Math.round(v * 100) + "%";
    }

    static String pad(String s, int n) {
        StringBuilder b = new StringBuilder(s);
        while (b.length() < n) b.append(' ');
        return b.toString();
    }
}
