package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Statistical aim assistance: during combat, yaw changes that are not a whole number of mouse steps for the
 * player's resolved sensitivity. Experimental by default: OptiFine zoom and sensitivity changes mid-fight produce
 * the same signal, so it only ever produces verbose output unless configured otherwise.
 */
public final class AimAssistCheck extends Check implements MoveCheck {

    private static final class State {
        int samples, misaligned;
    }

    public AimAssistCheck() {
        super("AimAssist", CheckCategory.COMBAT, "Rotations that do not come from mouse input", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasLook || d.sensitivity.isCinematic() || !d.sensitivity.isResolved()) return;
        if (r.ticksSinceTeleport < 3 || System.currentTimeMillis() - d.lastAttackTime > 1000) return;
        float dy = Math.abs(r.deltaYaw);
        if (dy < 0.5 || dy > 40 || Math.abs(r.yaw) > 2000) return; // float precision degrades at large yaw
        double step = d.sensitivity.getStep();
        double ratio = dy / step;
        double mis = Math.abs(ratio - Math.rint(ratio));
        State s = state(d);
        s.samples++;
        if (mis > opt("misalignment", 0.1)) s.misaligned++;
        int window = optInt("samples", 60);
        if (s.samples >= window) {
            double fraction = s.misaligned / (double) s.samples;
            if (fraction > opt("max-fraction", 0.6)) {
                flag(d, "yaw misaligned " + Text.fmt(fraction * 100) + "% of " + s.samples + " samples (sens "
                        + Math.round(d.sensitivity.getSensitivity() * 100) + "%)");
            }
            s.samples = 0;
            s.misaligned = 0;
        }
    }
}
