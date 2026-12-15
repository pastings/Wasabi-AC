package dev.wasabi.checks.combat;

import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/**
 * Attack distance measured from the eye to the closest lag-compensated hitbox (all target positions the client
 * could have been seeing during the player's latency window, boxes expanded by the vanilla 0.1 border).
 */
public final class ReachCheck extends Check implements AttackCheck {

    public ReachCheck() {
        super("Reach", CheckCategory.COMBAT, "Attacking from further than 3 blocks", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        if (a.creative || a.reach < 0 || a.target == null) return;
        Buffer b = state(d);
        double max = opt("max-reach", 3.0) + opt("tolerance", 0.03);
        // movement since the attack position is unknown by up to one tick of the attacker's own motion
        if (d.velocity.ticksSinceVelocity() < 2) max += 0.1;
        if (a.reach > max) {
            double excess = a.reach - max;
            if (b.add(1, 10) > optInt("buffer", 1)) {
                flag(d, Math.min(5, 1 + excess * 5), "reach=" + Text.fmt3(a.reach) + " positions=" + a.targetPositions.size()
                        + " player=" + a.target.player + (plugin == null ? "" : plugin.getCalibration().describe("reach", a.reach)));
            }
        } else {
            b.decay(opt("buffer-decay", 0.25));
        }
    }
}
