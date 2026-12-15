package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/** Horizontal acceleration while airborne that 1.8 air control (0.02 / 0.026 sprinting) cannot produce. */
public final class AirMovementCheck extends Check implements MoveCheck {

    public AirMovementCheck() {
        super("AirMovement", CheckCategory.MOVEMENT, "Impossible horizontal control while airborne", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.isPredictable()) return;
        if (r.lastPredictedGround || r.predictedGround || r.inWater || r.inLava || r.liquidNear || r.onLadder) return;
        Buffer b = state(d);
        double threshold = opt("threshold", 0.02) + r.tolerance;
        double excess = r.offsetH - threshold;
        if (excess > 0) {
            if (b.add(1, 10) > optInt("buffer", 2)) {
                flag(d, Math.min(5, 1 + excess * 15), "offsetH=" + Text.fmt3(r.offsetH) + " dist=" + Text.fmt3(r.distH)
                        + " pred=" + Text.fmt3(Math.hypot(r.predDx, r.predDz)) + " strafe=" + r.strafe + " fwd=" + r.forward);
                setback(d);
            }
        } else {
            b.decay(opt("buffer-decay", 0.05));
        }
    }
}
