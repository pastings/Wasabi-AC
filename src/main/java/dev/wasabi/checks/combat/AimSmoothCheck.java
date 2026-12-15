package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Smoothed aim. Most KillAuras and aimbots no longer snap: each tick they turn a fixed share of the remaining angle
 * to the target ("smooth rotations", e.g. 35% of the error per tick, sometimes with a little noise). That makes the
 * ratio <i>yaw turned this tick / yaw error before the tick</i> nearly constant. A human hand overshoots, pauses,
 * corrects and reacts late, so the same ratio jumps around wildly from tick to tick.
 * <p>
 * During combat (an attack in the last {@code combat-ms}) and while the target is clearly off-centre (error above
 * {@code min-error} degrees), the ratio is collected; over {@code samples} ticks the coefficient of variation
 * (deviation / mean) is computed. A low variation with a mean between 5% and 95% flags. The error is measured
 * against the target's latest server position, which only adds noise (making the check miss, never flag).
 * <p>
 * Limitations: aimbots with heavy randomisation of the factor, or that aim at random points on the body, look human
 * here; Rotation and AimAssist judge mouse-step alignment instead.
 */
public final class AimSmoothCheck extends Check implements MoveCheck {

    private static final class State {
        double prevError = Double.NaN;
        final double[] ratios = new double[120];
        int count;
        int streak;
    }

    public AimSmoothCheck() {
        super("AimSmooth", CheckCategory.COMBAT, "Aim that closes a constant share of the angle to the target each tick", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        long now = System.currentTimeMillis();
        if (!r.hasLook || r.ticksSinceTeleport < 3 || now - d.lastAttackTime > optInt("combat-ms", 800) || d.sensitivity.isCinematic()) {
            s.prevError = Double.NaN;
            return;
        }
        EntityTracker.Tracked t = plugin.getEntityTracker().get(d.lastAttackedEntity);
        double[] p = t == null || d.worldName == null || !d.worldName.equals(t.world) ? null : t.latest();
        if (p == null) {
            s.prevError = Double.NaN;
            return;
        }
        double ex = d.x, ey = d.y + d.eyeHeight(), ez = d.z;
        double tx = p[0] - ex, tz = p[2] - ez;
        double dist = Math.sqrt(tx * tx + tz * tz);
        if (dist < 0.8 || dist > 6) {
            s.prevError = Double.NaN;
            return;
        }
        double targetYaw = Math.toDegrees(Math.atan2(-tx, tz));
        // error before this tick's rotation, and the turn made towards it
        double before = s.prevError;
        double after = MathUtil.wrapDegrees(targetYaw - d.yaw);
        s.prevError = after;
        if (Double.isNaN(before)) return;
        double minErr = opt("min-error", 4.0);
        if (Math.abs(before) < minErr) return;
        double turned = r.deltaYaw;
        if (Math.abs(turned) < 0.2) return;            // not tracking this tick
        double ratio = turned / before;                 // share of the error closed (negative = turned away)
        if (ratio <= 0 || ratio > 1.5) return;
        s.ratios[s.count++] = ratio;
        int window = Math.max(20, Math.min(s.ratios.length, optInt("samples", 40)));
        if (s.count < window) return;
        double mean = MathUtil.mean(s.ratios, window);
        double cv = mean <= 0 ? 99 : MathUtil.stdDev(s.ratios, window) / mean;
        s.count = 0;
        if (mean > 0.05 && mean < 0.95 && cv < opt("max-variation", 0.18)) {
            if (++s.streak >= optInt("windows", 2)) {
                flag(d, Math.min(3, 1 + (opt("max-variation", 0.18) - cv) * 10), "closes " + Text.fmt(mean * 100) + "% of the aim error per tick, variation "
                        + Text.fmt3(cv) + " over " + window + " ticks");
            }
        } else {
            s.streak = Math.max(0, s.streak - 1);
            debug(d, "smooth ratio mean " + Text.fmt3(mean) + " cv " + Text.fmt3(cv));
        }
    }
}
