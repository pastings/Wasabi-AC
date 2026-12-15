package dev.wasabi.checks.combat;

import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.EntityTracker;

/**
 * The last attacked entity as the player's 1.8 client renders it: other players are moved a third of the remaining
 * way to the newest server position every tick (posRotationIncrements = 3). Gives the bearing (yaw / pitch from the
 * eyes, aimed at the middle of the hitbox) and distance. The extra round-trip delay is left to the callers, which
 * search it. One instance per player and check, used under the player's lock.
 */
final class TargetView {

    private int entity = Integer.MIN_VALUE;
    private double vx, vy, vz;
    double yaw = Double.NaN, pitch = Double.NaN, distance = Double.NaN;

    /** Updates the view for this tick; returns false (bearing NaN) when the target is unknown or not within range. */
    boolean update(PlayerData d, EntityTracker tracker, double maxDistance) {
        yaw = pitch = distance = Double.NaN;
        EntityTracker.Tracked t = tracker.get(d.lastAttackedEntity);
        double[] p = t == null || d.worldName == null || !d.worldName.equals(t.world) ? null : t.latest();
        if (p == null) {
            entity = Integer.MIN_VALUE;
            return false;
        }
        if (entity != d.lastAttackedEntity) {
            entity = d.lastAttackedEntity;
            vx = p[0];
            vy = p[1];
            vz = p[2];
        } else {
            vx += (p[0] - vx) / 3;
            vy += (p[1] - vy) / 3;
            vz += (p[2] - vz) / 3;
        }
        double tx = vx - d.x, ty = vy + (t.height > 0 ? t.height * 0.5 : 0.9) - (d.y + d.eyeHeight()), tz = vz - d.z;
        double h = Math.sqrt(tx * tx + tz * tz);
        if (h < 0.5 || h > maxDistance) return false;
        yaw = Math.toDegrees(Math.atan2(-tx, tz));
        pitch = -Math.toDegrees(Math.atan2(ty, h));
        distance = Math.sqrt(h * h + ty * ty);
        return true;
    }

    void clear() {
        entity = Integer.MIN_VALUE;
    }
}
