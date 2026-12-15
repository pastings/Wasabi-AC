package dev.wasabi.detection;

import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Receives every inbound packet before Wasabi updates its state from it.
 * Runs on the Netty thread with the PlayerData lock held. Set {@code packet.cancelled = true} to drop the packet.
 */
public interface PacketCheck {
    void onPacket(PlayerData data, WrappedPacket packet);
}
