package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Attacks the 1.8 client cannot send: attacking itself, while a container is open, or while dead / asleep.
 * (Attacking while blocking or drawing a bow is KillAura (F).)
 */
public final class InvalidAttackCheck extends Check implements PacketCheck {

    public InvalidAttackCheck() {
        super("InvalidAttack", CheckCategory.COMBAT, "Attacking in impossible states", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (!p.isAttack()) return;
        long now = p.time;
        String reason = null;
        if (p.entityId == d.getEntityId()) reason = "attacked self";
        else if (d.openWindowId > 0 && now - d.windowChangeTime > d.ping() + 250) reason = "attack with container open";
        else if (d.dead) reason = "attack while dead";
        else if (d.sleeping) reason = "attack while sleeping";
        if (reason != null) {
            flag(d, reason);
            if (mitigates()) p.cancelled = true;
        }
    }
}
