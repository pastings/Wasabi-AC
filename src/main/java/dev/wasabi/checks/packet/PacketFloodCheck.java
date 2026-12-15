package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Packet rates above what a client can produce: total packets per second and per-type limits. The hard limit
 * (performance / anti-crash) is enforced earlier, in the packet processor, by disconnecting the player.
 */
public final class PacketFloodCheck extends Check implements PacketCheck {

    private static final class State {
        long flaggedWindow;
    }

    public PacketFloodCheck() {
        super("PacketFlood", CheckCategory.PACKET, "Sending too many packets", true);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        int total = d.floodCount;
        int typeCount = d.typeCounts[p.type.ordinal()];
        int typeLimit = limitFor(p.type);
        boolean over = total > optInt("max-packets-per-second", 500) || (typeLimit > 0 && typeCount > typeLimit);
        if (!over) return;
        if (mitigates() && p.type != PacketType.FLYING && p.type != PacketType.KEEP_ALIVE && p.type != PacketType.TRANSACTION) {
            p.cancelled = true;
        }
        if (s.flaggedWindow != d.floodWindowStart) {
            s.flaggedWindow = d.floodWindowStart;
            flag(d, total + " packets/s (" + p.type + " " + typeCount + "/s)");
        }
    }

    private int limitFor(PacketType t) {
        switch (t) {
            case WINDOW_CLICK: return optInt("max-window-clicks-per-second", 100);
            case CUSTOM_PAYLOAD: return optInt("max-payloads-per-second", 40);
            case TAB_COMPLETE: return optInt("max-tab-completes-per-second", 20);
            case CHAT: return optInt("max-chat-per-second", 20);
            case USE_ENTITY: return optInt("max-entity-uses-per-second", 100);
            case ARM_ANIMATION: return optInt("max-swings-per-second", 120);
            case BLOCK_PLACE: return optInt("max-places-per-second", 100);
            case BLOCK_DIG: return optInt("max-digs-per-second", 150);
            case UPDATE_SIGN: return optInt("max-sign-updates-per-second", 10);
            case CREATIVE_SLOT: return optInt("max-creative-slots-per-second", 100);
            default: return 0;
        }
    }
}
