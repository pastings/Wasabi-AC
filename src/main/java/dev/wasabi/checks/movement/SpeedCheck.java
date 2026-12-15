package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.prediction.PredictionEngine;
import dev.wasabi.util.Text;

/**
 * Horizontal movement on (or leaving) the ground that the 1.8.9 movement simulation cannot reproduce with any
 * legitimate input. When the environment is uncertain a coarse absolute speed ceiling is used instead.
 */
public final class SpeedCheck extends Check implements MoveCheck {

    private static final class State {
        final Buffer buffer = new Buffer();
        final Buffer coarse = new Buffer();
    }

    public SpeedCheck() {
        super("Speed", CheckCategory.MOVEMENT, "Moving faster than possible on the ground", false);
        type('A', "Prediction", "Horizontal movement the 1.8.9 simulation cannot reproduce (bhop, strafe, ground speed)");
        type('B', "Omitted", "Too much distance after omitted position ticks (timer-style catch-up)");
        type('C', "Ceiling", "Over the absolute speed ceiling where the environment is uncertain");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos || r.exempt) return;
        State s = state(d);
        if (r.inWater || r.inLava || r.liquidNear) return; // Jesus handles liquids
        boolean groundMove = r.lastPredictedGround || r.predictedGround;
        if (!groundMove) return; // AirMovement handles airborne moves

        if (r.uncertain) {
            if (r.skipBounded) {
                // after omitted position ticks: one simulated tick + 0.03 omitted drift + 0.03 unknown start motion
                double limit = opt("threshold", 0.03) + 0.06 + r.tolerance;
                if (r.offsetH > limit) {
                    if (s.buffer.add(1, 10) > optInt("buffer", 2)) {
                        flag(d, 'B', Math.min(5, 1 + (r.offsetH - limit) * 10), "offset=" + Text.fmt3(r.offsetH) + " dist="
                                + Text.fmt3(r.distH) + " after " + r.unknownTicks + " omitted ticks");
                        setback(d);
                    }
                }
                return;
            }
            coarse(d, r, s);
            return;
        }
        double threshold = opt("threshold", 0.03) + r.tolerance;
        double excess = r.offsetH - threshold;
        if (excess > 0) {
            if (s.buffer.add(1, 10) > optInt("buffer", 2)) {
                flag(d, 'A', Math.min(5, 1 + excess * 10), "offset=" + Text.fmt3(r.offsetH) + " dist=" + Text.fmt3(r.distH)
                        + " pred=" + Text.fmt3(Math.hypot(r.predDx, r.predDz)) + " ground=" + r.clientGround
                        + (plugin == null ? "" : plugin.getCalibration().describe("move-offset", r.offsetH)));
                setback(d);
            }
        } else {
            s.buffer.decay(opt("buffer-decay", 0.05));
        }
    }

    /** Uncertain environment: compare with a generous ceiling derived from the player's attributes. */
    private void coarse(PlayerData d, MoveResult r, State s) {
        double base = PredictionEngine.attributeSpeed(d.walkSpeed, Math.max(d.speedAmp, d.prevSpeedAmp), -1, true);
        // sprint-jump on ice under a block can briefly reach ~1.0 b/t at base speed; scale by attribute
        double limit = opt("coarse-limit", 1.05) * (base / 0.13) + Math.hypot(r.startMotionX, r.startMotionZ) * 0.2;
        if (r.ticksSinceVelocity < 40 || r.onSlime || r.nearEntity) return;
        if (r.distH > limit) {
            if (s.coarse.add(1, 10) > 2) {
                flag(d, 'C', "coarse dist=" + Text.fmt3(r.distH) + " limit=" + Text.fmt3(limit) + " (" + r.uncertainReason + ")");
                setback(d);
            }
        } else {
            s.coarse.decay(0.1);
        }
    }
}
