package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Click statistics measured in client ticks (one movement packet = one tick, immune to network jitter).
 * Digging and block placing swings are excluded. Flags excessive sustained CPS and click intervals that are too
 * consistent for a human (low deviation with low kurtosis over a large sample), and randomised autoclickers: they
 * draw each delay evenly from a range, which gives a flat distribution (excess kurtosis -1.3 or lower) with no long
 * pauses, while human clicking peaks around one interval with occasional long gaps (kurtosis around 0 or above).
 */
public final class AutoClickerCheck extends Check implements PacketCheck {

    private static final class State {
        int ticksSinceSwing = 100;
        final double[] delays = new double[100];
        int count;
        final int[] swingsPerTick = new int[20];
        int tickIndex;
        int swingsThisTick;
        int consistencyStreak;
        int uniformStreak;
        long lastCpsRecord;
    }

    public AutoClickerCheck() {
        super("AutoClicker", CheckCategory.COMBAT, "Clicking too fast or too consistently", false);
        type('A', "CPS", "Clicking faster than the configured limit");
        type('B', "Randomised", "Randomised clickers: a flat delay spread with no human pauses");
        type('C', "Consistency", "Clicking with too little variation between clicks");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            s.swingsPerTick[s.tickIndex] = s.swingsThisTick;
            s.tickIndex = (s.tickIndex + 1) % s.swingsPerTick.length;
            s.swingsThisTick = 0;
            if (s.ticksSinceSwing < 1000) s.ticksSinceSwing++;
            return;
        }
        if (p.type == PacketType.BLOCK_DIG && "START_DESTROY_BLOCK".equals(p.action)) {
            s.count = 0; // mining is not clicking
            return;
        }
        if (p.type != PacketType.ARM_ANIMATION) return;
        if (d.digging || d.placesThisTick > 0 || d.digsThisTick > 0) return;
        s.swingsThisTick++;
        int delay = s.ticksSinceSwing;
        s.ticksSinceSwing = 0;
        if (delay > 8) return; // pause between click streaks
        s.delays[s.count++] = delay;
        int cps = 0;
        for (int v : s.swingsPerTick) cps += v;
        int maxCps = optInt("max-cps", 20);
        long nowMs = System.currentTimeMillis();
        if (plugin != null && s.count >= 20 && nowMs - s.lastCpsRecord >= 1000) {
            s.lastCpsRecord = nowMs;
            plugin.getCalibration().record("cps", cps, d);
        }
        if (cps > maxCps && s.count >= 20) {
            flag(d, 'A', Math.min(4, (cps - maxCps) / 3.0 + 1), "cps=" + cps + " limit=" + maxCps
                    + (plugin == null ? "" : plugin.getCalibration().describe("cps", cps)));
        }
        int sample = optInt("sample-size", 100);
        if (s.count >= Math.min(sample, s.delays.length)) {
            analyse(d, s, s.count);
            s.count = 0;
        }
    }

    private void analyse(PlayerData d, State s, int n) {
        double mean = MathUtil.mean(s.delays, n);
        if (mean <= 0) return;
        double avgCps = 20.0 / mean;
        // Tick quantisation makes very high click rates look uniform for everyone, so the consistency rule is only
        // applied in the range where human timing visibly spreads across several tick values.
        if (avgCps < opt("min-cps-for-consistency", 9) || avgCps > opt("max-cps-for-consistency", 14)) {
            s.consistencyStreak = 0;
            return;
        }
        double std = MathUtil.stdDev(s.delays, n);
        double kurt = MathUtil.kurtosis(s.delays, n);
        int distinct = MathUtil.distinct(s.delays, n, 0.5);
        boolean robotic = std < opt("min-deviation", 0.35) && distinct <= 2;
        // randomised clickers: delays drawn evenly from a small range -> flat distribution and no long pauses
        int outliers = 0;
        for (int i = 0; i < n; i++) if (s.delays[i] >= mean + 2.5 * Math.max(0.5, std)) outliers++;
        boolean uniform = distinct >= 3 && kurt < opt("max-kurtosis-randomized", -1.2) && outliers == 0;
        if (uniform) {
            if (++s.uniformStreak >= optInt("randomized-samples", 2)) {
                flag(d, 'B', "randomised clicking cps=" + Text.fmt(avgCps) + " kurt=" + Text.fmt3(kurt) + " distinct=" + distinct + " no pauses");
            }
        } else {
            s.uniformStreak = 0;
        }
        if (robotic) {
            s.consistencyStreak++;
            if (s.consistencyStreak >= optInt("consistency-samples", 2)) {
                flag(d, 'C', "consistent clicking cps=" + Text.fmt(avgCps) + " std=" + Text.fmt3(std) + " kurt=" + Text.fmt(kurt)
                        + " distinct=" + distinct);
            }
        } else {
            s.consistencyStreak = 0;
        }
    }
}
