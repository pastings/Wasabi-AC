package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.util.Text;

import java.util.List;

/**
 * Entity interactions that cannot come from the crosshair: interacting with oneself, from too far away
 * (lag compensated), or with an INTERACT_AT hit vector outside the entity's hitbox.
 */
public final class ImpossibleEntityInteractionsCheck extends Check implements PacketCheck {

    public ImpossibleEntityInteractionsCheck() {
        super("ImpossibleEntityInteractions", CheckCategory.INVENTORY, "Interacting with entities impossibly", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.USE_ENTITY || p.isAttack()) return; // attacks: combat checks
        String reason = null;
        if (p.entityId == d.getEntityId()) {
            reason = "interacted with self";
        } else {
            EntityTracker.Tracked t = plugin.getEntityTracker().get(p.entityId);
            if (t != null && d.worldName != null && d.worldName.equals(t.world) && d.positionInitialized && d.ticksSinceTeleport > 3) {
                List<double[]> positions = t.between(p.time - d.ping() - 250, p.time + 50);
                double min = Double.MAX_VALUE;
                for (double[] pos : positions) {
                    min = Math.min(min, t.box(pos).expand(0.1, 0.1, 0.1).distance(d.x, d.y + d.eyeHeight(), d.z));
                }
                double max = (d.gameMode == 1 ? 6.0 : 3.0) + opt("tolerance", 1.0);
                if (!positions.isEmpty() && min > max) reason = "interaction distance " + Text.fmt3(min);
                if (reason == null && p.hasHitVec) {
                    double hw = t.width / 2.0 + 0.1 + 0.01;
                    if (Math.abs(p.hitX) > hw || Math.abs(p.hitZ) > hw || p.hitY < -0.11 || p.hitY > t.height + 0.11) {
                        reason = "hit vector outside hitbox (" + Text.fmt3(p.hitX) + "," + Text.fmt3(p.hitY) + "," + Text.fmt3(p.hitZ) + ")";
                    }
                }
            }
        }
        if (reason != null) {
            flag(d, reason);
            if (mitigates()) p.cancelled = true;
        }
    }
}
