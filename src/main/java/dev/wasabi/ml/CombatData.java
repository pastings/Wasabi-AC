package dev.wasabi.ml;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The learned combat model's data side: records fight windows to {@code plugins/Wasabi/ml/samples-<date>.csv},
 * keeps the labels ({@code ml/labels.yml}: which players were cheating or legit during which time), trains the model
 * asynchronously and holds the current one ({@code ml/model.txt}).
 * <p>
 * Labels come from staff ({@code /wasabi ml label}), automatically from Wasabi's own bans (configurable), and from
 * players with {@code wasabi.ml.legit}, whose fights are recorded as legit. Only the player's UUID, a timestamp and
 * the 24 combat statistics are stored; no chat, names or positions.
 */
public final class CombatData {

    private static final String HEADER_PREFIX = "time,uuid,trusted,";

    /** One labelled period of a player. */
    public static final class Label {
        public final UUID uuid;
        public final String name;
        public final boolean cheat;
        public final long from, to;
        public final String by;

        Label(UUID uuid, String name, boolean cheat, long from, long to, String by) {
            this.uuid = uuid;
            this.name = name;
            this.cheat = cheat;
            this.from = from;
            this.to = to;
            this.by = by;
        }
    }

    private final Wasabi plugin;
    private final File dir;
    private final ConcurrentLinkedQueue<String> pending = new ConcurrentLinkedQueue<String>();
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final AtomicInteger recordedSession = new AtomicInteger();
    private final AtomicBoolean training = new AtomicBoolean();
    private final List<Label> labels = new ArrayList<Label>(); // guarded by itself
    private volatile GradientBoosting model;
    private volatile boolean overflowWarned;
    private BukkitTask flushTask;

    public CombatData(Wasabi plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "ml");
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    public void start() {
        if (!dir.exists() && !dir.mkdirs()) plugin.getLog().warn("Could not create " + dir.getAbsolutePath());
        loadLabels();
        File mf = new File(dir, "model.txt");
        boolean loaded = false;
        if (mf.exists()) {
            try {
                GradientBoosting m = GradientBoosting.load(mf);
                if (m.featureCount() != CombatFeatures.SIZE) {
                    plugin.getLog().warn("ml/model.txt was trained on " + m.featureCount() + " features, this version uses "
                            + CombatFeatures.SIZE + "; retrain with /wasabi ml train");
                } else {
                    model = m;
                    loaded = true;
                    plugin.getLog().info("Combat model loaded (" + m.treeCount() + " trees, threshold "
                            + Text.fmt3(m.metaDouble("threshold", 0.95)) + ")");
                }
            } catch (IOException e) {
                plugin.getLog().error("Could not load ml/model.txt; the CombatModel check stays idle until it is retrained", e);
            }
        }
        network = new NetworkClient(plugin, this, dir);
        network.start();
        if (!loaded && cfg().bool("ml.starter-model", true)) {
            plugin.getLog().info("No combat model yet: training a starter model on simulated fights in the background");
            train(plugin.getServer().getConsoleSender(), true);
        }
        flushTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                flush();
            }
        }, 200L, 200L);
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                cleanup();
            }
        });
    }

    public void stop() {
        if (flushTask != null) flushTask.cancel();
        if (network != null) network.stop();
        flush();
    }

    /** Evidence rule of the loaded model (null for models without one). Any thread. */
    public EvidenceRule evidenceRule() {
        GradientBoosting m = model();
        Object[] c = ruleCache;
        if (c[0] != m) ruleCache = c = new Object[]{m, EvidenceRule.fromModel(m)};
        return (EvidenceRule) c[1];
    }

    private volatile Object[] ruleCache = {null, null};

    /**
     * The model the CombatModel check uses. {@code ml.network.use-model}: auto (default) = this server's own model once
     * it was trained with real labelled fights, otherwise the network model when one is installed; local / network
     * force one side.
     */
    public GradientBoosting model() {
        GradientBoosting local = model, net = networkModel;
        if (net == null) return local;
        String use = cfg().str("ml.network.use-model", "auto");
        if ("local".equalsIgnoreCase(use)) return local;
        if ("network".equalsIgnoreCase(use) || local == null) return net;
        String src = local.meta.get("source");
        return src != null && src.startsWith("real") ? local : net;
    }

    public boolean usingNetworkModel() {
        return networkModel != null && model() == networkModel;
    }

    void setNetworkModel(GradientBoosting m) {
        networkModel = m;
    }

    public NetworkClient network() {
        return network;
    }

    private volatile GradientBoosting networkModel;
    private NetworkClient network;

    public boolean recording() {
        return cfg().bool("ml.record", true);
    }

    public void record(PlayerData d, double[] f) {
        if (!recording()) return;
        if (pendingCount.get() > 50000) {
            if (!overflowWarned) {
                overflowWarned = true;
                plugin.getLog().warn("Combat sample queue is full (disk too slow?); dropping samples until it drains");
            }
            return;
        }
        StringBuilder sb = new StringBuilder(220);
        sb.append(System.currentTimeMillis()).append(',').append(d.getUuid()).append(',').append((d.mlTrusted ? 1 : 0) | (d.mlNoShare ? 2 : 0));
        for (double v : f) sb.append(',').append(String.format(Locale.ROOT, "%.5g", v));
        pending.add(sb.toString());
        pendingCount.incrementAndGet();
        recordedSession.incrementAndGet();
    }

    private File dayFile(long time) {
        return new File(dir, "samples-" + new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(time)) + ".csv");
    }

    /** Appends queued samples to today's file. Async. */
    public synchronized void flush() {
        if (pending.isEmpty()) return;
        File file = dayFile(System.currentTimeMillis());
        boolean fresh = !file.exists();
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8))) {
            if (fresh) {
                StringBuilder h = new StringBuilder(HEADER_PREFIX);
                for (int i = 0; i < CombatFeatures.SIZE; i++) h.append(i > 0 ? "," : "").append(CombatFeatures.NAMES[i]);
                out.write(h.append('\n').toString());
            }
            String line;
            while ((line = pending.poll()) != null) {
                pendingCount.decrementAndGet();
                out.write(line);
                out.write('\n');
            }
            overflowWarned = false;
        } catch (IOException e) {
            plugin.getLog().error("Could not write combat samples to " + file.getName(), e);
        }
    }

    private void cleanup() {
        int days = cfg().integer("ml.retention-days", 30);
        if (days <= 0) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - days * 86400000L;
        for (File f : files) {
            if (f.getName().startsWith("samples-") && f.lastModified() < cutoff && !f.delete()) {
                plugin.getLog().warn("Could not delete old combat samples " + f.getName());
            }
        }
    }

    private void loadLabels() {
        File f = new File(dir, "labels.yml");
        if (!f.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        synchronized (labels) {
            labels.clear();
            for (java.util.Map<?, ?> m : y.getMapList("labels")) {
                try {
                    labels.add(new Label(UUID.fromString(String.valueOf(m.get("uuid"))), String.valueOf(m.get("name")),
                            "cheat".equals(String.valueOf(m.get("label"))), Long.parseLong(String.valueOf(m.get("from"))),
                            Long.parseLong(String.valueOf(m.get("to"))), String.valueOf(m.get("by"))));
                } catch (IllegalArgumentException e) {
                    plugin.getLog().warn("Skipping a broken entry in ml/labels.yml: " + m + " (" + e.getMessage() + ")");
                }
            }
        }
    }

    private void saveLabels() {
        final YamlConfiguration y = new YamlConfiguration();
        List<java.util.Map<String, Object>> list = new ArrayList<java.util.Map<String, Object>>();
        synchronized (labels) {
            for (Label l : labels) {
                java.util.Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
                m.put("uuid", l.uuid.toString());
                m.put("name", l.name);
                m.put("label", l.cheat ? "cheat" : "legit");
                m.put("from", l.from);
                m.put("to", l.to);
                m.put("by", l.by);
                list.add(m);
            }
        }
        y.set("labels", list);
        final File f = new File(dir, "labels.yml");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                try {
                    y.save(f);
                } catch (IOException e) {
                    plugin.getLog().error("Could not save ml/labels.yml", e);
                }
            }
        });
    }

    public void label(UUID uuid, String name, boolean cheat, long from, long to, String by) {
        synchronized (labels) {
            labels.add(new Label(uuid, name, cheat, from, to, by));
        }
        saveLabels();
    }

    public int unlabel(UUID uuid) {
        int removed = 0;
        synchronized (labels) {
            for (int i = labels.size() - 1; i >= 0; i--) {
                if (labels.get(i).uuid.equals(uuid)) {
                    labels.remove(i);
                    removed++;
                }
            }
        }
        if (removed > 0) saveLabels();
        return removed;
    }

    /** Wasabi's own bans label the player's recent fights as cheating (configurable). Main thread. */
    public void onBan(UUID uuid, String name, boolean automatic) {
        boolean use = automatic ? cfg().bool("ml.auto-label.automatic-bans", true) : cfg().bool("ml.auto-label.manual-bans", false);
        if (!use) return;
        long now = System.currentTimeMillis();
        label(uuid, name, true, now - (long) (cfg().num("ml.auto-label.hours-before-ban", 24) * 3600000L), now,
                automatic ? "auto-ban" : "ban");
    }

    /** 1 = cheating, 0 = legit, -1 = unlabelled or contradictory. */
    private static int labelOf(List<Label> snapshot, UUID uuid, long time, boolean trusted) {
        boolean cheat = false, legit = false;
        for (Label l : snapshot) {
            if (!l.uuid.equals(uuid) || time < l.from || time > l.to) continue;
            if (l.cheat) cheat = true;
            else legit = true;
        }
        if (cheat && legit) return -1;
        if (cheat) return 1;
        if (legit || trusted) return 0;
        return -1;
    }

    /** Label source for the network: "auto-ban", "staff-ban", "staff-label", "legit-permission", or null (unlabelled). */
    private static String sourceOf(List<Label> snapshot, UUID uuid, long time, boolean trusted) {
        int label = labelOf(snapshot, uuid, time, trusted);
        if (label < 0) return null;
        for (Label l : snapshot) {
            if (!l.uuid.equals(uuid) || time < l.from || time > l.to || l.cheat != (label == 1)) continue;
            return "auto-ban".equals(l.by) ? "auto-ban" : "ban".equals(l.by) ? "staff-ban" : "staff-label";
        }
        return "legit-permission";
    }

    public List<Label> labelSnapshot() {
        synchronized (labels) {
            return new ArrayList<Label>(labels);
        }
    }

    /**
     * Labelled windows recorded after {@code from} and up to {@code to} (ms), oldest first, at most {@code max}, for
     * the Wasabi network. Players with {@code wasabi.ml.noshare} are left out. {@code last[0]} receives the time of the
     * last window returned. Async.
     */
    public List<dev.wasabi.ml.network.NetworkProtocol.Sample> shareable(List<Label> snapshot, long from, long to, int max, byte[] secret,
                                                                        long[] last) throws IOException {
        flush();
        List<dev.wasabi.ml.network.NetworkProtocol.Sample> out = new ArrayList<dev.wasabi.ml.network.NetworkProtocol.Sample>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        Arrays.sort(files);
        last[0] = from;
        int seq = 0, bad = 0;
        for (File f : files) {
            if (!f.getName().startsWith("samples-") || !f.getName().endsWith(".csv")) continue;
            if (f.lastModified() <= from) continue;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String header = in.readLine();
                if (header == null || header.split(",").length != 3 + CombatFeatures.SIZE) continue;
                String line;
                while ((line = in.readLine()) != null) {
                    String[] p = line.split(",");
                    if (p.length != 3 + CombatFeatures.SIZE) continue;
                    try {
                        long time = Long.parseLong(p[0]);
                        if (time <= from || time > to) continue;
                        int flags = Integer.parseInt(p[2]);
                        if ((flags & 2) != 0) continue; // the player opted out
                        UUID uuid = UUID.fromString(p[1]);
                        boolean trusted = (flags & 1) == 1;
                        int label = labelOf(snapshot, uuid, time, trusted);
                        if (label < 0) continue;
                        String src = sourceOf(snapshot, uuid, time, trusted);
                        double[] x = new double[CombatFeatures.SIZE];
                        for (int i = 0; i < x.length; i++) x[i] = Double.parseDouble(p[3 + i]);
                        if (out.size() >= max) return out; // last[0] stays at the previous window: the rest goes next time
                        out.add(new dev.wasabi.ml.network.NetworkProtocol.Sample(dev.wasabi.ml.network.NetworkProtocol.pseudonym(secret, uuid),
                                label, src, seq++, x));
                        last[0] = Math.max(last[0], time);
                    } catch (IllegalArgumentException e) {
                        bad++;
                    }
                }
            }
        }
        if (bad > 0) plugin.getLog().warn("Network upload skipped " + bad + " unreadable sample lines");
        return out;
    }

    public boolean isTraining() {
        return training.get();
    }

    /** Starts training on a background thread; results are sent to {@code sender} on the main thread. */
    public boolean train(final CommandSender sender) {
        return train(sender, false);
    }

    /**
     * @param starter train on simulated fights only (first start without a model); otherwise real labelled fights
     *                plus, when ml.synthetic.enabled, simulated fights at a lower weight
     */
    public boolean train(final CommandSender sender, final boolean starter) {
        if (!training.compareAndSet(false, true)) return false;
        final List<Label> snapshot;
        synchronized (labels) {
            snapshot = new ArrayList<Label>(labels);
        }
        final GradientBoosting.Params p = new GradientBoosting.Params();
        p.trees = cfg().integer("ml.training.trees", 200);
        p.depth = cfg().integer("ml.training.depth", 3);
        p.learningRate = cfg().num("ml.training.learning-rate", 0.1);
        p.minLeaf = cfg().integer("ml.training.min-leaf", 20);
        final double fpr = cfg().num("ml.training.target-false-positive-rate", 0.002);
        final boolean synthetic = starter || cfg().bool("ml.synthetic.enabled", true);
        final int simPlayers = Math.max(3, Math.min(100, cfg().integer("ml.synthetic.players-per-profile", 10)));
        final int simWindows = Math.max(5, Math.min(200, cfg().integer("ml.synthetic.windows-per-player", 25)));
        final double simWeight = Math.max(0.01, Math.min(1, cfg().num("ml.synthetic.weight", 0.5)));
        final int minPlayers = cfg().integer("ml.training.min-players-per-class", 3);
        // the live rule of the CombatModel check: min-windows of the last 'windows' windows over the threshold
        dev.wasabi.detection.Check check = plugin.getDetection().getCheck("CombatModel");
        final int minWindows = Math.max(1, check == null ? 2 : check.getSettings().getInt("min-windows", 2));
        final int ruleWindows = Math.max(minWindows, check == null ? 4 : Math.min(16, check.getSettings().getInt("windows", 4)));
        final int windowTicks = Math.max(20, Math.min(200, check == null ? 40 : check.getSettings().getInt("window-ticks", 40)));
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                String[] report;
                try {
                    flush();
                    long start = System.currentTimeMillis();
                    List<ModelTrainer.Sample> samples = starter ? new ArrayList<ModelTrainer.Sample>() : readSamples(snapshot);
                    int realWindows = samples.size();
                    if (synthetic) {
                        for (ModelTrainer.Sample x : FightSimulator.generate(simPlayers, simPlayers * 2, simWindows, windowTicks, start)) {
                            samples.add(new ModelTrainer.Sample(x.player, x.features, x.label, starter ? 1.0 : simWeight));
                        }
                    }
                    // fresh simulated legit players only set thresholds (see ModelTrainer): a guard against flagging unusually good aim
                    List<ModelTrainer.Sample> crowd = FightSimulator.legitCrowd(Math.max(5, simPlayers), 60, windowTicks, start + 1);
                    ModelTrainer.Result r = ModelTrainer.train(samples, p, 5, fpr, minPlayers, minWindows, ruleWindows, crowd);
                    if (r.error != null) {
                        report = new String[]{Style.error("Not trained: " + r.error + "." + (synthetic ? "" : " (simulated fights are off)")),
                                Style.info("Label more fights with /wasabi ml label <player> <cheat|legit>.")};
                    } else {
                        GradientBoosting m = r.model;
                        m.meta.put("trained", Long.toString(System.currentTimeMillis()));
                        m.meta.put("threshold", Double.toString(r.threshold));
                        m.meta.put("window-threshold", Double.toString(r.windowThreshold));
                        m.meta.put("rule-threshold", Double.toString(r.ruleThreshold));
                        m.meta.put("source", starter || realWindows == 0 ? "simulated" : synthetic ? "real+simulated" : "real");
                        m.meta.put("real-players", r.realCheatPlayers + "/" + r.realLegitPlayers);
                        if (r.realCheatPlayersCaught >= 0) {
                            m.meta.put("real-caught", r.realCheatPlayersCaught + "/" + r.realCheatPlayers);
                            m.meta.put("real-flagged", r.realLegitPlayersFlagged + "/" + r.realLegitPlayers);
                        }
                        m.meta.put("auc", Double.toString(r.auc));
                        m.meta.put("schema", dev.wasabi.ml.network.NetworkProtocol.schema());
                        m.meta.put("honest-evidence", r.honestEvidenceCaught + "/" + r.cheatPlayers + " caught, " + r.honestEvidenceLegitFlagged + "/" + r.legitPlayers + " legit flagged");
                        m.meta.put("recall", Double.toString(r.windowRecall));
                        m.meta.put("fpr", Double.toString(r.windowFalsePositiveRate));
                        m.meta.put("windows", r.cheatWindows + "/" + r.legitWindows);
                        m.meta.put("players", r.cheatPlayers + "/" + r.legitPlayers);
                        m.meta.put("players-caught", r.cheatPlayersCaught + "/" + r.cheatPlayers);
                        m.meta.put("legit-flagged", r.legitPlayersFlagged + "/" + r.legitPlayers);
                        m.save(new File(dir, "model.txt"));
                        model = m;
                        boolean real = r.realCheatPlayersCaught >= 0;
                        report = new String[]{
                                Style.info(starter ? "Starter combat model trained on simulated fights only ({v}"
                                        + FightSimulator.Profile.values().length + "{t} play styles and cheats). Label real fights and run /wasabi ml train."
                                        : "Training data: real labelled fights" + (synthetic ? " + simulated fights (weight " + Text.fmt(simWeight) + ")" : "") + "."),
                                real ? Style.info("Real players it never saw: {v}" + r.realCheatPlayersCaught + "/" + r.realCheatPlayers
                                        + "{t} cheaters caught, {v}" + r.realLegitPlayersFlagged + "/" + r.realLegitPlayers + "{t} legit players flagged.")
                                        : Style.info("No real labelled fights in this model yet."),
                                Style.info("Combat model trained in " + (System.currentTimeMillis() - start) / 1000.0 + "s and loaded."),
                                Style.info("Data: {v}" + r.cheatWindows + "{t} cheating windows ({v}" + r.cheatPlayers + "{t} players), {v}"
                                        + r.legitWindows + "{t} legit windows ({v}" + r.legitPlayers + "{t} players)."),
                                Style.info("On players it never saw: AUC {v}" + Text.fmt3(r.auc) + "{t}, threshold {v}" + Text.fmt3(r.threshold)
                                        + "{t}, catches {v}" + Math.round(r.windowRecall * 100) + "%{t} of cheating windows at {v}"
                                        + Text.fmt3(r.windowFalsePositiveRate * 100) + "%{t} false windows."),
                                Style.info("Evidence rule (players it never saw, thresholds from other players): {v}" + r.honestEvidenceCaught + "/"
                                        + r.cheatPlayers + "{t} cheaters caught, {v}" + r.honestEvidenceLegitFlagged + "/" + r.legitPlayers
                                        + "{t} legit flagged {m}(old 2-of-4 rule: " + r.honestRuleCaught + " / " + r.honestRuleLegitFlagged + ")"),
                                r.legitPlayersFlagged > 0 || r.auc < 0.9 || !real || r.realCheatPlayers < 10 || r.realLegitPlayers < 10
                                        ? Style.error("Keep CombatModel experimental: " + (!real || r.realCheatPlayers < 10 || r.realLegitPlayers < 10
                                                ? "it needs at least 10 real labelled players per class" : "the model is not reliable enough yet")
                                                + ". Label more fights and retrain.")
                                        : Style.info("Looks usable. Watch it in verbose for a while before turning experimental off.")};
                    }
                } catch (IOException | RuntimeException e) {
                    plugin.getLog().error("Combat model training failed", e);
                    report = new String[]{Style.error("Training failed: " + e.getMessage() + " (see the console).")};
                } finally {
                    training.set(false);
                }
                final String[] lines = report;
                plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
                    @Override
                    public void run() {
                        for (String l : lines) sender.sendMessage(l);
                    }
                });
            }
        });
        return true;
    }

    private List<ModelTrainer.Sample> readSamples(List<Label> snapshot) throws IOException {
        List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.getName().startsWith("samples-") || !f.getName().endsWith(".csv")) continue;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String header = in.readLine();
                if (header == null || header.split(",").length != 3 + CombatFeatures.SIZE) {
                    plugin.getLog().warn("Skipping " + f.getName() + ": recorded by a different Wasabi version");
                    continue;
                }
                String line;
                int bad = 0;
                while ((line = in.readLine()) != null) {
                    String[] p = line.split(",");
                    if (p.length != 3 + CombatFeatures.SIZE) {
                        bad++;
                        continue;
                    }
                    try {
                        UUID uuid = UUID.fromString(p[1]);
                        int label = labelOf(snapshot, uuid, Long.parseLong(p[0]), (Integer.parseInt(p[2]) & 1) == 1);
                        if (label < 0) continue;
                        double[] x = new double[CombatFeatures.SIZE];
                        for (int i = 0; i < x.length; i++) x[i] = Double.parseDouble(p[3 + i]);
                        out.add(new ModelTrainer.Sample(p[1], x, label));
                    } catch (IllegalArgumentException e) {
                        bad++;
                    }
                }
                if (bad > 0) plugin.getLog().warn("Skipped " + bad + " unreadable lines in " + f.getName());
            }
        }
        return out;
    }

    public List<String> status() {
        List<String> l = new ArrayList<String>();
        long bytes = 0;
        int files = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (f.getName().startsWith("samples-")) {
            bytes += f.length();
            files++;
        }
        int cheat = 0, legit = 0;
        synchronized (labels) {
            for (Label lb : labels) if (lb.cheat) cheat++; else legit++;
        }
        l.add(Style.row("Recording", (recording() ? "{g}on" : "{b}off") + " {m}(" + recordedSession.get() + " windows since start, "
                + files + " files, " + bytes / 1024 + " KB)"));
        l.add(Style.row("Labels", "{v}" + cheat + "{t} cheating periods, {v}" + legit + "{t} legit periods"));
        GradientBoosting m = model;
        if (m == null) {
            l.add(Style.row("Model", "{b}none{t} - the CombatModel check is idle until you run /wasabi ml train"
                    + (cfg().bool("ml.starter-model", true) ? " (a starter model is trained on start)" : "")));
        } else {
            long trained = (long) m.metaDouble("trained", 0);
            String source = m.meta.get("source");
            l.add(Style.row("Model", "{v}" + m.treeCount() + "{t} trees, trained {v}"
                    + (trained > 0 ? dev.wasabi.util.TimeUtil.formatDate(trained, "yyyy-MM-dd HH:mm") : "?") + "{t} on {v}"
                    + ("simulated".equals(source) ? "simulated fights only" : "real+simulated".equals(source) ? "real + simulated fights"
                    : "real fights") + (m.meta.containsKey("real-caught") ? "{t} (real: caught {v}" + m.meta.get("real-caught")
                    + "{t}, legit flagged {v}" + m.meta.get("real-flagged") + "{t})" : "")));
            l.add(Style.row("Held-out", "AUC {v}" + Text.fmt3(m.metaDouble("auc", Double.NaN)) + "{t} threshold {v}"
                    + Text.fmt3(m.metaDouble("threshold", 0.95)) + "{t} recall {v}" + Math.round(m.metaDouble("recall", 0) * 100)
                    + "%{t} cheaters caught {v}" + m.meta.get("players-caught") + "{t} legit flagged {v}" + m.meta.get("legit-flagged")));
        }
        if (training.get()) l.add(Style.row("Training", "{a}running..."));
        return l;
    }

    /** The features that matter most to the current model, highest first. */
    public List<String> importance(int top) {
        List<String> out = new ArrayList<String>();
        GradientBoosting m = model;
        if (m == null) return out;
        final double[] imp = m.importance();
        Integer[] idx = new Integer[imp.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> Double.compare(imp[b], imp[a]));
        for (int i = 0; i < Math.min(top, idx.length); i++) {
            if (imp[idx[i]] <= 0) break;
            out.add(Style.row(CombatFeatures.NAMES[idx[i]], "{v}" + Math.round(imp[idx[i]] * 1000) / 10.0 + "%"));
        }
        return out;
    }
}
