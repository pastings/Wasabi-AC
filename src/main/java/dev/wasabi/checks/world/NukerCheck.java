package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Digging several different blocks within one client tick. The 1.8 client targets exactly one block (the one under
 * the crosshair) per tick, so START_DESTROY_BLOCK for two distinct positions in one tick is impossible.
 */
public final class NukerCheck extends Check implements PacketCheck {

    private static final class State {
        long lastPos = Long.MIN_VALUE;
        int distinct;
        int window;
        int windowStarts;
    }

    public NukerCheck() {
        super("Nuker", CheckCategory.WORLD, "Breaking multiple blocks at once", true);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            s.lastPos = Long.MIN_VALUE;
            s.distinct = 0;
            if (++s.window >= 20) {
                s.window = 0;
                s.windowStarts = 0;
            }
            return;
        }
        if (p.type != PacketType.BLOCK_DIG || !"START_DESTROY_BLOCK".equals(p.action)) return;
        long pos = (((long) p.blockX & 0x3FFFFFF) << 38) | (((long) p.blockY & 0xFFF) << 26) | ((long) p.blockZ & 0x3FFFFFF);
        if (pos != s.lastPos) {
            s.distinct++;
            s.lastPos = pos;
        }
        s.windowStarts++;
        int maxPerTick = optInt("max-blocks-per-tick", 1);
        if (s.distinct > maxPerTick) {
            flag(d, s.distinct - maxPerTick, s.distinct + " different blocks dug in one tick");
            if (mitigates()) p.cancelled = true;
        } else if (s.windowStarts > optInt("max-starts-per-second", 45)) {
            flag(d, 0.5, s.windowStarts + " digs started in one second");
            if (mitigates()) p.cancelled = true;
        }
    }
}
