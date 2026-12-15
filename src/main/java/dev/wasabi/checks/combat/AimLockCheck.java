package dev.wasabi.checks.combat;

import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Aim lock: attacks that land almost exactly on the centre of the target's hitbox, again and again, while the
 * attacker is turning quickly (so the target is moving across their screen). Human aim scatters several degrees
 * around the body even when tracking well; aimbots and "lock" KillAuras snap the crosshair to the same point every
 * time. Judged on the mean and the spread of the angle error over a window of hits.
 * <p>
 * Limitations: aimbots that add random offsets, or aim at the head, are not caught by this check (Rotation and
 * AimAssist look at the rotations themselves). Alerts only by default.
 */
public final class AimLockCheck extends Check implements AttackCheck, MoveCheck {

    private static final class State {
        double yawSpeed;
        final double[] errors = new double[64];
        int count;
    }

    public AimLockCheck() {
        super("AimLock", CheckCategory.COMBAT, "Hits locked onto the exact hitbox centre while turning", true);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasLook) return;
        State s = state(d);
        s.yawSpeed = s.yawSpeed * 0.7 + Math.min(60, Math.abs(r.deltaYaw)) * 0.3;
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        if (a.target == null || a.creative || a.reach < 1.0 || a.reach > 3.2) return;
        State s = state(d);
        if (s.yawSpeed < opt("min-yaw-speed", 4.0)) return;
        int window = Math.max(8, Math.min(64, optInt("samples", 20)));
        s.errors[s.count++] = a.minAngle;
        if (s.count < window) return;
        double mean = 0;
        for (int i = 0; i < window; i++) mean += s.errors[i];
        mean /= window;
        double var = 0;
        for (int i = 0; i < window; i++) var += (s.errors[i] - mean) * (s.errors[i] - mean);
        double dev = Math.sqrt(var / window);
        if (mean < opt("max-mean-angle", 1.2) && dev < opt("max-deviation", 0.8)) {
            flag(d, "mean error " + Text.fmt3(mean) + "° dev " + Text.fmt3(dev) + "° over " + window
                    + " hits (turning " + Text.fmt(s.yawSpeed) + "°/tick)");
        } else {
            debug(d, "aim error mean " + Text.fmt3(mean) + " dev " + Text.fmt3(dev));
        }
        // keep the newer half so consecutive windows overlap
        int keep = window / 2;
        System.arraycopy(s.errors, window - keep, s.errors, 0, keep);
        s.count = keep;
    }
}
