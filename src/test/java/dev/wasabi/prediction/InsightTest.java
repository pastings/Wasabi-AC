package dev.wasabi.prediction;

import dev.wasabi.calibration.Population;
import dev.wasabi.fingerprint.Fingerprint;
import dev.wasabi.violation.FlagEntry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

/**
 * Offline tests of server calibration ({@link Population}) and cheat signatures ({@link Fingerprint}).
 */
public class InsightTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        System.out.println("Server calibration");
        Population reach = new Population("reach", "blocks", "hits", 0, 6, 1200);
        Random r = new Random(1);
        // legit hits: mostly 1.5-3.0 blocks, plus measurement noise up to ~3.04
        for (int i = 0; i < 50000; i++) reach.record(Math.min(3.0, 1.6 + Math.abs(r.nextGaussian()) * 0.6) + r.nextGaussian() * 0.012);
        double p50 = reach.quantile(0.5), p9999 = reach.quantile(0.9999);
        check(Math.abs(p50 - 2.0) < 0.1, "median of the population is right (" + fmt(p50) + ")");
        check(p9999 > 3.0 && p9999 < 3.08, "p99.99 sits just above 3.0 for legit noise (" + fmt(p9999) + ")");
        check(reach.percentile(3.5) > 0.9999 && reach.percentile(2.0) > 0.45 && reach.percentile(2.0) < 0.55, "percentiles of values are right");
        String d = reach.describe(3.4, 2000);
        check(d != null && d.contains("higher than all 50,000 hits") || d != null && d.contains("higher than 99.9"), "a 3.4 hit is described against the population (" + d + ")");
        check(reach.describe(2.0, 2000) == null, "ordinary values get no description");
        check(new Population("x", "", "hits", 0, 6, 1200).describe(3.4, 2000) == null, "no claim without enough data");
        Population copy = new Population("reach", "blocks", "hits", 0, 6, 1200);
        check(copy.load(reach.save()) && Math.abs(copy.quantile(0.999) - reach.quantile(0.999)) < 1e-9, "saved population reloads exactly");
        check(!new Population("reach", "blocks", "hits", 0, 6, 600).load(reach.save()), "a different layout is refused, not misread");
        reach.fade(0.5);
        check(Math.abs(reach.samples() - 25000) < 1 && Math.abs(reach.quantile(0.5) - p50) < 1e-9, "fading halves the weight but keeps the shape");

        System.out.println("Cheat signatures");
        long t = 1000;
        List<FlagEntry> a = new ArrayList<FlagEntry>(Arrays.asList(
                f("KillAura", "[F] autoblock", false), f("KillAura", "[F] autoblock", false), f("KillAura", "[C] keep sprint", false),
                f("KillAura", "[C] keep sprint", false), f("Aim", "[F] aim error stayed within", false), f("Aim", "[F] aim error", false),
                f("Reach", "reach=3.4", false), f("Speed", "[A] offset", true), f("Speed", "[A] offset", true)));
        TreeSet<Fingerprint.Trait> ta = Fingerprint.traits(a, 2);
        check(ta.size() == 3, "traits seen twice count, single and experimental flags do not (" + Fingerprint.describe(ta) + ")");
        List<FlagEntry> b = new ArrayList<FlagEntry>(a);
        Collections.reverse(b);
        b.add(f("Reach", "reach=3.3", false));
        b.add(f("Reach", "reach=3.2", false));
        String ca = Fingerprint.code(ta), cb = Fingerprint.code(Fingerprint.traits(b, 2));
        check(ca != null && ca.matches("WSB-[2-9A-Z]{6}"), "code format " + ca);
        check(!ca.equals(cb) && Fingerprint.code(Fingerprint.traits(new ArrayList<FlagEntry>(a), 2)).equals(ca), "same techniques give the same code, another technique a new one");
        List<FlagEntry> shuffled = new ArrayList<FlagEntry>(a);
        Collections.shuffle(shuffled, new Random(4));
        check(Fingerprint.code(Fingerprint.traits(shuffled, 2)).equals(ca), "the order of flags does not change the code");
        double sim = Fingerprint.similarity(Fingerprint.keys(ta), Fingerprint.keys(Fingerprint.traits(b, 2)));
        check(Math.abs(sim - 0.75) < 1e-9, "3 of 4 shared techniques are 75 % alike (" + sim + ")");
        check(Fingerprint.traits(Arrays.asList(f("Unknown", "[Q] x", false), f("Unknown", "[Q] x", false)), 2).isEmpty(), "flags that say nothing about the setup are ignored");
        check(Fingerprint.code(new TreeSet<Fingerprint.Trait>()) == null, "no code without techniques");
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    private static FlagEntry f(String check, String info, boolean experimental) {
        return new FlagEntry(check, "combat", 1, info, 0, 50, 20, experimental);
    }

    private static String fmt(double v) {
        return String.format("%.3f", v);
    }
}
