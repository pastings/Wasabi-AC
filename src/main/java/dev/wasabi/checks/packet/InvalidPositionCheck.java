package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketProcessor;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Non-finite or out-of-world coordinates. Such packets are always dropped by the packet processor (crash
 * protection); this check records the attempt.
 */
public final class InvalidPositionCheck extends Check implements PacketCheck {

    public InvalidPositionCheck() {
        super("InvalidPosition", CheckCategory.PACKET, "Impossible coordinates", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.FLYING || PacketProcessor.validFlying(p)) return;
        flag(d, "x=" + p.x + " y=" + p.y + " z=" + p.z + " yaw=" + p.yaw + " pitch=" + p.pitch);
        p.cancelled = true;
    }
}
