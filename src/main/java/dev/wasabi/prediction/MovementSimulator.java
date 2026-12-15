package dev.wasabi.prediction;

import dev.wasabi.util.MathUtil;

import java.util.List;

/**
 * A re-implementation of Minecraft 1.8.9 player movement ({@code EntityLivingBase#onLivingUpdate},
 * {@code moveEntityWithHeading}, {@code moveFlying} and {@code Entity#moveEntity}) for one client tick.
 * <p>
 * Float/double arithmetic deliberately mirrors the client source so that legitimate movement is reproduced
 * to within floating point noise.
 */
public final class MovementSimulator {

    /** Per-tick environment shared by all candidates. */
    public static final class Context {
        public float yaw;
        /** Movement speed attribute without sprint, and with sprint (already cast to float). */
        public float moveSpeed, moveSpeedSprint;
        public int jumpBoost;      // amplifier + 1, 0 if none
        public int depthStrider;
        public boolean sneaking;
        public boolean inWater, inLava, onLadder, inWeb;
        public boolean onGround;   // ground state at the start of the tick
        public double x, y, z;     // position at the start of the tick
    }

    /** One hypothesis of the player's inputs. */
    public static final class Input {
        public float forward, strafe; // -1, 0, 1 (before sneak / item modifiers)
        public boolean jump, sprint, usingItem;
    }

    /** Result of one simulated tick. */
    public static final class Result {
        public double x, y, z;            // predicted end position
        public double mx, my, mz;         // motion carried to the next tick
        public boolean onGround, collidedH, collidedV, collidedX, collidedZ;
        public boolean inWebAfter;
        /** Factors to rebuild end-of-tick motion from an observed movement: m = (d (+-) gravity) * factor. */
        public double horizontalFactor, verticalFactor, gravity;
        public boolean liquidOrder;        // true: my*=vf; my-=g   false: my-=g; my*=vf
        public boolean ladderClamp;
        public boolean uncertain;
        public String uncertainReason;
    }

    private static final float JUMP_MOTION = 0.42F;
    private static final float STEP_HEIGHT = 0.6F;

    private MovementSimulator() {
    }

    public static void simulate(Context c, Input in, double startMx, double startMy, double startMz,
                                CollisionWorld w, Result r) {
        double mx = startMx, my = startMy, mz = startMz;
        // EntityLivingBase#onLivingUpdate: tiny motion is zeroed before movement
        if (Math.abs(mx) < 0.005D) mx = 0.0D;
        if (Math.abs(my) < 0.005D) my = 0.0D;
        if (Math.abs(mz) < 0.005D) mz = 0.0D;

        if (in.jump) {
            if (c.inWater || c.inLava) {
                my += 0.03999999910593033D;
            } else if (c.onGround) {
                my = JUMP_MOTION;
                if (c.jumpBoost > 0) my += (double) ((float) c.jumpBoost * 0.1F);
                if (in.sprint) {
                    float f = c.yaw * 0.017453292F;
                    mx -= (double) (MathUtil.sin(f) * 0.2F);
                    mz += (double) (MathUtil.cos(f) * 0.2F);
                }
            }
        }

        float strafe = in.strafe, forward = in.forward;
        if (c.sneaking) {
            strafe *= 0.3F;
            forward *= 0.3F;
        }
        if (in.usingItem) {
            strafe *= 0.2F;
            forward *= 0.2F;
        }
        strafe *= 0.98F;
        forward *= 0.98F;

        float aiSpeed = in.sprint ? c.moveSpeedSprint : c.moveSpeed;
        r.ladderClamp = false;
        r.uncertain = false;
        r.uncertainReason = null;
        double[] m = {mx, my, mz};

        if (c.inWater) {
            float f1 = 0.8F, f2 = 0.02F;
            float f3 = (float) Math.min(3, c.depthStrider);
            if (!c.onGround) f3 *= 0.5F;
            if (f3 > 0.0F) {
                f1 += (0.54600006F - f1) * f3 / 3.0F;
                f2 += (aiSpeed * 1.0F - f2) * f3 / 3.0F;
            }
            moveFlying(m, strafe, forward, f2, c.yaw);
            move(c, in, m, w, r);
            m[0] *= f1;
            m[1] *= 0.800000011920929D;
            m[2] *= f1;
            m[1] -= 0.02D;
            if (r.collidedH && isOffsetPositionInLiquid(w, r, m[0], m[1] + 0.6000000238418579D - r.y + c.y, m[2])) {
                m[1] = 0.30000001192092896D;
            }
            r.horizontalFactor = f1;
            r.verticalFactor = 0.800000011920929D;
            r.gravity = 0.02D;
            r.liquidOrder = true;
        } else if (c.inLava) {
            moveFlying(m, strafe, forward, 0.02F, c.yaw);
            move(c, in, m, w, r);
            m[0] *= 0.5D;
            m[1] *= 0.5D;
            m[2] *= 0.5D;
            m[1] -= 0.02D;
            if (r.collidedH && isOffsetPositionInLiquid(w, r, m[0], m[1] + 0.6000000238418579D - r.y + c.y, m[2])) {
                m[1] = 0.30000001192092896D;
            }
            r.horizontalFactor = 0.5D;
            r.verticalFactor = 0.5D;
            r.gravity = 0.02D;
            r.liquidOrder = true;
        } else {
            float slip = 0.91F;
            if (c.onGround) slip = slipperinessBelow(w, c.x, c.y, c.z) * 0.91F;
            float f = 0.16277136F / (slip * slip * slip);
            float speed;
            if (c.onGround) {
                speed = aiSpeed * f;
            } else {
                speed = in.sprint ? (float) ((double) 0.02F + (double) 0.02F * 0.3D) : 0.02F;
            }
            moveFlying(m, strafe, forward, speed, c.yaw);
            if (c.onLadder) {
                float clamp = 0.15F;
                m[0] = MathUtil.clamp(m[0], -clamp, clamp);
                m[2] = MathUtil.clamp(m[2], -clamp, clamp);
                if (m[1] < -0.15D) m[1] = -0.15D;
                if (c.sneaking && m[1] < 0.0D) m[1] = 0.0D;
                r.ladderClamp = true;
            }
            move(c, in, m, w, r);
            if (r.collidedH && isOnLadder(w, r.x, r.y, r.z)) m[1] = 0.2D;
            m[1] -= 0.08D;
            m[1] *= 0.9800000190734863D;
            m[0] *= (double) slip;
            m[2] *= (double) slip;
            r.horizontalFactor = slip;
            r.verticalFactor = 0.9800000190734863D;
            r.gravity = 0.08D;
            r.liquidOrder = false;
        }
        r.mx = m[0];
        r.my = m[1];
        r.mz = m[2];
        if (w.isUncertain()) {
            r.uncertain = true;
            r.uncertainReason = w.getUncertainReason();
        }
    }

    /** Vanilla moveFlying. */
    static void moveFlying(double[] m, float strafe, float forward, float friction, float yaw) {
        float f = strafe * strafe + forward * forward;
        if (f >= 1.0E-4F) {
            f = (float) Math.sqrt(f);
            if (f < 1.0F) f = 1.0F;
            f = friction / f;
            strafe *= f;
            forward *= f;
            float f1 = MathUtil.sin(yaw * (float) Math.PI / 180.0F);
            float f2 = MathUtil.cos(yaw * (float) Math.PI / 180.0F);
            m[0] += (double) (strafe * f2 - forward * f1);
            m[2] += (double) (forward * f2 + strafe * f1);
        }
    }

    public static float slipperinessBelow(CollisionWorld w, double x, double y, double z) {
        int id = w.getId(MathUtil.floor(x), MathUtil.floor(y) - 1, MathUtil.floor(z));
        return BlockShapes.slipperiness(id);
    }

    public static boolean isOnLadder(CollisionWorld w, double x, double y, double z) {
        return BlockShapes.isClimbable(w.getId(MathUtil.floor(x), MathUtil.floor(y), MathUtil.floor(z)));
    }

    private static boolean isOffsetPositionInLiquid(CollisionWorld w, Result r, double x, double y, double z) {
        AABB bb = AABB.player(r.x, r.y, r.z).offset(x, y, z);
        return !w.hasCollisions(bb) && !w.isAnyLiquid(bb);
    }

    /** Vanilla Entity#moveEntity for a player (block collisions, step-up, sneak edge protection, block effects). */
    static void move(Context c, Input in, double[] m, CollisionWorld w, Result r) {
        double x = m[0], y = m[1], z = m[2];
        if (c.inWeb) {
            x *= 0.25D;
            y *= 0.05000000074505806D;
            z *= 0.25D;
            m[0] = 0.0D;
            m[1] = 0.0D;
            m[2] = 0.0D;
        }
        double d3 = x, d4 = y, d5 = z;
        AABB bb = AABB.player(c.x, c.y, c.z);

        if (c.onGround && c.sneaking) {
            double d6 = 0.05D;
            for (; x != 0.0D && !w.hasCollisions(bb.offset(x, -1.0D, 0.0D)); d3 = x) {
                if (x < d6 && x >= -d6) x = 0.0D;
                else if (x > 0.0D) x -= d6;
                else x += d6;
            }
            for (; z != 0.0D && !w.hasCollisions(bb.offset(0.0D, -1.0D, z)); d5 = z) {
                if (z < d6 && z >= -d6) z = 0.0D;
                else if (z > 0.0D) z -= d6;
                else z += d6;
            }
            for (; x != 0.0D && z != 0.0D && !w.hasCollisions(bb.offset(x, -1.0D, z)); d5 = z) {
                if (x < d6 && x >= -d6) x = 0.0D;
                else if (x > 0.0D) x -= d6;
                else x += d6;
                d3 = x;
                if (z < d6 && z >= -d6) z = 0.0D;
                else if (z > 0.0D) z -= d6;
                else z += d6;
            }
        }

        List<AABB> list = w.getCollisions(bb.addCoord(x, y, z));
        AABB start = bb;
        for (AABB box : list) y = box.calculateYOffset(bb, y);
        bb = bb.offset(0.0D, y, 0.0D);
        boolean flag1 = c.onGround || d4 != y && d4 < 0.0D;
        for (AABB box : list) x = box.calculateXOffset(bb, x);
        bb = bb.offset(x, 0.0D, 0.0D);
        for (AABB box : list) z = box.calculateZOffset(bb, z);
        bb = bb.offset(0.0D, 0.0D, z);

        if (flag1 && (d3 != x || d5 != z)) {
            double d11 = x, d7 = y, d8 = z;
            AABB beforeStep = bb;
            bb = start;
            y = STEP_HEIGHT;
            List<AABB> list1 = w.getCollisions(bb.addCoord(d3, y, d5));
            AABB bb4 = bb;
            AABB bb5 = bb4.addCoord(d3, 0.0D, d5);
            double d9 = y;
            for (AABB box : list1) d9 = box.calculateYOffset(bb5, d9);
            bb4 = bb4.offset(0.0D, d9, 0.0D);
            double d15 = d3;
            for (AABB box : list1) d15 = box.calculateXOffset(bb4, d15);
            bb4 = bb4.offset(d15, 0.0D, 0.0D);
            double d16 = d5;
            for (AABB box : list1) d16 = box.calculateZOffset(bb4, d16);
            bb4 = bb4.offset(0.0D, 0.0D, d16);
            AABB bb14 = bb;
            double d17 = y;
            for (AABB box : list1) d17 = box.calculateYOffset(bb14, d17);
            bb14 = bb14.offset(0.0D, d17, 0.0D);
            double d18 = d3;
            for (AABB box : list1) d18 = box.calculateXOffset(bb14, d18);
            bb14 = bb14.offset(d18, 0.0D, 0.0D);
            double d19 = d5;
            for (AABB box : list1) d19 = box.calculateZOffset(bb14, d19);
            bb14 = bb14.offset(0.0D, 0.0D, d19);
            double d20 = d15 * d15 + d16 * d16;
            double d10 = d18 * d18 + d19 * d19;
            if (d20 > d10) {
                x = d15;
                z = d16;
                y = -d9;
                bb = bb4;
            } else {
                x = d18;
                z = d19;
                y = -d17;
                bb = bb14;
            }
            for (AABB box : list1) y = box.calculateYOffset(bb, y);
            bb = bb.offset(0.0D, y, 0.0D);
            if (d11 * d11 + d8 * d8 >= x * x + z * z) {
                x = d11;
                y = d7;
                z = d8;
                bb = beforeStep;
            }
        }

        r.x = (bb.minX + bb.maxX) / 2.0D;
        r.y = bb.minY;
        r.z = (bb.minZ + bb.maxZ) / 2.0D;
        r.collidedX = d3 != x;
        r.collidedZ = d5 != z;
        r.collidedH = r.collidedX || r.collidedZ;
        r.collidedV = d4 != y;
        r.onGround = r.collidedV && d4 < 0.0D;

        // Block the player is standing on (fences/walls/gates one block lower count as well)
        int bx = MathUtil.floor(r.x), by = MathUtil.floor(r.y - 0.20000000298023224D), bz = MathUtil.floor(r.z);
        int below = w.getId(bx, by, bz);
        if (below == 0) {
            int lower = w.getId(bx, by - 1, bz);
            if (BlockShapes.isFence(lower) || lower == 139 || BlockShapes.isFenceGate(lower)) below = lower;
        }
        if (d3 != x) m[0] = 0.0D;
        if (d5 != z) m[2] = 0.0D;
        if (d4 != y) {
            // Block#onLanded: slime bounces unless sneaking, everything else stops vertical motion
            if (below == 165 && !c.sneaking) {
                if (m[1] < 0.0D) m[1] = -m[1];
            } else {
                m[1] = 0.0D;
            }
        }
        boolean sneakGround = c.onGround && c.sneaking;
        if (!sneakGround && r.onGround && below == 165) {
            // BlockSlime#onEntityCollidedWithBlock (walking on slime)
            if (Math.abs(m[1]) < 0.1D && !c.sneaking) {
                double d = 0.4D + Math.abs(m[1]) * 0.2D;
                m[0] *= d;
                m[2] *= d;
            }
        }
        AABB end = AABB.player(r.x, r.y, r.z);
        if (w.touches(end, 88)) { // soul sand
            m[0] *= 0.4D;
            m[2] *= 0.4D;
        }
        r.inWebAfter = w.touches(end, 30);
    }
}
