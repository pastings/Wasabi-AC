package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.CollisionWorld;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Passing through solid blocks between two free positions (v-clip, h-clip, door / pane phasing).
 * <p>
 * Vanilla collision resolves a move axis by axis (and steps up first when stepping), so the path is not a straight
 * line. To stay free of false positives the move is only flagged when every plausible path between the two
 * positions (straight line, Y-X-Z, Y-Z-X, X-Z-Y, Z-X-Y and step-up paths) passes through a collision box.
 */
public final class PhaseCheck extends Check implements MoveCheck {

    public PhaseCheck() {
        super("Phase", CheckCategory.WORLD, "Moving through solid blocks", false);
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos || r.exempt || r.uncertain) return;
        double dist = Math.sqrt(r.dx * r.dx + r.dy * r.dy + r.dz * r.dz);
        if (dist < opt("min-distance", 0.9)) return;
        CollisionWorld cw = d.collision;
        double fx = r.fromX, fy = r.fromY, fz = r.fromZ, tx = r.toX, ty = r.toY, tz = r.toZ;
        if (blockedAt(cw, fx, fy, fz) || blockedAt(cw, tx, ty, tz)) return; // NoClip territory
        double top = Math.max(fy, ty);
        double[][][] paths = {
                {{fx, fy, fz}, {tx, ty, tz}},
                {{fx, fy, fz}, {fx, ty, fz}, {tx, ty, fz}, {tx, ty, tz}},
                {{fx, fy, fz}, {fx, ty, fz}, {fx, ty, tz}, {tx, ty, tz}},
                {{fx, fy, fz}, {tx, fy, fz}, {tx, fy, tz}, {tx, ty, tz}},
                {{fx, fy, fz}, {fx, fy, tz}, {tx, fy, tz}, {tx, ty, tz}},
                {{fx, fy, fz}, {fx, top, fz}, {tx, top, fz}, {tx, top, tz}, {tx, ty, tz}},
                {{fx, fy, fz}, {fx, top, fz}, {fx, top, tz}, {tx, top, tz}, {tx, ty, tz}},
        };
        for (double[][] path : paths) {
            if (!pathBlocked(cw, path)) return;
        }
        flag(d, "passed through a block, distance=" + Text.fmt3(dist) + " dy=" + Text.fmt3(r.dy));
        setback(d);
    }

    private static boolean pathBlocked(CollisionWorld cw, double[][] points) {
        for (int i = 1; i < points.length; i++) {
            double[] a = points[i - 1], b = points[i];
            double len = Math.sqrt((b[0] - a[0]) * (b[0] - a[0]) + (b[1] - a[1]) * (b[1] - a[1]) + (b[2] - a[2]) * (b[2] - a[2]));
            int steps = Math.max(1, (int) Math.ceil(len / 0.1));
            for (int s = 1; s <= steps; s++) {
                double t = s / (double) steps;
                if (blockedAt(cw, a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)) return true;
            }
        }
        return false;
    }

    private static boolean blockedAt(CollisionWorld cw, double x, double y, double z) {
        return cw.hasCollisions(AABB.player(x, y, z).contract(0.1, 0.1, 0.1));
    }
}
