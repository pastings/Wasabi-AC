package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Placing blocks on every consecutive tick. Holding the use key places every 4 ticks in 1.8; clicking can place
 * faster, but no human presses the key on many consecutive 50 ms ticks.
 */
public final class FastPlaceCheck extends Check implements PacketCheck {

    private static final class State {
        int thisTick;
        int streak;
    }

    public FastPlaceCheck() {
        super("FastPlace", CheckCategory.WORLD, "Placing blocks faster than possible", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            s.streak = s.thisTick > 0 ? s.streak + 1 : 0;
            s.thisTick = 0;
            int max = optInt("max-consecutive-ticks", 8);
            if (s.streak > max) {
                flag(d, "placed on " + s.streak + " consecutive ticks");
                s.streak = 0;
            }
            return;
        }
        if (p.type != PacketType.BLOCK_PLACE || p.face == 255 || d.gameMode == 1) return;
        s.thisTick++;
        int maxPerTick = optInt("max-per-tick", 3);
        if (s.thisTick > maxPerTick) {
            flag(d, s.thisTick + " placements in one tick");
            if (mitigates()) p.cancelled = true;
        }
    }
}
