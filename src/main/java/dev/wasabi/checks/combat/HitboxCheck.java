package dev.wasabi.checks.combat;

import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/**
 * Attacking an entity the crosshair cannot be on: no look ray (rotation before, after or between the click)
 * intersects any lag-compensated hitbox. Catches expanded hitboxes and silent-rotation auras.
 */
public final class HitboxCheck extends Check implements AttackCheck {

    public HitboxCheck() {
        super("Hitbox", CheckCategory.COMBAT, "Attacking outside of the target's hitbox", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        if (a.target == null || a.reach < 0 || a.targetPositions.isEmpty()) return;
        Buffer b = state(d);
        if (!a.rayHit && a.reach <= 3.0 + 0.3) {
            if (b.add(1, 10) > optInt("buffer", 3)) {
                flag(d, Math.min(2, 1 + a.minAngle / 60), "missed hitbox by " + Text.fmt(a.minAngle) + " deg reach="
                        + Text.fmt3(a.reach));
            }
        } else if (a.rayHit) {
            b.decay(opt("buffer-decay", 0.5));
        }
    }
}
