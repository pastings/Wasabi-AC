package dev.wasabi.checks.combat;

import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.BlockShapes;
import dev.wasabi.prediction.WorldTracker;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Attacking through solid, opaque full blocks: every look ray that reaches a compensated hitbox passes through an
 * opaque cube first. Recently changed blocks are skipped.
 */
public final class ThroughWallCheck extends Check implements AttackCheck {

    public ThroughWallCheck() {
        super("ThroughWall", CheckCategory.COMBAT, "Attacking entities behind walls", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        if (a.target == null || !a.rayHit || a.targetPositions.isEmpty()) return;
        WorldTracker.WorldView view = plugin.getWorldTracker().view(d.worldName);
        if (!view.isValid()) return;
        long window = d.ping() + 500;
        float midYaw = a.yawBefore + MathUtil.wrapDegrees(a.yawAfter - a.yawBefore) / 2.0F;
        double[][] looks = {AttackContext.look(a.yawBefore, a.pitchBefore), AttackContext.look(a.yawAfter, a.pitchAfter),
                AttackContext.look(midYaw, (a.pitchBefore + a.pitchAfter) / 2.0F)};
        boolean clear = false;
        boolean anyHit = false;
        outer:
        for (AABB box : a.boxes()) {
            for (double[] look : looks) {
                double t = box.rayTrace(a.eyeX, a.eyeY, a.eyeZ, look[0], look[1], look[2], 7.0);
                if (t < 0) continue;
                anyHit = true;
                int blocked = blocked(view, a, look, t, window);
                if (blocked == 0) {
                    clear = true;
                    break outer;
                }
                if (blocked < 0) return; // unknown terrain: no verdict
            }
        }
        Buffer b = state(d);
        if (anyHit && !clear) {
            if (b.add(1, 10) > optInt("buffer", 2)) flag(d, "attack through opaque block, reach=" + Text.fmt3(a.reach));
        } else {
            b.decay(0.5);
        }
    }

    /** 1 if an opaque cube lies on the ray before distance t, 0 if not, -1 if unknown. */
    private static int blocked(WorldTracker.WorldView view, AttackContext a, double[] look, double t, long window) {
        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
        for (double s = 0.05; s < t - 0.05; s += 0.05) {
            int x = MathUtil.floor(a.eyeX + look[0] * s), y = MathUtil.floor(a.eyeY + look[1] * s), z = MathUtil.floor(a.eyeZ + look[2] * s);
            if (x == lastX && y == lastY && z == lastZ) continue;
            lastX = x;
            lastY = y;
            lastZ = z;
            if (!view.isLoaded(x, z)) return -1;
            int id = view.getId(x, y, z);
            if (id < 0) return -1;
            if (BlockShapes.isOpaqueCube(id) && !view.changedWithin(x, y, z, window)) return 1;
        }
        return 0;
    }
}
