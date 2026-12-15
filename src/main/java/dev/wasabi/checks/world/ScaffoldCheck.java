package dev.wasabi.checks.world;

import dev.wasabi.util.Text;

import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.BlockShapes;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.prediction.WorldTracker;

import java.util.ArrayList;
import java.util.List;

/**
 * Block placement without looking at the clicked face. The 1.8 client resolves the crosshair at the start of the
 * tick with the position of the previous movement packet and the rotation that is sent with this tick's movement
 * packet, so the ray can be reconstructed exactly once that packet arrives. Placements whose ray does not hit the
 * clicked face are scaffold / tower modules (with or without silent rotations that are not sent).
 */
public final class ScaffoldCheck extends Check implements PacketCheck, MoveCheck {

    private static final class Pending {
        final int x, y, z, face;
        final double ex, ez, eyLow, eyHigh;
        final float yawBefore, pitchBefore;
        final boolean unknownPos;
        float cx, cy, cz;

        Pending(int x, int y, int z, int face, double ex, double eyLow, double eyHigh, double ez, float yaw, float pitch, boolean unknownPos) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.face = face;
            this.ex = ex;
            this.eyLow = eyLow;
            this.eyHigh = eyHigh;
            this.ez = ez;
            this.yawBefore = yaw;
            this.pitchBefore = pitch;
            this.unknownPos = unknownPos;
        }
    }

    private static final class State {
        final List<Pending> pending = new ArrayList<Pending>(4);
        final Buffer buffer = new Buffer();
        final Buffer cursor = new Buffer();
        final Buffer hitPoint = new Buffer();
    }

    public ScaffoldCheck() {
        super("Scaffold", CheckCategory.WORLD, "Placing blocks without looking at them", false);
        type('A', "Ray", "Placing against a face the player is not looking at (silent rotations, no rotations)");
        type('B', "Cursor", "Click position that is not on the clicked face (made-up hit vectors)");
        type('C', "HitPoint", "Click position on the face, but not where the player's look ray hits it");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.BLOCK_PLACE || p.face < 0 || p.face > 5 || d.gameMode == 3 || !d.positionInitialized) return;
        WorldTracker.WorldView view = plugin.getWorldTracker().view(d.worldName);
        if (!view.isValid() || !view.isLoaded(p.blockX, p.blockZ)) return;
        if (view.changedWithin(p.blockX, p.blockY, p.blockZ, d.ping() + 500L)) return;
        if (!BlockShapes.isOpaqueCube(view.getId(p.blockX, p.blockY, p.blockZ))) return;
        State s = state(d);
        cursor(d, p, s);
        if (s.pending.size() >= 4) return;
        Pending pd = new Pending(p.blockX, p.blockY, p.blockZ, p.face, d.x, d.y + 1.54, d.y + 1.62, d.z, d.yaw, d.pitch,
                d.unknownTicks > 0);
        pd.cx = p.cursorX;
        pd.cy = p.cursorY;
        pd.cz = p.cursorZ;
        s.pending.add(pd);
    }

    /**
     * Cursor (B): the 1.8.9 client sends where its look ray hit the block, relative to the block and rounded down to
     * 1/16. On a full cube that point lies on the clicked face, so the coordinate across the face is exactly 0 or 1
     * (the ray's error is far below float precision) and the other two lie in [0, 1]. Scaffolds that send a fixed
     * or random hit vector break this.
     */
    /** True if a click position (as the server reads it) can lie on face {@code face} of a full cube. */
    public static boolean cursorOnFace(int face, float cx, float cy, float cz) {
        float across;
        float expect;
        switch (face) {
            case 0: across = cy; expect = 0; break;
            case 1: across = cy; expect = 1; break;
            case 2: across = cz; expect = 0; break;
            case 3: across = cz; expect = 1; break;
            case 4: across = cx; expect = 0; break;
            default: across = cx; expect = 1; break;
        }
        return across == expect && cx >= 0 && cx <= 1 && cy >= 0 && cy <= 1 && cz >= 0 && cz <= 1;
    }

    private void cursor(PlayerData d, WrappedPacket p, State s) {
        if (!cursorOnFace(p.face, p.cursorX, p.cursorY, p.cursorZ)) {
            if (s.cursor.add(1, 10) > optInt("cursor-buffer", 1)) {
                flag(d, 'B', "click at " + Text.fmt3(p.cursorX) + "/" + Text.fmt3(p.cursorY) + "/" + Text.fmt3(p.cursorZ)
                        + " is not on face " + p.face);
            }
        } else {
            s.cursor.decay(0.1);
        }
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (s.pending.isEmpty()) return;
        for (Pending pd : s.pending) evaluate(d, s, pd, r);
        s.pending.clear();
    }

    private void evaluate(PlayerData d, State s, Pending pd, MoveResult r) {
        if (r.ticksSinceTeleport < 2) return;
        double grow = 0.002 + (pd.unknownPos ? 0.03 : 0);
        AABB box = new AABB(pd.x, pd.y, pd.z, pd.x + 1, pd.y + 1, pd.z + 1).expand(grow, grow, grow);
        float[][] rotations = {{r.yaw, r.pitch}, {pd.yawBefore, pd.pitchBefore}};
        double[] eyes = {pd.eyLow, pd.eyHigh};
        boolean hitAny = false;
        for (float[] rot : rotations) {
            double[] look = AttackContext.look(rot[0], rot[1]);
            for (double ey : eyes) {
                double t = box.rayTrace(pd.ex, ey, pd.ez, look[0], look[1], look[2], 6.5);
                if (t < 0) continue;
                hitAny = true;
                double hx = pd.ex + look[0] * t, hy = ey + look[1] * t, hz = pd.ez + look[2] * t;
                if (faceOf(box, hx, hy, hz) == pd.face) {
                    s.buffer.decay(opt("buffer-decay", 0.5));
                    hitPoint(d, s, pd, r);
                    return;
                }
            }
        }
        if (s.buffer.add(1, 10) > optInt("buffer", 2)) {
            flag(d, 'A', (hitAny ? "wrong face looked at" : "not looking at the block") + " face=" + pd.face
                    + " pitch=" + Math.round(r.pitch) + " sprint=" + d.sprinting);
        }
    }

    /**
     * HitPoint (C): the face is right, but the sent click point (rounded down to 1/16) must also be where one of the
     * possible look rays enters the face. Scaffolds that aim at the face with a fake hit vector (block centre, face
     * centre) while the real crosshair is elsewhere on it fail this.
     */
    private void hitPoint(PlayerData d, State s, Pending pd, MoveResult r) {
        if (pd.cx < 0 || pd.cx > 1 || pd.cy < 0 || pd.cy > 1 || pd.cz < 0 || pd.cz > 1) return; // Cursor (B)
        double tol = opt("hit-point-tolerance", 0.04) + (pd.unknownPos ? 0.03 : 0);
        AABB box = new AABB(pd.x, pd.y, pd.z, pd.x + 1, pd.y + 1, pd.z + 1);
        float[][] rotations = {{r.yaw, r.pitch}, {pd.yawBefore, pd.pitchBefore}};
        double[] eyes = {pd.eyLow, pd.eyHigh};
        double closest = Double.MAX_VALUE;
        for (float[] rot : rotations) {
            double[] look = AttackContext.look(rot[0], rot[1]);
            for (double ey : eyes) {
                double t = box.expand(0.002, 0.002, 0.002).rayTrace(pd.ex, ey, pd.ez, look[0], look[1], look[2], 6.5);
                if (t < 0) continue;
                double hx = pd.ex + look[0] * t - pd.x, hy = ey + look[1] * t - pd.y, hz = pd.ez + look[2] * t - pd.z;
                double off = Math.max(Math.max(gap(hx, pd.cx), gap(hy, pd.cy)), gap(hz, pd.cz));
                closest = Math.min(closest, off);
            }
        }
        if (closest == Double.MAX_VALUE) return;
        if (closest > tol) {
            if (s.hitPoint.add(1, 10) > optInt("hit-point-buffer", 3)) {
                flag(d, 'C', "click point " + Text.fmt3(pd.cx) + "/" + Text.fmt3(pd.cy) + "/" + Text.fmt3(pd.cz)
                        + " is " + Text.fmt3(closest) + " from where the look ray hits");
            }
        } else {
            s.hitPoint.decay(0.25);
        }
    }

    /** Distance of a true coordinate from the 1/16 bucket [sent, sent + 1/16) it was rounded into. */
    private static double gap(double actual, float sent) {
        double v = Math.max(0, Math.min(1, actual));
        if (v < sent) return sent - v;
        double top = sent + 0.0625;
        return v > top ? v - top : 0;
    }

    private static int faceOf(AABB b, double x, double y, double z) {
        double e = 1.0E-3;
        double best = Double.MAX_VALUE;
        int face = -1;
        double[] dist = {Math.abs(y - b.minY), Math.abs(y - b.maxY), Math.abs(z - b.minZ), Math.abs(z - b.maxZ),
                Math.abs(x - b.minX), Math.abs(x - b.maxX)};
        for (int i = 0; i < 6; i++) {
            if (dist[i] < best) {
                best = dist[i];
                face = i;
            }
        }
        return best < e + 0.05 ? face : -1;
    }
}
