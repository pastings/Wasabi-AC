package dev.wasabi.collector;

import dev.wasabi.ml.CombatFeatures;
import dev.wasabi.ml.FightSimulator;
import dev.wasabi.ml.GradientBoosting;
import dev.wasabi.ml.ModelTrainer;
import dev.wasabi.ml.network.NetworkProtocol;
import dev.wasabi.ml.report.Svg;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * One training run of the collector.
 * <ol>
 *   <li>Load every server's rows (only the current feature schema).</li>
 *   <li>Weigh: no server may carry more than {@code server-cap} of the real training weight; simulated fights are
 *   added at {@code sim-weight} to anchor the known cheat families.</li>
 *   <li>Screen: a quick model trained without a server judges that server's labels; servers whose labels contradict
 *   everyone else's (AUC under 0.6, or one-class labels the others strongly disagree with) are left out, so careless
 *   labelling or deliberate poisoning cannot steer the model.</li>
 *   <li>Train with folds grouped by <b>server</b> (numbers describe servers the model never saw) and a calibration crowd.</li>
 *   <li>Gate: publish only with enough servers and players, at most {@code max-legit-flag-rate} of real legit
 *   players flagged, no simulated legit player flagged, and no drop of more than 3% on the simulated benchmark.</li>
 *   <li>Sign, publish, write report.md and append to history.csv.</li>
 * </ol>
 */
final class CollectorTrainer {

    private static final Map<String, Double> SOURCE_WEIGHT = new LinkedHashMap<String, Double>();

    static {
        SOURCE_WEIGHT.put("auto-ban", 1.0);
        SOURCE_WEIGHT.put("staff-ban", 1.0);
        SOURCE_WEIGHT.put("staff-label", 1.0);
        SOURCE_WEIGHT.put("legit-permission", 0.8);
    }

    private static final class Row {
        final String server, player, source;
        final int label;
        final double[] x;

        Row(String server, String player, String source, int label, double[] x) {
            this.server = server;
            this.player = player;
            this.source = source;
            this.label = label;
            this.x = x;
        }
    }

    private final Collector c;
    private final File dir;
    private final StringBuilder md = new StringBuilder();

    CollectorTrainer(Collector c, File dir) {
        this.c = c;
        this.dir = dir;
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    private static String shortId(String server) {
        return server.substring(0, 8);
    }

    void run() throws IOException, GeneralSecurityException {
        long start = System.currentTimeMillis();
        String version = stamp("yyyyMMdd-HHmm");
        Map<String, List<Row>> servers = load();
        int rows = 0;
        for (List<Row> l : servers.values()) rows += l.size();
        System.out.println("Training run " + version + ": " + servers.size() + " servers, " + rows + " windows");

        Map<String, String> excluded = screen(servers);
        double cap = c.numProp("server-cap", 0.2), simWeight = c.numProp("sim-weight", 0.3);
        int kept = 0;
        for (Map.Entry<String, List<Row>> e : servers.entrySet()) if (!excluded.containsKey(e.getKey())) kept += e.getValue().size();
        List<ModelTrainer.Sample> samples = new ArrayList<ModelTrainer.Sample>();
        Map<String, Double> serverFactor = new TreeMap<String, Double>();
        for (Map.Entry<String, List<Row>> e : servers.entrySet()) {
            if (excluded.containsKey(e.getKey())) continue;
            double f = Math.min(1, cap * kept / Math.max(1, e.getValue().size()));
            serverFactor.put(e.getKey(), f);
            for (Row r : e.getValue()) {
                samples.add(new ModelTrainer.Sample(r.server + ":" + r.player, r.x, r.label, f * SOURCE_WEIGHT.get(r.source), r.server));
            }
        }
        int realWindows = samples.size();
        for (ModelTrainer.Sample s : FightSimulator.generate(8, 16, 20, 40, 7)) {
            samples.add(new ModelTrainer.Sample(s.player, s.features, s.label, simWeight));
        }
        List<ModelTrainer.Sample> crowd = FightSimulator.legitCrowd(20, 60, 40, 8);
        ModelTrainer.Result res = ModelTrainer.train(samples, new GradientBoosting.Params(), 5, 0.002, 3, 2, 4, crowd);
        if (res.error != null) throw new IOException("training failed: " + res.error);

        // real-player honest numbers (grouped by server: every server judged by a model and thresholds made without it)
        int realCheat = 0, realLegit = 0, realCaught = 0, realFlagged = 0;
        Map<String, int[]> bySource = new TreeMap<String, int[]>();
        Map<String, String> playerSource = new LinkedHashMap<String, String>();
        for (List<Row> l : servers.values()) for (Row r : l) playerSource.put(r.server + ":" + r.player + "#" + r.label, r.source);
        for (Map.Entry<String, Boolean> e : res.honestEvidenceHit.entrySet()) {
            if (e.getKey().startsWith("sim:")) continue;
            boolean cheat = e.getKey().endsWith("#1");
            String src = playerSource.getOrDefault(e.getKey(), "?");
            int[] sc = bySource.get(src);
            if (sc == null) bySource.put(src, sc = new int[2]);
            sc[0]++;
            if (e.getValue()) sc[1]++;
            if (cheat) {
                realCheat++;
                if (e.getValue()) realCaught++;
            } else {
                realLegit++;
                if (e.getValue()) realFlagged++;
            }
        }
        int[] bench = benchmark(res);

        List<String> reasons = new ArrayList<String>();
        int minServers = c.intProp("min-servers", 3), minPlayers = c.intProp("min-players", 20);
        if (serverFactor.size() < minServers) reasons.add("only " + serverFactor.size() + " servers (need " + minServers + ")");
        if (realCheat < minPlayers || realLegit < minPlayers) reasons.add("only " + realCheat + " cheating / " + realLegit + " legit real players (need " + minPlayers + " each)");
        double maxRate = c.numProp("max-legit-flag-rate", 0.005);
        if (realLegit > 0 && realFlagged > Math.floor(maxRate * realLegit)) reasons.add(realFlagged + " of " + realLegit + " real legit players flagged (allowed " + (int) Math.floor(maxRate * realLegit) + ")");
        if (bench[1] > 0) reasons.add(bench[1] + " simulated legit players flagged on the benchmark");
        String[] prev = lastPublished();
        if (prev != null && bench[2] < Integer.parseInt(prev[1]) * 0.97) reasons.add("benchmark catch fell from " + prev[1] + " to " + bench[2]);
        boolean publish = reasons.isEmpty();

        GradientBoosting m = res.model;
        m.meta.put("network-version", version);
        m.meta.put("schema", NetworkProtocol.schema());
        m.meta.put("trained", Long.toString(System.currentTimeMillis()));
        m.meta.put("threshold", Double.toString(res.threshold));
        m.meta.put("source", "network");
        m.meta.put("servers", Integer.toString(serverFactor.size()));
        m.meta.put("players", realCheat + "/" + realLegit);
        m.meta.put("auc", Double.toString(res.auc));
        if (publish) {
            File keyFile = new File(dir, "keys/private.key");
            if (!keyFile.exists()) throw new IOException("no keys/private.key: run keygen first");
            PrivateKey key = NetworkProtocol.privateKey(new String(Files.readAllBytes(keyFile.toPath()), StandardCharsets.US_ASCII));
            File pub = new File(dir, "public");
            if (!pub.isDirectory() && !pub.mkdirs()) throw new IOException("cannot create " + pub);
            File tmp = new File(pub, "model.signed.tmp");
            Files.write(tmp.toPath(), NetworkProtocol.signModel(m.toText(), key).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(pub, "model.signed").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        String stats = "{\"version\":" + Collector.json(version) + ",\"published\":" + publish + ",\"servers\":" + serverFactor.size()
                + ",\"windows\":" + realWindows + ",\"cheatingPlayers\":" + realCheat + ",\"legitPlayers\":" + realLegit + ",\"auc\":"
                + String.format(Locale.ROOT, "%.4f", res.auc) + "}";
        File pub = new File(dir, "public");
        if (!pub.isDirectory() && !pub.mkdirs()) throw new IOException("cannot create " + pub);
        Files.write(new File(pub, "stats.json").toPath(), stats.getBytes(StandardCharsets.UTF_8));
        appendHistory(version, publish, serverFactor.size(), realWindows, res.auc, realCaught, realCheat, realFlagged, realLegit, bench, reasons);
        report(version, publish, reasons, servers, excluded, serverFactor, res, realCheat, realLegit, realCaught, realFlagged, bySource, bench,
                (System.currentTimeMillis() - start) / 1000.0);
        System.out.println(publish ? "Published model " + version : "Not published: " + String.join("; ", reasons));
    }

    private static String stamp(String fmt) {
        SimpleDateFormat f = new SimpleDateFormat(fmt, Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private Map<String, List<Row>> load() throws IOException {
        Map<String, List<Row>> out = new TreeMap<String, List<Row>>();
        File[] files = new File(dir, "data").listFiles();
        if (files == null) return out;
        int bad = 0;
        for (File f : files) {
            String name = f.getName();
            if (!name.endsWith(".csv")) continue;
            String server = name.substring(0, name.length() - 4);
            List<Row> rows = new ArrayList<Row>();
            try (BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                String head = in.readLine();
                if (head == null || !head.startsWith("# schema " + NetworkProtocol.schema())) continue; // older Wasabi version
                String line;
                while ((line = in.readLine()) != null) {
                    String[] p = line.split(",");
                    if (p.length != 3 + CombatFeatures.SIZE || !SOURCE_WEIGHT.containsKey(p[1])) {
                        bad++;
                        continue;
                    }
                    double[] x = new double[CombatFeatures.SIZE];
                    try {
                        for (int i = 0; i < x.length; i++) x[i] = Double.parseDouble(p[3 + i]);
                        rows.add(new Row(server, p[2], p[1], Integer.parseInt(p[0]), x));
                    } catch (NumberFormatException e) {
                        bad++;
                    }
                }
            }
            if (!rows.isEmpty()) out.put(server, rows);
        }
        if (bad > 0) System.err.println("Skipped " + bad + " unreadable rows");
        return out;
    }

    /** Leaves out servers whose labels contradict a model trained on everyone else. */
    private Map<String, String> screen(Map<String, List<Row>> servers) {
        Map<String, String> excluded = new LinkedHashMap<String, String>();
        if (servers.size() < 3) return excluded;
        GradientBoosting.Params quick = new GradientBoosting.Params();
        quick.trees = 60;
        for (String s : servers.keySet()) {
            List<ModelTrainer.Sample> train = new ArrayList<ModelTrainer.Sample>();
            for (Map.Entry<String, List<Row>> e : servers.entrySet()) {
                if (e.getKey().equals(s)) continue;
                for (Row r : e.getValue()) train.add(new ModelTrainer.Sample(r.server + ":" + r.player, r.x, r.label));
            }
            for (ModelTrainer.Sample x : FightSimulator.generate(4, 8, 15, 40, 3)) train.add(x);
            GradientBoosting m = ModelTrainer.fit(train, quick);
            List<Row> own = servers.get(s);
            double[] sc = new double[own.size()];
            int[] y = new int[own.size()];
            int pos = 0;
            for (int i = 0; i < sc.length; i++) {
                sc[i] = m.predict(own.get(i).x);
                y[i] = own.get(i).label;
                pos += y[i];
            }
            if (pos >= 20 && own.size() - pos >= 20) {
                double auc = GradientBoosting.auc(sc, y);
                if (auc < 0.6) excluded.put(s, "its labels disagree with every other server's (AUC " + String.format(Locale.ROOT, "%.2f", auc) + ")");
            } else if (own.size() >= 50) {
                double[] sorted = sc.clone();
                Arrays.sort(sorted);
                double median = sorted[sorted.length / 2];
                if (pos > 0 && median < 0.1) excluded.put(s, "its 'cheating' fights look legit to every other server's model (median score " + String.format(Locale.ROOT, "%.2f", median) + ")");
                if (pos == 0 && median > 0.9) excluded.put(s, "its 'legit' fights look like cheating to every other server's model (median score " + String.format(Locale.ROOT, "%.2f", median) + ")");
            }
        }
        return excluded;
    }

    /** Fresh simulated benchmark: {legit players, legit flagged, cheaters caught, cheaters}. */
    private static int[] benchmark(ModelTrainer.Result res) {
        List<ModelTrainer.Sample> b = FightSimulator.generate(6, 6, 40, 40, 424242);
        Map<String, List<Double>> seq = new LinkedHashMap<String, List<Double>>();
        Map<String, Integer> label = new LinkedHashMap<String, Integer>();
        for (ModelTrainer.Sample s : b) {
            List<Double> l = seq.get(s.player);
            if (l == null) seq.put(s.player, l = new ArrayList<Double>());
            l.add(res.model.predictLogit(s.features));
            label.put(s.player, s.label);
        }
        int[] out = new int[4];
        for (Map.Entry<String, List<Double>> e : seq.entrySet()) {
            boolean hit = res.evidence.firstFlag(e.getValue()) >= 0;
            if (label.get(e.getKey()) == 0) {
                out[0]++;
                if (hit) out[1]++;
            } else {
                out[3]++;
                if (hit) out[2]++;
            }
        }
        return out;
    }

    /** Last published row of history.csv: {version, benchmark caught}; null when none. */
    private String[] lastPublished() throws IOException {
        File h = new File(dir, "history.csv");
        if (!h.exists()) return null;
        String[] last = null;
        for (String line : Files.readAllLines(h.toPath(), StandardCharsets.UTF_8)) {
            String[] p = line.split(",");
            if (p.length >= 9 && "yes".equals(p[1])) last = new String[]{p[0], p[8]};
        }
        return last;
    }

    private void appendHistory(String version, boolean published, int servers, int windows, double auc, int caught, int cheat, int flagged, int legit,
                               int[] bench, List<String> reasons) throws IOException {
        File h = new File(dir, "history.csv");
        String head = h.exists() ? "" : "version,published,servers,windows,auc,real_caught,real_cheaters,real_legit_flagged_of,benchmark_caught,benchmark_legit_flagged,reason\n";
        String line = head + version + "," + (published ? "yes" : "no") + "," + servers + "," + windows + "," + String.format(Locale.ROOT, "%.4f", auc)
                + "," + caught + "," + cheat + "," + flagged + "/" + legit + "," + bench[2] + "," + bench[1] + "," + String.join("; ", reasons).replace(',', ' ') + "\n";
        Files.write(h.toPath(), line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void report(String version, boolean publish, List<String> reasons, Map<String, List<Row>> servers, Map<String, String> excluded,
                        Map<String, Double> factor, ModelTrainer.Result res, int realCheat, int realLegit, int realCaught, int realFlagged,
                        Map<String, int[]> bySource, int[] bench, double seconds) throws IOException {
        File charts = new File(dir, "report");
        if (!charts.isDirectory() && !charts.mkdirs()) throw new IOException("cannot create " + charts);
        md.append("# Wasabi network model ").append(version).append("\n\n");
        md.append("_Trained ").append(stamp("yyyy-MM-dd HH:mm")).append(" UTC in ").append(String.format(Locale.ROOT, "%.0f", seconds))
                .append(" s by the Wasabi collector. Servers appear only as the first 8 characters of their random install id._\n\n");
        md.append("## Decision\n\n");
        if (publish) md.append("**Published.** Every Wasabi server with model downloads on picks this model up within 6 hours.\n\n");
        else {
            md.append("**Not published**; the previous model stays live. Reasons:\n\n");
            for (String r : reasons) md.append("- ").append(r).append('\n');
            md.append('\n');
        }
        md.append("| | |\n|---|---|\n");
        md.append("| Servers (used / screened out) | ").append(factor.size()).append(" / ").append(excluded.size()).append(" |\n");
        md.append("| Real cheating players caught (servers never seen) | ").append(realCaught).append(" / ").append(realCheat)
                .append(realCheat > 0 ? " (" + pct(realCaught / (double) realCheat) + ")" : "").append(" |\n");
        md.append("| Real legit players flagged (servers never seen) | ").append(realFlagged).append(" / ").append(realLegit).append(" |\n");
        md.append("| Window AUC, all data | ").append(String.format(Locale.ROOT, "%.4f", res.auc)).append(" |\n");
        md.append("| Simulated benchmark: cheaters caught / legit flagged | ").append(bench[2]).append(" / ").append(bench[3]).append(", ")
                .append(bench[1]).append(" / ").append(bench[0]).append(" |\n\n");

        md.append("## Data\n\n| Server | Windows | Cheating / legit windows | Weight factor | Status |\n|---|---|---|---|---|\n");
        for (Map.Entry<String, List<Row>> e : servers.entrySet()) {
            int ch = 0;
            for (Row r : e.getValue()) ch += r.label;
            String ex = excluded.get(e.getKey());
            md.append("| `").append(shortId(e.getKey())).append("` | ").append(e.getValue().size()).append(" | ").append(ch).append(" / ")
                    .append(e.getValue().size() - ch).append(" | ").append(factor.containsKey(e.getKey()) ? String.format(Locale.ROOT, "%.2f", factor.get(e.getKey())) : "-")
                    .append(" | ").append(ex == null ? "used" : "screened out: " + ex).append(" |\n");
        }
        md.append("\nA weight factor below 1 means the server sent more than its share (`server-cap`) and its windows count for less.\n\n");

        md.append("## Results by label source\n\nReal players, each judged by a model and thresholds made without their server.\n\n");
        md.append("| Label source | Players | Flagged |\n|---|---|---|\n");
        for (Map.Entry<String, int[]> e : bySource.entrySet()) md.append("| ").append(e.getKey()).append(" | ").append(e.getValue()[0]).append(" | ").append(e.getValue()[1]).append(" |\n");
        md.append("\nFor `auto-ban`, `staff-ban` and cheating `staff-label` players, flagged means caught; for `legit-permission` and legit staff labels it means a false positive.\n\n");

        double[] imp = res.model.importance();
        Integer[] order = new Integer[imp.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(imp[b], imp[a]));
        int top = 12;
        String[] in = new String[top];
        double[][] iv = new double[1][top];
        for (int i = 0; i < top; i++) {
            in[i] = CombatFeatures.NAMES[order[i]];
            iv[0][i] = imp[order[i]] * 100;
        }
        Files.write(new File(charts, "importance.svg").toPath(), Svg.bars("Feature importance (top " + top + ")", "Network model " + version, in,
                new String[]{"importance"}, iv, Math.max(10, Math.ceil(iv[0][0] / 10) * 10), "%.0f%%").getBytes(StandardCharsets.UTF_8));
        md.append("## What the model looks at\n\n![Feature importance](report/importance.svg)\n\n| Feature | Importance |\n|---|---|\n");
        for (int i = 0; i < top; i++) md.append("| `").append(in[i]).append("` | ").append(pct(iv[0][i] / 100)).append(" |\n");

        File h = new File(dir, "history.csv");
        List<String> hl = h.exists() ? Files.readAllLines(h.toPath(), StandardCharsets.UTF_8) : new ArrayList<String>();
        if (hl.size() > 2) {
            List<double[]> pts = new ArrayList<double[]>();
            for (int i = 1; i < hl.size(); i++) {
                String[] p = hl.get(i).split(",");
                if (p.length < 8) continue;
                String[] lf = p[7].split("/");
                double caughtRate = Double.parseDouble(p[6]) > 0 ? Double.parseDouble(p[5]) / Double.parseDouble(p[6]) : 0;
                double flagRate = Double.parseDouble(lf[1]) > 0 ? Double.parseDouble(lf[0]) / Double.parseDouble(lf[1]) : 0;
                pts.add(new double[]{pts.size(), caughtRate, flagRate});
            }
            double[][][] data = new double[2][2][pts.size()];
            for (int i = 0; i < pts.size(); i++) {
                data[0][0][i] = data[1][0][i] = pts.get(i)[0];
                data[0][1][i] = pts.get(i)[1];
                data[1][1][i] = pts.get(i)[2];
            }
            Files.write(new File(charts, "history.svg").toPath(), Svg.lines("Training runs", "Share of real players, servers never seen", "Training run",
                    "Share of players", new String[]{"cheaters caught", "legit flagged"}, data, Math.max(1, pts.size() - 1), 1, false).getBytes(StandardCharsets.UTF_8));
            md.append("\n## History\n\n![Training runs](report/history.svg)\n\n```\n");
            for (String l : hl) md.append(l).append('\n');
            md.append("```\n");
        }
        md.append("\n## Method\n\nSame model, features and evidence rule as the plugin (see the repository's report.md); folds are grouped by ")
                .append("server; simulated fights (weight ").append(c.numProp("sim-weight", 0.3)).append(") anchor the known cheat families; ")
                .append("a calibration crowd of fresh simulated legit players and stitched 20-minute sessions set the thresholds.\n");
        Files.write(new File(dir, "report.md").toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
    }
}
