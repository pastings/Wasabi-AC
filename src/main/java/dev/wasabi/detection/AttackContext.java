package dev.wasabi.detection;

import dev.wasabi.player.PlayerData.PendingAttack;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.EntityTracker;

import java.util.List;

/**
 * Lag-compensated view of one attack, prepared once by the {@link DetectionManager} and shared by all combat checks.
 */
public final class AttackContext {

    public final PendingAttack attack;
    /** Null when the target is not a tracked entity (unknown / out of range / not living). */
    public final EntityTracker.Tracked target;
    /** Target positions the client could plausibly have been seeing (server history within the latency window). */
    public final List<double[]> targetPositions;
    public final double eyeX, eyeY, eyeZ;
    /** Rotation sent before the attack and with the following movement packet. */
    public final float yawBefore, pitchBefore, yawAfter, pitchAfter;
    /** Smallest distance from the eye to any compensated target box expanded by the 0.1 collision border. */
    public final double reach;
    /** Whether a look ray (before / after / interpolated rotation) intersects any compensated target box. */
    public final boolean rayHit;
    /** Smallest angle in degrees between the look direction and the direction to the closest target box centre. */
    public final double minAngle;
    public final int attacksInTick;
    public final int distinctTargetsInTick;
    public final boolean creative;

    public AttackContext(PendingAttack attack, EntityTracker.Tracked target, List<double[]> targetPositions,
                         double eyeX, double eyeY, double eyeZ, float yawBefore, float pitchBefore, float yawAfter,
                         float pitchAfter, double reach, boolean rayHit, double minAngle, int attacksInTick,
                         int distinctTargetsInTick, boolean creative) {
        this.attack = attack;
        this.target = target;
        this.targetPositions = targetPositions;
        this.eyeX = eyeX;
        this.eyeY = eyeY;
        this.eyeZ = eyeZ;
        this.yawBefore = yawBefore;
        this.pitchBefore = pitchBefore;
        this.yawAfter = yawAfter;
        this.pitchAfter = pitchAfter;
        this.reach = reach;
        this.rayHit = rayHit;
        this.minAngle = minAngle;
        this.attacksInTick = attacksInTick;
        this.distinctTargetsInTick = distinctTargetsInTick;
        this.creative = creative;
    }

    /** Target hitboxes (expanded by the vanilla 0.1 collision border) for all compensated positions. */
    public AABB[] boxes() {
        if (target == null) return new AABB[0];
        AABB[] out = new AABB[targetPositions.size()];
        for (int i = 0; i < out.length; i++) out[i] = target.box(targetPositions.get(i)).expand(0.1, 0.1, 0.1);
        return out;
    }

    /** Unit look vector for a yaw/pitch, as computed by the 1.8 client (Entity#getVectorForRotation). */
    public static double[] look(float yaw, float pitch) {
        float f = dev.wasabi.util.MathUtil.cos(-yaw * 0.017453292F - (float) Math.PI);
        float f1 = dev.wasabi.util.MathUtil.sin(-yaw * 0.017453292F - (float) Math.PI);
        float f2 = -dev.wasabi.util.MathUtil.cos(-pitch * 0.017453292F);
        float f3 = dev.wasabi.util.MathUtil.sin(-pitch * 0.017453292F);
        return new double[]{f1 * f2, f3, f * f2};
    }
}
