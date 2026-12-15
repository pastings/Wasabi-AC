package dev.wasabi.prediction;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Tracks server teleports (PacketPlayOutPosition) until the client confirms them with a matching position packet.
 * Guarded by the owning PlayerData's lock.
 */
public final class TeleportTracker {

    public static final class Teleport {
        public final double x, y, z;
        public final boolean relative;
        public final long sent;
        public int flyingsSince;

        Teleport(double x, double y, double z, boolean relative, long sent) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.relative = relative;
            this.sent = sent;
        }
    }

    private final ArrayDeque<Teleport> pending = new ArrayDeque<Teleport>();

    /** Adds a teleport whose absolute target has already been resolved. */
    public void add(double x, double y, double z, boolean relative, long now) {
        if (pending.size() >= 16) pending.pollFirst();
        pending.add(new Teleport(x, y, z, relative, now));
    }

    /**
     * Returns the teleport confirmed by a position packet at (x, y, z), removing it and any older ones,
     * or null if the position does not match a pending teleport.
     */
    public Teleport confirm(double x, double y, double z) {
        Teleport found = null;
        for (Teleport t : pending) {
            double tol = t.relative ? 0.03 : 1.0E-4;
            if (Math.abs(t.x - x) <= tol && Math.abs(t.y - y) <= tol && Math.abs(t.z - z) <= tol) {
                found = t;
                break;
            }
        }
        if (found == null) return null;
        Iterator<Teleport> it = pending.iterator();
        while (it.hasNext()) {
            Teleport t = it.next();
            it.remove();
            if (t == found) break;
        }
        return found;
    }

    public void onFlying() {
        for (Teleport t : pending) t.flyingsSince++;
    }

    public boolean hasPending() {
        return !pending.isEmpty();
    }

    public Teleport oldest() {
        return pending.peekFirst();
    }

    public void clear() {
        pending.clear();
    }
}
