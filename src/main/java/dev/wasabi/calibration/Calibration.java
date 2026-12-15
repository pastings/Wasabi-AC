package dev.wasabi.calibration;

import dev.wasabi.Wasabi;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-calibrated checks: Wasabi learns how this server's legit players actually play (reach of hits, how far
 * off-centre hits land, CPS, movement prediction offsets) and
 * <ul>
 *   <li>adds to flags where the value sits in that population ("higher than 99.98% of 41,220 hits on this server"),</li>
 *   <li>shows the population next to the configured thresholds and suggests thresholds that fit this server
 *   ({@code /wasabi calibrate}), applying them on request or automatically ({@code calibration.auto-apply}).</li>
 * </ul>
 * Only players without a real (non-experimental) flag for {@code calibration.clean-minutes}, online for a minute,
 * on 1.8 and in survival / adventure are counted, so cheaters do not teach Wasabi that cheating is normal.
 */
public final class Calibration {

    /** A threshold that can be tuned from a population. */
    private static final class Tunable {
        final String metric, path, label;
        final double quantile, offset, lo, hi;
        final boolean integer;

        Tunable(String metric, String path, String label, double quantile, double offset, double lo, double hi, boolean integer) {
            this.metric = metric;
            this.path = path;
            this.label = label;
            this.quantile = quantile;
            this.offset = offset;
            this.lo = lo;
            this.hi = hi;
            this.integer = integer;
        }

        String show(double v) {
            return integer && !Double.isNaN(v) ? Long.toString(Math.round(v)) : Text.fmt3(v);
        }

        double suggest(Population p) {
            double v = p.quantile(quantile) + offset;
            v = Math.max(lo, Math.min(hi, v));
            return integer ? Math.ceil(v) : Math.round(v * 1000) / 1000.0;
        }
    }

    private final Wasabi plugin;
    private final File file;
    private final Map<String, Population> metrics = new LinkedHashMap<String, Population>();
    private final List<Tunable> tunables = new ArrayList<Tunable>();
    private BukkitTask saveTask;
    private long lastFade = System.currentTimeMillis();

    public Calibration(Wasabi plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "calibration.yml");
        add(new Population("reach", "blocks", "hits", 0, 6, 1200));
        add(new Population("hit-angle", "deg", "hits", 0, 90, 900));
        add(new Population("cps", "cps", "seconds of clicking", 0, 40, 40));
        add(new Population("move-offset", "blocks", "moves", 0, 0.5, 1000));
        // reach: legit hits are at most 3.0; the tolerance absorbs this server's measurement error
        tunables.add(new Tunable("reach", "checks.combat.reach.options.tolerance", "Reach tolerance", 0.9999, 0.02 - 3.0, 0.0, 0.3, false));
        tunables.add(new Tunable("cps", "checks.combat.autoclicker.options.max-cps", "AutoClicker (A) max CPS", 0.9999, 2, 16, 30, true));
    }

    private void add(Population p) {
        metrics.put(p.name, p);
    }

    public Population get(String name) {
        return metrics.get(name);
    }

    public boolean enabled() {
        return plugin.getConfiguration().bool("calibration.enabled", true);
    }

    public void start() {
        if (file.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
            for (Population p : metrics.values()) {
                if (!p.load(y.getString("metrics." + p.name))) {
                    if (y.contains("metrics." + p.name)) plugin.getLog().warn("calibration.yml: " + p.name + " was saved with a different layout; starting it fresh");
                }
            }
            lastFade = y.getLong("last-fade", System.currentTimeMillis());
        }
        saveTask = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::maintain, 6000L, 6000L);
    }

    public void stop() {
        if (saveTask != null) saveTask.cancel();
        save();
    }

    /** Every 5 minutes (async): fade old data a little and save. */
    private void maintain() {
        double perDay = Math.max(0.5, Math.min(1, plugin.getConfiguration().num("calibration.keep-per-day", 0.97)));
        long now = System.currentTimeMillis();
        double days = (now - lastFade) / 86400000.0;
        if (days > 0.01 && perDay < 1) {
            double f = Math.pow(perDay, days);
            for (Population p : metrics.values()) p.fade(f);
            lastFade = now;
        }
        save();
        if (plugin.getConfiguration().bool("calibration.auto-apply", false)) {
            plugin.getServer().getScheduler().runTask(plugin, () -> applyAll(null));
        }
    }

    private synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("last-fade", lastFade);
        for (Population p : metrics.values()) y.set("metrics." + p.name, p.save());
        try {
            File tmp = new File(file.getParentFile(), "calibration.yml.tmp");
            y.save(tmp);
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLog().error("Saving calibration.yml", e);
        }
    }

    /** True when this player's play may teach the population (called on any thread). */
    public boolean eligible(PlayerData d) {
        if (!enabled()) return false;
        long now = System.currentTimeMillis();
        long clean = plugin.getConfiguration().integer("calibration.clean-minutes", 10) * 60000L;
        return now - d.joinTime > 60000 && now - d.lastRealFlag > clean && d.legacyClient() && (d.gameMode == 0 || d.gameMode == 2);
    }

    public void record(String metric, double value, PlayerData d) {
        Population p = metrics.get(metric);
        if (p != null && eligible(d)) p.record(value);
    }

    /** " (higher than 99.98% of 41,220 hits on this server)" or "" while there is too little data. */
    public String describe(String metric, double value) {
        Population p = metrics.get(metric);
        if (p == null || !enabled()) return "";
        String s = p.describe(value, plugin.getConfiguration().num("calibration.min-samples", 2000));
        return s == null ? "" : " (" + s + ")";
    }

    /** Lines for /wasabi calibrate. */
    public List<String> report() {
        List<String> l = new ArrayList<String>();
        for (Population p : metrics.values()) {
            double n = p.samples();
            if (n < 1) {
                l.add(Style.row(p.name, "{m}no data yet"));
                continue;
            }
            l.add(Style.row(p.name, "{v}" + String.format(java.util.Locale.ROOT, "%,d", Math.round(n)) + " {m}" + p.what + "  {t}median {v}"
                    + Text.fmt3(p.quantile(0.5)) + " {t}p99 {v}" + Text.fmt3(p.quantile(0.99)) + " {t}p99.9 {v}" + Text.fmt3(p.quantile(0.999))
                    + " {t}p99.99 {v}" + Text.fmt3(p.quantile(0.9999)) + " {m}" + p.unit));
        }
        double min = plugin.getConfiguration().num("calibration.min-samples-to-apply", 20000);
        for (Tunable t : tunables) {
            Population p = metrics.get(t.metric);
            double current = plugin.getConfiguration().num(t.path, Double.NaN);
            if (p.samples() < min) {
                l.add(Style.row(t.label, "{v}" + t.show(current) + " {m}(suggestion after " + String.format(java.util.Locale.ROOT, "%,d", Math.round(min))
                        + " " + p.what + ", have " + String.format(java.util.Locale.ROOT, "%,d", Math.round(p.samples())) + ")"));
            } else {
                double s = t.suggest(p);
                l.add(Style.row(t.label, "{v}" + t.show(current) + " {t}-> suggested {v}" + t.show(s) + (Math.abs(s - current) < 1.0E-9 ? " {g}(matches)" : "")));
            }
        }
        return l;
    }

    /** Applies every suggestion with enough data; returns what changed. Main thread. */
    public List<String> applyAll(String only) {
        List<String> changed = new ArrayList<String>();
        double min = plugin.getConfiguration().num("calibration.min-samples-to-apply", 20000);
        for (Tunable t : tunables) {
            if (only != null && !t.metric.equalsIgnoreCase(only)) continue;
            Population p = metrics.get(t.metric);
            if (p.samples() < min) continue;
            double s = t.suggest(p), current = plugin.getConfiguration().num(t.path, Double.NaN);
            if (!Double.isNaN(current) && Math.abs(s - current) < 1.0E-9) continue;
            try {
                plugin.getConfiguration().setAndSave(t.path, t.integer ? (Object) (int) s : (Object) s);
                changed.add(t.label + ": " + t.show(current) + " -> " + t.show(s));
                plugin.getLog().info("Calibration set " + t.path + " to " + s + " (from " + current + ")");
            } catch (IOException e) {
                plugin.getLog().error("Writing calibrated " + t.path, e);
            }
        }
        if (!changed.isEmpty()) plugin.getDetection().reloadSettings();
        return changed;
    }
}
