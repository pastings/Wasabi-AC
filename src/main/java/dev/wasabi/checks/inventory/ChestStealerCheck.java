package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Chest stealers (and auto-armor / inventory managers in containers):
 * <ul>
 * <li>Reaction: the first click lands sooner after the chest opened than a human can react. The time is measured
 * from when the server sent the window, minus the player's own round trip, so ping does not count.</li>
 * <li>Rhythm: shift-clicks out of a container at a fixed tick interval (a configured "delay").</li>
 * </ul>
 * Mouse movement between slots makes human shift-clicking uneven; a stealer's delay is exact.
 */
public final class ChestStealerCheck extends Check implements PacketCheck {

    private static final class State {
        final Buffer reaction = new Buffer();
        int window = -1;
        boolean firstClickSeen;
        int lastClickTick = -1;
        final double[] gaps = new double[16];
        int count;
    }

    public ChestStealerCheck() {
        super("ChestStealer", CheckCategory.INVENTORY, "Taking items from containers faster or more evenly than a human", false);
        type('A', "Reaction", "Taking the first item faster than a human can react");
        type('B', "Rhythm", "Shift-clicking items out at a machine-even rhythm");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.WINDOW_CLICK || p.windowId == 0 || d.gameMode == 1) return;
        State s = state(d);
        if (p.windowId != s.window) {
            s.window = p.windowId;
            s.firstClickSeen = false;
            s.count = 0;
            s.lastClickTick = -1;
        }
        if (!s.firstClickSeen) {
            s.firstClickSeen = true;
            long reaction = p.time - d.windowChangeTime - d.transactionPing - d.transactionJitter;
            if (d.openWindowId == p.windowId && d.windowChangeTime > 0 && reaction < opt("min-reaction-ms", 40)) {
                if (s.reaction.add(1, 20) > optInt("reaction-buffer", 3)) {
                    flag(d, 'A', "first click " + Math.max(0, reaction) + "ms after the container opened (ping removed)");
                }
            } else {
                s.reaction.decay(0.5);
            }
        }
        if (p.mode != 1) return; // shift-click
        if (s.lastClickTick >= 0) {
            int gap = d.flyingCount - s.lastClickTick;
            if (gap <= 8) s.gaps[s.count++] = gap;
            else s.count = 0;
        }
        s.lastClickTick = d.flyingCount;
        int need = Math.max(6, Math.min(s.gaps.length, optInt("samples", 8)));
        if (s.count < need) return;
        double std = MathUtil.stdDev(s.gaps, s.count), mean = MathUtil.mean(s.gaps, s.count);
        s.count = 0;
        if (std < opt("max-deviation", 0.15) && mean >= 1) {
            flag(d, 'B', "" + need + " shift-clicks exactly " + Text.fmt(mean) + " ticks apart (deviation " + Text.fmt3(std) + ")");
        }
    }
}
