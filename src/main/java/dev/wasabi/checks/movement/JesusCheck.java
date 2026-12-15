package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.BlockShapes;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/** Walking on liquids or moving through them faster than water / lava physics allow. */
public final class JesusCheck extends Check implements MoveCheck {

    private static final class State {
        final Buffer offset = new Buffer();
        final Buffer walk = new Buffer();
    }

    public JesusCheck() {
        super("Jesus", CheckCategory.MOVEMENT, "Walking on or speeding through liquids", false);
        type('A', "Solid", "Standing on top of a liquid like it is solid");
        type('B', "Speed", "Moving through liquids faster than the water physics allow");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos || r.exempt) return;
        State s = state(d);
        if (!(r.inWater || r.inLava || r.liquidNear)) {
            s.offset.decay(0.1);
            s.walk.decay(0.1);
            return;
        }
        if (!r.uncertain && r.clientGround && !r.predictedGround) {
            int below = d.collision.getId(MathUtil.floor(r.toX), MathUtil.floor(r.toY - 0.2), MathUtil.floor(r.toZ));
            AABB feet = AABB.player(r.toX, r.toY, r.toZ);
            AABB under = new AABB(feet.minX, feet.minY - 0.08, feet.minZ, feet.maxX, feet.minY + 0.01, feet.maxZ);
            if (BlockShapes.isLiquid(below) && !d.collision.hasCollisions(under) && !r.nearEntity) {
                if (s.walk.add(1, 10) > optInt("walk-buffer", 2)) {
                    flag(d, 'A', "standing on liquid id=" + below + " y=" + Text.fmt3(r.toY));
                    setback(d);
                }
                return;
            }
        }
        if (!r.isPredictable()) return;
        double threshold = opt("threshold", 0.03) + r.tolerance;
        double excess = r.offset - threshold;
        if (excess > 0) {
            if (s.offset.add(1, 10) > optInt("buffer", 3)) {
                flag(d, 'B', Math.min(4, 1 + excess * 8), "liquid offset=" + Text.fmt3(r.offset) + " water=" + r.inWater
                        + " lava=" + r.inLava + " dy=" + Text.fmt3(r.dy) + " pred=" + Text.fmt3(r.predDy));
                setback(d);
            }
        } else {
            s.offset.decay(opt("buffer-decay", 0.05));
        }
    }
}
