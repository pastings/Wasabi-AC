package dev.wasabi.checks.movement;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/** Stepping up higher than the 0.6 block step height (or jump height) in a single tick. */
public final class StepCheck extends Check implements MoveCheck {

    public StepCheck() {
        super("Step", CheckCategory.MOVEMENT, "Stepping up blocks higher than vanilla allows", false);
        type('A', "Prediction", "Stepping up higher than the 0.6-block step (step, packet step)");
        type('B', "Ceiling", "Rising faster than any vanilla step where the environment is uncertain");
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos || r.exempt || r.dy <= 0) return;
        if (!(r.lastClientGround && r.clientGround)) return;
        if (r.inWater || r.inLava || r.onLadder || r.onSlime || r.ticksSinceVelocity < 20) return;
        if (r.isPredictable()) {
            double threshold = opt("threshold", 0.015) + r.tolerance;
            if (r.lastPredictedGround && r.dy - r.predDy > threshold && r.dy > 0.1) {
                flag(d, 'A', Math.min(5, 1 + (r.dy - r.predDy) * 4), "dy=" + Text.fmt3(r.dy) + " pred=" + Text.fmt3(r.predDy));
                setback(d);
            }
            return;
        }
        // uncertain surroundings: absolute ceiling
        double limit = Math.max(0.6, 0.42 + 0.1 * (Math.max(d.jumpAmp, d.prevJumpAmp) + 1)) + 0.01;
        if (r.dy > limit) {
            flag(d, 'B', "coarse dy=" + Text.fmt3(r.dy) + " limit=" + Text.fmt3(limit));
            setback(d);
        }
    }
}
