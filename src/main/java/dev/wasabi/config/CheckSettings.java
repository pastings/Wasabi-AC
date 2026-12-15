package dev.wasabi.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable per-check settings snapshot. A new instance is built on every (re)load and swapped in
 * atomically, so packet threads never observe a half-updated configuration.
 * Runtime toggles (GUI enable / silent) create a modified copy via {@link #withEnabled} / {@link #withSilent}.
 */
public final class CheckSettings {

    public final boolean enabled;
    public final boolean experimental;
    public final boolean silent;
    /** Whether the check may set back / cancel the offending action. */
    public final boolean mitigation;
    public final double vlPerFlag;
    public final long decayIntervalMs;
    public final double decayAmount;
    public final double alertThreshold;
    public final double escalatedThreshold;
    public final double maxVl;
    public final List<PunishmentStep> punishments;
    private final Map<String, Object> options;

    public CheckSettings(boolean enabled, boolean experimental, boolean silent, boolean mitigation, double vlPerFlag,
                         long decayIntervalMs, double decayAmount, double alertThreshold, double escalatedThreshold,
                         double maxVl, List<PunishmentStep> punishments, Map<String, Object> options) {
        this.enabled = enabled;
        this.experimental = experimental;
        this.silent = silent;
        this.mitigation = mitigation;
        this.vlPerFlag = vlPerFlag;
        this.decayIntervalMs = decayIntervalMs;
        this.decayAmount = decayAmount;
        this.alertThreshold = alertThreshold;
        this.escalatedThreshold = escalatedThreshold;
        this.maxVl = maxVl;
        List<PunishmentStep> sorted = new ArrayList<PunishmentStep>(punishments);
        Collections.sort(sorted, new Comparator<PunishmentStep>() {
            @Override
            public int compare(PunishmentStep a, PunishmentStep b) {
                return Double.compare(a.getThreshold(), b.getThreshold());
            }
        });
        this.punishments = Collections.unmodifiableList(sorted);
        this.options = Collections.unmodifiableMap(new HashMap<String, Object>(options));
    }

    /** Settings used for checks that have no configuration section (e.g. API-registered checks). */
    public static CheckSettings defaults(double standard, double escalated) {
        return new CheckSettings(true, false, false, true, 1.0, 30000L, 1.0, standard, escalated, 200,
                Collections.<PunishmentStep>emptyList(), Collections.<String, Object>emptyMap());
    }

    public static CheckSettings load(ConfigurationSection s, double defStandard, double defEscalated, List<String> problems, String path) {
        if (s == null) return defaults(defStandard, defEscalated);
        List<PunishmentStep> steps = new ArrayList<PunishmentStep>();
        for (String raw : s.getStringList("punishments")) {
            try {
                steps.add(PunishmentStep.parse(raw));
            } catch (IllegalArgumentException e) {
                problems.add(path + ".punishments: " + e.getMessage() + " (ignored)");
            }
        }
        Map<String, Object> opts = new HashMap<String, Object>();
        ConfigurationSection o = s.getConfigurationSection("options");
        if (o != null) {
            for (String k : o.getKeys(false)) opts.put(k, o.get(k));
        }
        double vlPer = s.getDouble("vl-per-flag", 1.0);
        if (vlPer <= 0) {
            problems.add(path + ".vl-per-flag must be > 0, using 1.0");
            vlPer = 1.0;
        }
        double decayInterval = s.getDouble("decay.interval-seconds", 30);
        if (decayInterval <= 0) {
            problems.add(path + ".decay.interval-seconds must be > 0, using 30");
            decayInterval = 30;
        }
        double decayAmount = s.getDouble("decay.amount", 1.0);
        if (decayAmount < 0) {
            problems.add(path + ".decay.amount must be >= 0, using 1.0");
            decayAmount = 1.0;
        }
        double alert = s.getDouble("alert-threshold", defStandard);
        double esc = s.getDouble("escalated-threshold", defEscalated);
        if (esc < alert) problems.add(path + ": escalated-threshold (" + esc + ") is below alert-threshold (" + alert + ")");
        return new CheckSettings(
                s.getBoolean("enabled", true),
                s.getBoolean("experimental", false),
                s.getBoolean("silent", false),
                s.getBoolean("mitigation", true),
                vlPer,
                (long) (decayInterval * 1000L),
                decayAmount,
                alert,
                esc,
                Math.max(1, s.getDouble("max-vl", 200)),
                steps,
                opts);
    }

    public CheckSettings withEnabled(boolean value) {
        return new CheckSettings(value, experimental, silent, mitigation, vlPerFlag, decayIntervalMs, decayAmount,
                alertThreshold, escalatedThreshold, maxVl, punishments, options);
    }

    public CheckSettings withSilent(boolean value) {
        return new CheckSettings(enabled, experimental, value, mitigation, vlPerFlag, decayIntervalMs, decayAmount,
                alertThreshold, escalatedThreshold, maxVl, punishments, options);
    }

    public double getDouble(String key, double def) {
        Object o = options.get(key);
        return o instanceof Number ? ((Number) o).doubleValue() : def;
    }

    public int getInt(String key, int def) {
        Object o = options.get(key);
        return o instanceof Number ? ((Number) o).intValue() : def;
    }

    public boolean getBoolean(String key, boolean def) {
        Object o = options.get(key);
        return o instanceof Boolean ? (Boolean) o : def;
    }

    public String getString(String key, String def) {
        Object o = options.get(key);
        return o != null ? o.toString() : def;
    }

    @SuppressWarnings("unchecked")
    public List<String> getStringList(String key) {
        Object o = options.get(key);
        if (o instanceof List) {
            List<String> out = new ArrayList<String>();
            for (Object e : (List<Object>) o) out.add(String.valueOf(e));
            return out;
        }
        return Collections.emptyList();
    }
}
