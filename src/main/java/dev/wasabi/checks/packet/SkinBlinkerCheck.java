package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/** Toggling skin layers faster than a human can click through the options menu. */
public final class SkinBlinkerCheck extends Check implements PacketCheck {

    private static final class State {
        long windowStart;
        int changes;
        int lastParts = -1;
    }

    public SkinBlinkerCheck() {
        super("SkinBlinker", CheckCategory.PACKET, "Rapidly toggling skin layers", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.SETTINGS) return;
        State s = state(d);
        if (s.lastParts >= 0 && p.skinParts != s.lastParts) {
            long window = (long) (opt("window-seconds", 3) * 1000);
            if (p.time - s.windowStart > window) {
                s.windowStart = p.time;
                s.changes = 0;
            }
            if (++s.changes > optInt("max-changes", 10)) {
                flag(d, s.changes + " skin layer changes in " + (window / 1000) + "s");
                s.changes = 0;
            }
        }
        s.lastParts = p.skinParts;
    }
}
