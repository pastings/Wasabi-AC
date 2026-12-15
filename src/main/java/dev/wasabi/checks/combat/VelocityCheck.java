package dev.wasabi.checks.combat;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Knockback that was acknowledged (transaction answered) but not applied in the next movement. Obstructed
 * velocity (ceilings, webs, liquids, ladders, nearby entities) is ignored.
 */
public final class VelocityCheck extends Check implements MoveCheck {

    public VelocityCheck() {
        super("Velocity", CheckCategory.COMBAT, "Ignoring or reducing knockback", false);
        type('A', "Horizontal", "Taking less (or no) horizontal knockback: cancel, percent, reverse and pull modes");
        type('B', "Vertical", "Taking the horizontal push but not the vertical one");
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.velocityRequired || !r.hasPos || r.exempt || r.uncertain || r.velocityObstructed || r.collidedH) return;
        double h = Math.hypot(r.velocityX, r.velocityZ);
        if (h < opt("min-horizontal", 0.1) && Math.abs(r.velocityY) < opt("min-vertical", 0.1)) return;
        Buffer b = state(d);
        double threshold = opt("threshold", 0.02) + r.tolerance;
        if (r.bestWithVelocity > threshold && r.bestWithoutVelocity < r.bestWithVelocity) {
            double taken = estimateTaken(r);
            if (b.add(1, 10) > optInt("buffer", 1)) {
                // B: the horizontal push arrived but the vertical part was cancelled (vertical / "jump" velocity modes)
                boolean vertical = h >= 0.1 && r.velocityY > 0.1 && taken > 0.85 && Math.abs(r.dy - r.velocityY) > 0.05;
                flag(d, vertical ? 'B' : 'A', Math.min(4, 1 + r.bestWithVelocity * 3), (vertical ? "vertical " : "") + "velocity " + Text.fmt3(h) + "/" + Text.fmt3(r.velocityY)
                        + " offset=" + Text.fmt3(r.bestWithVelocity) + " taken~" + Math.round(taken * 100) + "%");
            }
        } else if (r.bestWithVelocity <= threshold) {
            b.decay(opt("buffer-decay", 0.5));
        }
    }

    /** Rough share of the horizontal knockback that appears in the actual movement. */
    private static double estimateTaken(MoveResult r) {
        double vh = Math.hypot(r.velocityX, r.velocityZ);
        if (vh < 1e-6) return r.velocityY == 0 ? 1 : Math.max(0, r.dy / r.velocityY);
        double proj = (r.dx * r.velocityX + r.dz * r.velocityZ) / vh;
        return Math.max(0, Math.min(2, proj / vh));
    }
}
