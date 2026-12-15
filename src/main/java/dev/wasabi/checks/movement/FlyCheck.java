package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Rising higher (or falling slower) than gravity allows. Uses the prediction when the environment is certain and
 * an air-time / height-gain fallback (hovering, gliding) when it is not.
 */
public final class FlyCheck extends Check implements MoveCheck {

    private static final class State {
        final Buffer buffer = new Buffer();
        int airTicks;
        final double[] ys = new double[20];
        int index;
        int climbOrLiquidAgo = 1000;
        int coarseFlags;
    }

    public FlyCheck() {
        super("Fly", CheckCategory.MOVEMENT, "Gaining height or hovering in the air", false);
        type('A', "Prediction", "Rising higher or falling slower than gravity allows (fly, glide, high jump)");
        type('B', "Hover", "Staying airborne at a near-constant height (hover / airwalk)");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (r.exempt && !"no position".equals(r.exemptReason)) {
            s.airTicks = 0;
            return;
        }
        if (!r.exempt) {
            if (r.onLadder || r.inWeb || r.inWater || r.inLava || r.liquidNear || r.onSlime || r.nearEntity) s.climbOrLiquidAgo = 0;
            else s.climbOrLiquidAgo++;
        }
        hoverFallback(d, r, s);

        if (!r.isPredictable()) return;
        if (r.inWater || r.inLava || r.liquidNear) return;
        // stepping up from the ground onto a block is the Step check's job
        if (r.lastPredictedGround && r.clientGround && r.dy > 0) return;
        double threshold = opt("threshold", 0.015) + r.tolerance;
        double excess = (r.dy - r.predDy) - threshold;
        if (excess > 0) {
            if (s.buffer.add(1, 10) > optInt("buffer", 1)) {
                flag(d, 'A', Math.min(5, 1 + excess * 8), "dy=" + Text.fmt3(r.dy) + " pred=" + Text.fmt3(r.predDy)
                        + " air=" + s.airTicks + " ground=" + r.clientGround);
                setback(d);
            }
        } else {
            s.buffer.decay(opt("buffer-decay", 0.05));
        }
    }

    /** Hovering / slow descent while airborne for a long time, independent of the simulation. */
    private void hoverFallback(PlayerData d, MoveResult r, State s) {
        if (r.clientGround || s.climbOrLiquidAgo < 10 || r.ticksSinceVelocity < 60 || d.jumpAmp >= 0 || d.prevJumpAmp >= 0) {
            s.airTicks = 0;
            s.coarseFlags = 0;
            return;
        }
        s.airTicks++;
        s.ys[s.index] = r.toY;
        s.index = (s.index + 1) % s.ys.length;
        if (s.airTicks <= optInt("max-air-ticks", 40)) return;
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (double v : s.ys) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        // Long air time is legit only while falling or bouncing (large vertical range per second);
        // hovering / gliding keeps the player within a narrow band.
        double range = max - min;
        if (range < opt("min-vertical-range", 1.0)) {
            s.coarseFlags++;
            if (s.coarseFlags % 10 == 1) {
                flag(d, 'B', "hover air=" + s.airTicks + " range20t=" + Text.fmt3(range));
                setback(d);
            }
        }
    }
}
