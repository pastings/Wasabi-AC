package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Blink / fake-lag: the client keeps answering Wasabi's transactions with a normal round trip (so its game loop is
 * running) but sends no movement packets, which a running 1.8 client sends every tick. A frozen client answers
 * the queued transactions all at once with a large round trip, which is not counted.
 */
public final class TimerManipulationCheck extends Check implements PacketCheck {

    private static final class State {
        int answeredWhileWithheld;
        double baseline = -1;
    }

    public TimerManipulationCheck() {
        super("TimerManipulation", CheckCategory.PACKET, "Holding back movement packets (blink)", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            s.answeredWhileWithheld = 0;
            return;
        }
        if (p.type != PacketType.TRANSACTION || p.windowId != 0 || p.actionNumber >= 0) return;
        long gap = p.time - d.lastFlying;
        int rtt = d.transactionPing;
        if (gap < 150) {
            s.baseline = s.baseline < 0 ? rtt : s.baseline * 0.95 + rtt * 0.05;
            return;
        }
        if (d.dead || d.insideVehicle || d.ticksSinceRespawn < 40 || d.ticksSinceJoin < 100 || s.baseline < 0
                || p.time - d.lastWorldChange < 5000) return;
        if (gap > opt("min-gap-ms", 500) && rtt < s.baseline + opt("rtt-slack-ms", 150)) {
            if (++s.answeredWhileWithheld >= optInt("transactions", 10)) {
                flag(d, "no movement for " + gap + "ms while answering transactions in " + rtt + "ms");
                s.answeredWhileWithheld = 0;
            }
        }
    }
}
