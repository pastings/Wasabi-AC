package dev.wasabi.prediction;

import dev.wasabi.evidence.EvidenceExporter;
import dev.wasabi.violation.FlagEntry;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Offline test of Evidence Files: a scripted fight (a suspect with a snapping aura and 3.6-block hits against a
 * strafing opponent, plus a bystander) is exported; the page must embed the data, compute reach and aim error,
 * escape hostile text, anonymise when asked and carry a hash that detects edits. With an argument the page is also
 * written to that path for a visual check in a browser.
 */
public class EvidenceTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Evidence Files");
        long t0 = 1_700_000_000_000L;
        Random r = new Random(3);
        List<double[]> sus = new ArrayList<double[]>(), opp = new ArrayList<double[]>(), by = new ArrayList<double[]>();
        double ang = 0;
        for (int i = 0; i < 400; i++) {
            long t = t0 + i * 50L;
            ang += 0.06 + Math.sin(i * 0.05) * 0.05;
            double ox = Math.cos(ang) * 3.4, oz = Math.sin(ang) * 3.4;
            double yaw = Math.toDegrees(Math.atan2(-ox, oz));
            double pitch = -Math.toDegrees(Math.atan2(0.9 - 1.62, 3.4));
            boolean swing = i % 2 == 0, attack = swing && i > 40;
            int act = (swing ? 1 : 0) | (attack ? 8 : 0);
            sus.add(new double[]{t, 0, 64, 0, yaw + r.nextGaussian() * 0.3, pitch, act, 1, attack ? 77 : -1});
            opp.add(new double[]{t, ox, 64, oz, yaw + 180, 0, 0, 1, -1});
            by.add(new double[]{t, 9 + i * 0.01, 64, -6, 90, 0, 0, 1, -1});
        }
        List<EvidenceExporter.ActorData> actors = new ArrayList<EvidenceExporter.ActorData>();
        actors.add(new EvidenceExporter.ActorData("Cheaty_McAura", 12, sus));
        actors.add(new EvidenceExporter.ActorData("Victim", 77, opp));
        actors.add(new EvidenceExporter.ActorData("Bystander", 90, by));
        List<FlagEntry> flags = new ArrayList<FlagEntry>();
        flags.add(new FlagEntry("Reach", "combat", 3, "[A] reach 3.62 > 3.0 on Victim", t0 + 3000, 40, 20, false));
        flags.add(new FlagEntry("Aim", "combat", 4, "[F] aim error stayed within 0.31 deg </script><img src=x onerror=alert(1)> __WASABI_HASH__", t0 + 9000, 42, 20, false));
        flags.add(new FlagEntry("KillAura", "combat", 6, "[E] Cheaty_McAura switched targets", t0 + 15000, 41, 20, false));
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("Model score", "97%");
        extra.put("Client guess", "rotation family: lock aura (likely)");

        EvidenceExporter.Page page = EvidenceExporter.export("W-7F3K9", "Automatic ban: KillAura, Reach, Aim", t0 + 20000, actors, flags, extra, false);
        String h = page.html;
        check(h.startsWith("<!DOCTYPE html>") && h.contains("const DATA = {") && !h.contains("/*__WASABI_DATA__*/"), "page embeds the fight data");
        check(!h.contains("<img src=x"), "hostile flag text is escaped (no HTML injection)");
        int scripts = h.split("</script>", -1).length - 1;
        check(scripts == 1, "flag text cannot close the script block (" + scripts + " </script>)");
        check(h.contains(page.sha256) && page.sha256.equals(EvidenceExporter.embeddedHash(h)), "embedded data matches its SHA-256");
        String tampered = h.replace("\"vl\":6.0", "\"vl\":60.0");
        check(!tampered.equals(h) && !page.sha256.equals(EvidenceExporter.embeddedHash(tampered)), "an edited copy fails the hash check");
        check(h.contains("\"hits\":179") && h.contains("\"maxReach\":3.") , "reach of every hit is computed (" + between(h, "\"stats\":", "}") + ")");
        double meanAim = Double.parseDouble(between(h, "\"meanAim\":", "}"));
        check(meanAim < 2, "aim error to the opponent is small for a locked aura (" + meanAim + " deg)");
        EvidenceExporter.Page anon = EvidenceExporter.export("W-7F3K9", "test", t0, actors, flags, extra, true);
        check(!anon.html.contains("Cheaty_McAura") && !anon.html.contains("Victim") && anon.html.contains("\"Suspect\""), "anonymised pages contain no player names");
        if (args.length > 0) {
            try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(args[0])), StandardCharsets.UTF_8)) {
                w.write(h);
            }
            System.out.println("        written to " + args[0] + " (" + h.length() / 1024 + " KB)");
        }
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return "?";
        int j = s.indexOf(b, i + a.length());
        return s.substring(i + a.length(), j < 0 ? s.length() : j);
    }
}
