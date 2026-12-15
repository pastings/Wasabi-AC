package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.util.Text;

/** Digging or placing on blocks beyond the client's block reach (4.5 survival / 5 creative), or while dead. */
public final class InvalidBlockInteractionCheck extends Check implements PacketCheck {

    public InvalidBlockInteractionCheck() {
        super("InvalidBlockInteraction", CheckCategory.WORLD, "Interacting with blocks out of reach", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        boolean dig = p.type == PacketType.BLOCK_DIG && ("START_DESTROY_BLOCK".equals(p.action) || "STOP_DESTROY_BLOCK".equals(p.action));
        boolean place = p.type == PacketType.BLOCK_PLACE && p.face != 255;
        if (!dig && !place) return;
        if (!d.positionInitialized || d.ticksSinceTeleport < 3 || d.gameMode == 3) return;
        if (d.dead) {
            flag(d, "block interaction while dead");
            if (mitigates()) p.cancelled = true;
            return;
        }
        AABB block = new AABB(p.blockX, p.blockY, p.blockZ, p.blockX + 1, p.blockY + 1, p.blockZ + 1);
        double dist = Math.min(Math.min(block.distance(d.x, d.y + 1.62, d.z), block.distance(d.x, d.y + 1.54, d.z)),
                block.distance(d.lastX, d.lastY + 1.62, d.lastZ));
        double max = (d.gameMode == 1 ? 5.0 : 4.5) + opt("tolerance", 0.4) + (d.unknownTicks > 0 ? 0.1 : 0);
        if (dist > max) {
            flag(d, Math.min(4, 1 + (dist - max)), (dig ? "dig" : "place") + " distance=" + Text.fmt3(dist) + " max=" + Text.fmt(max));
            if (mitigates()) p.cancelled = true;
        }
    }
}
