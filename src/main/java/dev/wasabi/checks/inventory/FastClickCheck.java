package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Inventory clicks faster than a human (chest stealers, auto-armor, inventory cleaners). Drag (mode 5) and
 * double-click (mode 6) collections legitimately produce many packets per tick and are not counted.
 */
public final class FastClickCheck extends Check implements PacketCheck {

    private static final class State {
        int thisTick;
        int streak;
    }

    public FastClickCheck() {
        super("FastClick", CheckCategory.INVENTORY, "Clicking inventory slots too fast", false);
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
            if (s.streak > optInt("max-consecutive-ticks", 10)) {
                flag(d, "clicked on " + s.streak + " consecutive ticks");
                s.streak = 0;
            }
            return;
        }
        if (p.type != PacketType.WINDOW_CLICK || p.mode == 5 || p.mode == 6 || d.gameMode == 1) return;
        if (p.slot == -999) return;
        s.thisTick++;
        if (s.thisTick > optInt("max-per-tick", 3)) {
            flag(d, s.thisTick + " clicks in one tick (mode " + p.mode + ")");
            if (mitigates()) p.cancelled = true;
        }
    }
}
