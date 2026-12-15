package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Vertical motion lower than physics allows: fast-fall, low-hop / y-port speed, shortened jumps.
 * (Higher than allowed is {@link FlyCheck}.)
 */
public final class MotionCheck extends Check implements MoveCheck {

    public MotionCheck() {
        super("Motion", CheckCategory.MOVEMENT, "Invalid vertical motion (fast fall, low hops)", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.isPredictable() || r.inWater || r.inLava || r.liquidNear || r.onLadder || r.inWeb) return;
        Buffer b = state(d);
        double threshold = opt("threshold", 0.015) + r.tolerance;
        double excess = (r.predDy - r.dy) - threshold;
        // landing early on the ground is a ground-collision difference, handled by GroundSpoof
        if (excess > 0 && !(r.predictedGround && r.clientGround)) {
            if (b.add(1, 10) > optInt("buffer", 2)) {
                flag(d, Math.min(5, 1 + excess * 8), "dy=" + Text.fmt3(r.dy) + " pred=" + Text.fmt3(r.predDy)
                        + " startMotionY=" + Text.fmt3(r.startMotionY));
                setback(d);
            }
        } else {
            b.decay(opt("buffer-decay", 0.05));
        }
    }
}
