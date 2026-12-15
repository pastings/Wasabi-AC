package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/** Pitch outside [-90, 90] (the client clamps it) or non-finite rotations. */
public final class InvalidRotationCheck extends Check implements PacketCheck {

    public InvalidRotationCheck() {
        super("InvalidRotation", CheckCategory.PACKET, "Impossible head rotations", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.FLYING || !p.hasLook) return;
        if (Float.isNaN(p.yaw) || Float.isInfinite(p.yaw) || Float.isNaN(p.pitch) || Float.isInfinite(p.pitch)) {
            flag(d, "non-finite rotation");
            return;
        }
        if (Math.abs(p.pitch) > 90.0F + opt("tolerance", 0.0)) {
            flag(d, "pitch=" + Text.fmt3(p.pitch));
        }
    }
}
