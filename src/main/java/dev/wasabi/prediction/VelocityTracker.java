package dev.wasabi.prediction;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;

/**
 * Tracks server-sent velocity (knockback) and explosion motion and when the client acknowledged them.
 * <p>
 * Right after every velocity packet Wasabi writes a confirm-transaction packet. Until the client answers that
 * transaction the velocity is optional (the client may or may not have processed it); once acknowledged it
 * must appear in the very next movement. Guarded by the owning PlayerData's lock.
 */
public final class VelocityTracker {

    public static final class Entry {
        public final double x, y, z;
        public final boolean explosion;
        public final short transaction;
        public final long sent;
        public boolean acked;
        public boolean used;
        public int flyingsSinceAck;
        public int flyingsSinceSent;

        Entry(double x, double y, double z, boolean explosion, short transaction, long sent) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.explosion = explosion;
            this.transaction = transaction;
            this.sent = sent;
        }

        public double horizontal() {
            return Math.sqrt(x * x + z * z);
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<Entry>();
    private int ticksSinceVelocity = 1000;
    private Entry lastRequired;

    public void add(double x, double y, double z, boolean explosion, short transaction, long now) {
        if (entries.size() >= 8) entries.pollFirst();
        entries.add(new Entry(x, y, z, explosion, transaction, now));
    }

    public void onTransaction(short id) {
        for (Entry e : entries) if (e.transaction == id) e.acked = true;
    }

    /** Unused velocities that may apply to the coming movement. */
    public List<Entry> candidates() {
        List<Entry> out = new ArrayList<Entry>(2);
        for (Entry e : entries) if (!e.used) out.add(e);
        return out;
    }

    /** The acknowledged, unused velocity that must be present in this movement, or null. */
    public Entry required() {
        for (Entry e : entries) if (e.acked && !e.used && e.flyingsSinceAck == 0) return e;
        return null;
    }

    public void markUsed(Entry e) {
        e.used = true;
        ticksSinceVelocity = 0;
        lastRequired = e;
    }

    /** Called after each movement packet. */
    public void onFlying() {
        ticksSinceVelocity++;
        Iterator<Entry> it = entries.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            e.flyingsSinceSent++;
            if (e.acked) e.flyingsSinceAck++;
            if (e.used || (e.acked && e.flyingsSinceAck > 1) || e.flyingsSinceSent > 200) it.remove();
        }
    }

    public int ticksSinceVelocity() {
        return ticksSinceVelocity;
    }

    public Entry lastUsed() {
        return lastRequired;
    }

    public boolean hasPending() {
        for (Entry e : entries) if (!e.used) return true;
        return false;
    }

    public void clear() {
        entries.clear();
    }
}
