package dev.wasabi.prediction;

import dev.wasabi.player.PlayerData;
import dev.wasabi.util.MathUtil;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Offline tests for the detection core: transaction-confirmed entity windows, the transaction order rule, and the
 * statistics behind the randomised-autoclicker and smoothed-aim rules (honest samples must stay below the limits,
 * cheating samples must cross them).
 */
public class CoreTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        transactions();
        entityWindow();
        clicks();
        aim();
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    static void transactions() {
        System.out.println("Transactions");
        Map<String, Object> pa = new HashMap<String, Object>();
        pa.put("getUniqueId", UUID.randomUUID());
        pa.put("getName", "Tester");
        Map<String, Object> wa = new HashMap<String, Object>();
        wa.put("getName", "world");
        pa.put("getWorld", EngineTest.proxy(org.bukkit.World.class, wa));
        PlayerData d = new PlayerData((Player) EngineTest.proxy(Player.class, pa));
        short a = d.nextTransactionId(100, 1000);
        short v = d.nextTransactionId(120);        // a velocity transaction: no snapshot
        short b = d.nextTransactionId(150, 1050);
        short c = d.nextTransactionId(200, 1100);
        check(d.firstPendingSnapshot() == 1000, "first unanswered snapshot is the oldest tick transaction");
        d.onTransactionReply(a, 180);
        check(d.confirmedSnapshot == 1000 && d.transactionSkips == 0, "in-order reply confirms snapshot 1000");
        d.onTransactionReply(v, 190);
        check(d.confirmedSnapshot == 1000 && d.transactionSkips == 0, "velocity reply keeps the snapshot");
        check(d.firstPendingSnapshot() == 1050, "next unanswered snapshot is 1050");
        d.onTransactionReply(c, 260);
        check(d.transactionSkips == 1, "replying to c before b counts one skipped transaction");
        check(d.confirmedSnapshot == 1100, "the reply confirms snapshot 1100");
        d.onTransactionReply(b, 270);
        check(d.transactionSkips == 1, "a late reply to an already skipped id is not counted twice");
    }

    static void entityWindow() {
        System.out.println("Entity window");
        EntityTracker.Tracked t = new EntityTracker.Tracked(7, true, true);
        for (int i = 0; i <= 20; i++) t.add(1000 + i * 50L, i, 64, 0);
        List<double[]> w = t.window(1300, 1500);
        check(w.size() == 5 && w.get(0)[0] == 10 && w.get(w.size() - 1)[0] == 6, "[1300,1500] holds the snapshots 1300..1500");
        w = t.window(1310, 1500);
        check(w.size() == 5 && w.get(w.size() - 1)[0] == 6, "[1310,1500] keeps 1300, the position current at 1310");
        w = t.window(1300, 1320);
        check(w.size() == 1 && w.get(0)[0] == 6, "a window inside one tick returns that tick's position");
        check(t.window(0, 500).isEmpty(), "nothing recorded that early: empty (falls back to the ping window)");
    }

    /** Same rule as AutoClickerCheck: flat distribution, 3+ values, no long pauses. */
    static boolean randomised(double[] v, int n) {
        double mean = MathUtil.mean(v, n), std = MathUtil.stdDev(v, n);
        int outliers = 0;
        for (int i = 0; i < n; i++) if (v[i] >= mean + 2.5 * Math.max(0.5, std)) outliers++;
        return MathUtil.distinct(v, n, 0.5) >= 3 && MathUtil.kurtosis(v, n) < -1.2 && outliers == 0;
    }

    static void clicks() {
        System.out.println("Clicks (delays in ticks, 100 per sample)");
        Random r = new Random(42);
        int cheatHits = 0, humanHits = 0, trials = 200;
        double[] v = new double[100];
        for (int t = 0; t < trials; t++) {
            for (int i = 0; i < 100; i++) v[i] = 1 + r.nextInt(3); // randomiser: 1, 2 or 3 ticks evenly
            if (randomised(v, 100)) cheatHits++;
            for (int i = 0; i < 100; i++) {
                // human-like: mostly 2 ticks, spread to 1 and 3, the odd hesitation of 4-6 ticks
                double g = r.nextGaussian() * 0.6 + 2.0;
                if (r.nextDouble() < 0.04) g = 4 + r.nextInt(3);
                v[i] = Math.max(1, Math.round(g));
            }
            if (randomised(v, 100)) humanHits++;
        }
        check(cheatHits >= trials * 0.95, "randomised clicker detected in " + cheatHits + "/" + trials + " samples");
        check(humanHits == 0, "human-like clicking flagged in " + humanHits + "/" + trials + " samples");
    }

    static void aim() {
        System.out.println("Aim smoothing (ratio of the aim error closed per tick, 40 ticks)");
        Random r = new Random(7);
        int cheatHits = 0, humanHits = 0, trials = 200;
        double[] v = new double[40];
        for (int t = 0; t < trials; t++) {
            for (int i = 0; i < 40; i++) v[i] = 0.35 * (1 + r.nextGaussian() * 0.06) * (1 + r.nextGaussian() * 0.05); // factor + noise + latency
            if (cv(v) < 0.18) cheatHits++;
            for (int i = 0; i < 40; i++) {
                // human: flicks that overshoot, slow corrections and reaction pauses
                double x = Math.exp(r.nextGaussian() * 0.8) * 0.3;
                v[i] = Math.min(1.5, x);
            }
            if (cv(v) < 0.18) humanHits++;
        }
        check(cheatHits >= trials * 0.95, "35% smoothing with noise detected in " + cheatHits + "/" + trials + " windows");
        check(humanHits == 0, "human-like aim flagged in " + humanHits + "/" + trials + " windows");
    }

    static double cv(double[] v) {
        double m = MathUtil.mean(v, v.length);
        return MathUtil.stdDev(v, v.length) / m;
    }
}
