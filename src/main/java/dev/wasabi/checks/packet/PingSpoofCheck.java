package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Latency manipulation. The 1.8 client answers keep-alives immediately on its network thread and Wasabi's
 * transactions on its game thread, so a keep-alive can never be much slower than a transaction. Fake-ping
 * modules delay keep-alives (to show a high ping) or answer keep-alives that were never sent.
 * Transactions withheld for a very long time while movement keeps arriving are flagged as well, and so are
 * skipped or reordered transaction replies: the client answers them strictly in the order they arrive, and Wasabi
 * sends them in id order, so a reply that jumps over an unanswered one means the client dropped or reordered
 * packets on purpose (blink, fake lag and "transaction" disablers do this).
 */
public final class PingSpoofCheck extends Check implements PacketCheck {

    private static final class State {
        int delayed;
        long lastWithheldFlag;
        boolean trackingVerified;
        int seenSkips;
    }

    public PingSpoofCheck() {
        super("PingSpoof", CheckCategory.PACKET, "Faking latency", false);
        type('A', "Order", "Skipping or reordering transactions");
        type('B', "KeepAlive", "Answering a keep-alive the server never sent");
        type('C', "Desync", "Keep-alive latency far from transaction latency");
        type('D', "Withheld", "Withholding transactions while moving");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        long now = p.time;
        if (p.type == PacketType.TRANSACTION) {
            int skips = d.transactionSkips;
            if (skips > s.seenSkips) {
                int n = skips - s.seenSkips;
                s.seenSkips = skips;
                if (d.ticksSinceJoin > 100) flag(d, 'A', Math.min(5, n), "skipped or reordered " + n + " transaction" + (n == 1 ? "" : "s"));
            }
            return;
        }
        if (p.type == PacketType.KEEP_ALIVE) {
            long age = d.keepAliveAge(p.intValue, now);
            if (age < 0) {
                // only trust "never sent" once outbound keep-alive tracking has been seen working for this player
                if (s.trackingVerified && d.ticksSinceJoin > 200) flag(d, 'B', "answered unknown keep-alive " + p.intValue);
                return;
            }
            s.trackingVerified = true;
            int tx = d.transactionPing;
            if (tx <= 0 || d.ticksSinceJoin < 200) return;
            double slack = Math.max(opt("max-keepalive-delay-ms", 250), d.transactionJitter * 3.0);
            if (age > tx + slack) {
                if (++s.delayed >= optInt("buffer", 3)) {
                    flag(d, 'C', "keep-alive " + age + "ms vs transaction " + tx + "ms");
                    s.delayed = 0;
                }
            } else {
                s.delayed = Math.max(0, s.delayed - 1);
            }
        } else if (p.type == PacketType.FLYING) {
            long withheld = d.oldestPendingTransactionAge(now);
            long max = (long) opt("max-transaction-delay-ms", 20000);
            if (withheld > max && now - s.lastWithheldFlag > max && d.ticksSinceJoin > 200) {
                s.lastWithheldFlag = now;
                flag(d, 'D', "transactions withheld for " + withheld + "ms while moving");
            }
        }
    }
}
