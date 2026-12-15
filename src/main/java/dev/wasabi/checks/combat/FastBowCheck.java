package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * FastBow / FastEat by packet multiplication. The 1.8 server advances item use once per movement packet, so these
 * modules send a burst of movement packets between "start using" and "release" to fully draw a bow (or finish
 * eating) instantly. Flags a release that came with many more movement packets than real time allows, unless the
 * connection stalled shortly before (a stall delivers delayed packets in one bunch too).
 */
public final class FastBowCheck extends Check implements PacketCheck {

    private static final class State {
        long useTime;
        int useFlying = -1;
        boolean bow;
        long lastFlyingTime, lastGap;
    }

    public FastBowCheck() {
        super("FastBow", CheckCategory.COMBAT, "Drawing a bow or eating with a burst of movement packets", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            // a gap in movement packets means the connection stalled; the bunch that follows is not a cheat
            if (s.lastFlyingTime > 0 && p.time - s.lastFlyingTime > 150) s.lastGap = p.time;
            s.lastFlyingTime = p.time;
            return;
        }
        if (p.type == PacketType.BLOCK_PLACE && p.hasItem && !p.hasBlock) {
            s.useTime = p.time;
            s.useFlying = d.flyingCount;
            s.bow = p.itemId == 261;
            return;
        }
        if (p.type != PacketType.BLOCK_DIG || !"RELEASE_USE_ITEM".equals(p.action) || s.useFlying < 0) return;
        int ticks = d.flyingCount - s.useFlying;
        long ms = p.time - s.useTime;
        s.useFlying = -1;
        int min = optInt("min-ticks", 8);
        if (ticks < min || p.time - s.lastGap < ms + 1000) return;
        double allowed = ms / 50.0 + opt("tick-tolerance", 3);
        if (ticks > allowed * 1.5) {
            flag(d, Math.min(4, ticks / Math.max(1.0, allowed)), (s.bow ? "bow" : "item") + " released after " + ticks + " movement packets in "
                    + ms + "ms");
            if (mitigates()) p.cancelled = true;
        }
    }
}
