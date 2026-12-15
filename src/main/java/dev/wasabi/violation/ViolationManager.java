package dev.wasabi.violation;

import dev.wasabi.Wasabi;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.detection.Check;
import dev.wasabi.player.PlayerData;

import java.util.Map;

/**
 * Per-check violation levels with independent decay. Main thread only.
 * <ul>
 *   <li>Each check decays by {@code decay.amount} every {@code decay.interval-seconds}.</li>
 *   <li>VLs never go below zero and are capped at {@code max-vl}.</li>
 *   <li>Optionally, decay is suspended while the player keeps flagging the check
 *       ({@code violations.suspend-decay-seconds}).</li>
 * </ul>
 */
public final class ViolationManager {

    private final Wasabi plugin;

    public ViolationManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public ViolationRecord add(PlayerData d, Check c, double amount, long time) {
        ViolationRecord r = d.violation(c.getId(), c.getName());
        CheckSettings s = c.getSettings();
        double cap = plugin.getConfiguration().num("violations.max-vl-per-second", 6);
        if (cap > 0 && amount > 0) {
            if (time - r.rateWindowStart >= 1000) {
                r.rateWindowStart = time;
                r.rateWindowVl = 0;
            }
            double room = Math.max(0, cap - r.rateWindowVl);
            amount = Math.min(amount, room);
            r.rateWindowVl += amount;
        }
        r.vl = Math.min(s.maxVl, Math.max(0, r.vl + amount));
        r.peak = Math.max(r.peak, r.vl);
        r.lastFlag = time;
        r.flags++;
        r.flagsThisSession++;
        return r;
    }

    public double get(PlayerData d, Check c) {
        ViolationRecord r = d.violationIfPresent(c.getId());
        return r == null ? 0 : r.vl;
    }

    /** Clears one check, or all checks when {@code c} is null. */
    public void clear(PlayerData d, Check c) {
        if (c != null) {
            ViolationRecord r = d.violationIfPresent(c.getId());
            if (r != null) r.reset();
            return;
        }
        for (ViolationRecord r : d.violations()) if (r != null) r.reset();
    }

    /** Runs once per second. */
    public void decayTick() {
        long now = System.currentTimeMillis();
        long suspend = (long) (plugin.getConfiguration().num("violations.suspend-decay-seconds", 0) * 1000);
        for (PlayerData d : plugin.getPlayers().all()) {
            for (Check c : plugin.getDetection().getChecks()) {
                ViolationRecord r = d.violationIfPresent(c.getId());
                if (r == null || r.vl <= 0) continue;
                CheckSettings s = c.getSettings();
                if (now - r.lastDecay < s.decayIntervalMs) continue;
                r.lastDecay = now;
                if (suspend > 0 && now - r.lastFlag < suspend) continue;
                r.vl = Math.max(0, r.vl - s.decayAmount);
                afterDecrease(r, s);
            }
        }
    }

    private static void afterDecrease(ViolationRecord r, CheckSettings s) {
        // re-arm punishment rungs and escalation once the VL has fallen below them again
        java.util.Iterator<Double> it = r.executedThresholds.iterator();
        while (it.hasNext()) if (r.vl < it.next()) it.remove();
        if (r.vl < s.escalatedThreshold) r.escalatedAlerted = false;
    }

    /** Restores VLs saved at the end of the previous session, applying the decay that happened while offline. */
    public void restore(PlayerData d, Map<String, Double> saved) {
        if (saved == null || saved.isEmpty() || d.quit) return;
        Double savedAt = saved.get("__time");
        long elapsed = savedAt == null ? 0 : Math.max(0, System.currentTimeMillis() - savedAt.longValue());
        for (Map.Entry<String, Double> e : saved.entrySet()) {
            if (e.getKey().equals("__time")) continue;
            Check c = plugin.getDetection().getCheck(e.getKey());
            if (c == null) continue;
            CheckSettings s = c.getSettings();
            double decayed = e.getValue() - (elapsed / (double) s.decayIntervalMs) * s.decayAmount;
            if (decayed <= 0) continue;
            ViolationRecord r = d.violation(c.getId(), c.getName());
            r.vl = Math.min(s.maxVl, r.vl + decayed);
            // thresholds already passed in the previous session are not re-executed for the restored amount
            for (dev.wasabi.config.PunishmentStep step : s.punishments) {
                if (r.vl >= step.getThreshold()) r.executedThresholds.add(step.getThreshold());
            }
        }
    }
}
