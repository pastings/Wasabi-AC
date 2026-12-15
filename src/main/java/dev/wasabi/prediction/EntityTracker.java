package dev.wasabi.prediction;

import dev.wasabi.packet.NMS;
import org.bukkit.Location;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side position history of entities near players, sampled every tick on the main thread and read by
 * packet threads for lag-compensated reach, hitbox and wall checks.
 */
public final class EntityTracker {

    public static final int HISTORY = 40; // 2 seconds at 20 TPS

    /** Position history of one entity. All access synchronises on the instance. */
    public static final class Tracked {
        public final int id;
        public final boolean player;
        public final boolean collidable; // boats, minecarts, players: can push / support the client
        public volatile String world;
        public volatile float width, height;
        public volatile boolean dead;
        private final long[] times = new long[HISTORY];
        private final double[] xs = new double[HISTORY], ys = new double[HISTORY], zs = new double[HISTORY];
        private int head, size;
        volatile long lastSeen;

        Tracked(int id, boolean player, boolean collidable) {
            this.id = id;
            this.player = player;
            this.collidable = collidable;
        }

        synchronized void add(long time, double x, double y, double z) {
            times[head] = time;
            xs[head] = x;
            ys[head] = y;
            zs[head] = z;
            head = (head + 1) % HISTORY;
            if (size < HISTORY) size++;
        }

        /** Positions recorded within [from, to] (ms). Always includes the newest entry. Returns triples x,y,z. */
        public synchronized List<double[]> between(long from, long to) {
            List<double[]> out = new ArrayList<double[]>();
            for (int i = 0; i < size; i++) {
                int idx = (head - 1 - i + HISTORY) % HISTORY;
                long t = times[idx];
                if (i == 0 || (t >= from && t <= to)) out.add(new double[]{xs[idx], ys[idx], zs[idx]});
                if (t < from) break;
            }
            return out;
        }

        /**
         * Positions in effect during [from, to]: every snapshot inside it plus the one that was current at
         * {@code from} (the start of the client's interpolation). Empty if nothing that old is recorded.
         */
        public synchronized List<double[]> window(long from, long to) {
            List<double[]> out = new ArrayList<double[]>();
            for (int i = 0; i < size; i++) {
                int idx = (head - 1 - i + HISTORY) % HISTORY;
                long t = times[idx];
                if (t > to) continue;
                out.add(new double[]{xs[idx], ys[idx], zs[idx]});
                if (t <= from) break;
            }
            return out;
        }

        public synchronized double[] latest() {
            if (size == 0) return null;
            int idx = (head - 1 + HISTORY) % HISTORY;
            return new double[]{xs[idx], ys[idx], zs[idx]};
        }

        public AABB box(double[] pos) {
            return AABB.of(pos[0], pos[1], pos[2], width, height);
        }
    }

    private final Map<Integer, Tracked> tracked = new ConcurrentHashMap<Integer, Tracked>();
    private volatile double range = 8.0;
    private int tick;
    private volatile long lastTick;

    /** Time (ms) of the newest snapshot. */
    public long lastTick() {
        return lastTick;
    }

    public void configure(double range) {
        this.range = range;
    }

    public Tracked get(int entityId) {
        return tracked.get(entityId);
    }

    /** Main thread: samples positions of all players and of living/vehicle entities near them. */
    public void tick(Collection<? extends Player> players) {
        long now = System.currentTimeMillis();
        lastTick = now;
        tick++;
        for (Player p : players) {
            record(p, now, true);
            if (p.isDead()) continue;
            double r = range;
            for (Entity e : p.getNearbyEntities(r, r, r)) {
                if (e instanceof Player) continue; // recorded in the outer loop
                if (e instanceof LivingEntity || e instanceof Boat || e instanceof Minecart) record(e, now, false);
            }
        }
        if (tick % 20 == 0) {
            Iterator<Tracked> it = tracked.values().iterator();
            while (it.hasNext()) {
                if (now - it.next().lastSeen > 5000) it.remove();
            }
        }
    }

    private void record(Entity e, long now, boolean isPlayer) {
        Tracked t = tracked.get(e.getEntityId());
        if (t != null && t.lastSeen == now) return;
        if (t == null) {
            t = new Tracked(e.getEntityId(), isPlayer, isPlayer || e instanceof Boat || e instanceof Minecart);
            updateSize(t, e);
            tracked.put(e.getEntityId(), t);
        } else if (tick % 20 == 0) {
            updateSize(t, e);
        }
        Location l = e.getLocation();
        t.world = l.getWorld().getName();
        t.dead = e.isDead();
        t.lastSeen = now;
        t.add(now, l.getX(), l.getY(), l.getZ());
    }

    private static void updateSize(Tracked t, Entity e) {
        float[] size = NMS.entitySize(e);
        if (size != null) {
            t.width = size[0];
            t.height = size[1];
        } else {
            boolean baby = e instanceof Ageable && !((Ageable) e).isAdult();
            t.width = baby ? 0.3F : 0.6F;
            t.height = baby ? 0.9F : 1.8F;
        }
    }

    public void remove(int entityId) {
        tracked.remove(entityId);
    }

    /** True if a collidable entity (other player, boat, minecart) is close to the given box. */
    public boolean collidableNear(String world, AABB area, int selfId) {
        for (Tracked t : tracked.values()) {
            if (!t.collidable || t.id == selfId || t.dead || !world.equals(t.world)) continue;
            double[] p = t.latest();
            if (p == null) continue;
            if (t.box(p).expand(0.4, 0.4, 0.4).intersects(area)) return true;
        }
        return false;
    }

    public int size() {
        return tracked.size();
    }
}
