package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Blink / fake lag. The 1.8.9 client answers Wasabi's transactions from its game loop, and the same loop sends a
 * movement packet every tick (also with a menu open). Both travel on the same connection, in order. So when replies
 * keep arriving but movement packets do not, the client is running and holding its movement back on purpose: blink,
 * "fake lag" and some disablers do exactly that, then release everything at once.
 * <p>
 * Exempt: dead players, respawn and world-change screens, the first seconds after joining, and vehicles.
 */
public final class BlinkCheck extends Check implements PacketCheck {

    private static final class State {
        long lastFlag;
    }

    public BlinkCheck() {
        super("Blink", CheckCategory.PACKET, "Holding movement back while the client keeps running", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.TRANSACTION) return;
        if (d.dead || !d.positionInitialized || d.ticksSinceJoin < 100 || d.ticksSinceRespawn < 40 || d.insideVehicle || d.lastFlying == 0) return;
        long held = p.time - d.lastFlying;
        long max = (long) opt("max-hold-ms", 1000);
        if (held <= max) return;
        State s = state(d);
        if (p.time - s.lastFlag < max) return;
        s.lastFlag = p.time;
        flag(d, Math.min(4, held / (double) max), "no movement for " + held + "ms while answering transactions");
    }
}
