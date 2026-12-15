package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Pitch changes during combat that are not multiples of the mouse step of the player's resolved sensitivity.
 * Mouse input always moves the pitch by whole steps; aimbots and rotation-smoothing auras do not.
 */
public final class RotationCheck extends Check implements MoveCheck {

    private static final class State {
        int samples, misaligned;
        int snaps;
    }

    public RotationCheck() {
        super("Rotation", CheckCategory.COMBAT, "Non-mouse rotations while fighting", false);
        type('A', "Snap", "Yaw snaps without any pitch change");
        type('B', "GCD", "Pitch changes that do not fit any mouse sensitivity");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasLook || r.ticksSinceTeleport < 3) return;
        boolean combat = System.currentTimeMillis() - d.lastAttackTime < 1500;
        if (!combat) return;
        State s = state(d);
        // Large yaw snap with a pitch change that is exactly zero, repeatedly: typical of auras that only set yaw.
        if (Math.abs(r.deltaYaw) > opt("snap-yaw", 30) && r.deltaPitch == 0 && Math.abs(r.pitch) < 89) {
            if (++s.snaps > optInt("snap-buffer", 6)) {
                flag(d, 'A', 0.5, "yaw snaps without pitch change x" + s.snaps);
                s.snaps = 0;
            }
        }
        if (d.sensitivity.isCinematic() || !d.sensitivity.isResolved()) return;
        double mis = d.sensitivity.misalignment(r.deltaPitch);
        if (mis < 0) return;
        s.samples++;
        if (mis > opt("misalignment", 0.08)) s.misaligned++;
        int window = optInt("samples", 40);
        if (s.samples >= window) {
            double fraction = s.misaligned / (double) s.samples;
            if (fraction > opt("max-fraction", 0.7)) {
                flag(d, 'B', Math.min(3, fraction * 3), "pitch off-grid " + Text.fmt(fraction * 100) + "% (sens "
                        + Math.round(d.sensitivity.getSensitivity() * 100) + "%)");
            }
            s.samples = 0;
            s.misaligned = 0;
            s.snaps = Math.max(0, s.snaps - 2);
        }
    }
}
