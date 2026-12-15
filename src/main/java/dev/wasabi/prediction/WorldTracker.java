package dev.wasabi.prediction;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe copy of the world around players, used by the prediction engine on Netty threads.
 * <p>
 * Chunks near players are captured as immutable {@link ChunkSnapshot}s on the main thread. Block change events
 * mark chunks dirty (re-captured next tick) and record the changed position with a timestamp. Positions changed
 * recently are reported as "uncertain" so that latency (the client seeing a block earlier or later than the
 * server) is never interpreted as cheating.
 */
public final class WorldTracker implements Listener {

    static final class WorldCache {
        final ConcurrentHashMap<Long, ChunkSnapshot> chunks = new ConcurrentHashMap<Long, ChunkSnapshot>();
        final ConcurrentHashMap<Long, Long> recentChanges = new ConcurrentHashMap<Long, Long>();
        final Set<Long> dirty = new HashSet<Long>();
        final Map<Long, Long> lastWanted = new HashMap<Long, Long>();
        final Map<Long, Long> capturedAt = new HashMap<Long, Long>();
    }

    private final ConcurrentHashMap<String, WorldCache> worlds = new ConcurrentHashMap<String, WorldCache>();
    private volatile int radius = 1;
    private volatile long refreshMs = 5000;

    public void configure(int radius, long refreshMs) {
        this.radius = Math.max(0, Math.min(3, radius));
        this.refreshMs = Math.max(500, refreshMs);
    }

    static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    public static long blockKey(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    private WorldCache cache(String world) {
        WorldCache c = worlds.get(world);
        if (c == null) {
            WorldCache n = new WorldCache();
            c = worlds.putIfAbsent(world, n);
            if (c == null) c = n;
        }
        return c;
    }

    /** Returns a read-only view for packet threads. */
    public WorldView view(String world) {
        return new WorldView(world == null ? null : worlds.get(world));
    }

    /** Main thread: captures/refreshes chunks around every online player and evicts unused ones. */
    public void tick(Collection<? extends Player> players) {
        long now = System.currentTimeMillis();
        int r = radius;
        for (Player p : players) {
            World w = p.getWorld();
            WorldCache c = cache(w.getName());
            Location l = p.getLocation();
            int pcx = l.getBlockX() >> 4, pcz = l.getBlockZ() >> 4;
            for (int cx = pcx - r; cx <= pcx + r; cx++) {
                for (int cz = pcz - r; cz <= pcz + r; cz++) {
                    long key = chunkKey(cx, cz);
                    c.lastWanted.put(key, now);
                    Long captured = c.capturedAt.get(key);
                    boolean need = captured == null || c.dirty.contains(key) || now - captured > refreshMs;
                    if (!need) continue;
                    if (!w.isChunkLoaded(cx, cz)) {
                        c.chunks.remove(key);
                        c.capturedAt.remove(key);
                        continue;
                    }
                    Chunk chunk = w.getChunkAt(cx, cz);
                    c.chunks.put(key, chunk.getChunkSnapshot(false, false, false));
                    c.capturedAt.put(key, now);
                    c.dirty.remove(key);
                }
            }
        }
        for (WorldCache c : worlds.values()) {
            Iterator<Map.Entry<Long, Long>> it = c.lastWanted.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, Long> e = it.next();
                if (now - e.getValue() > 10000) {
                    c.chunks.remove(e.getKey());
                    c.capturedAt.remove(e.getKey());
                    c.dirty.remove(e.getKey());
                    it.remove();
                }
            }
            Iterator<Map.Entry<Long, Long>> rc = c.recentChanges.entrySet().iterator();
            while (rc.hasNext()) {
                if (now - rc.next().getValue() > 10000) rc.remove();
            }
        }
    }

    /** Records a block change (thread-safe; also used from packet threads for server block-change packets). */
    public void markChanged(String world, int x, int y, int z) {
        WorldCache c = cache(world);
        c.recentChanges.put(blockKey(x, y, z), System.currentTimeMillis());
    }

    private void mark(Block b) {
        if (b == null) return;
        WorldCache c = cache(b.getWorld().getName());
        c.recentChanges.put(blockKey(b.getX(), b.getY(), b.getZ()), System.currentTimeMillis());
        c.dirty.add(chunkKey(b.getX() >> 4, b.getZ() >> 4));
    }

    public int cachedChunks() {
        int n = 0;
        for (WorldCache c : worlds.values()) n += c.chunks.size();
        return n;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlace(BlockPlaceEvent e) {
        mark(e.getBlockPlaced()); // even when cancelled: the client briefly saw the block
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        mark(e.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        mark(e.getBlock());
        BlockFace f = e.getDirection();
        mark(e.getBlock().getRelative(f));
        for (Block b : e.getBlocks()) {
            mark(b);
            mark(b.getRelative(f));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        mark(e.getBlock());
        mark(e.getBlock().getRelative(e.getDirection()));
        mark(e.getBlock().getRelative(e.getDirection(), 2));
        for (Block b : e.getBlocks()) {
            mark(b);
            mark(b.getRelative(e.getDirection().getOppositeFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStructure(StructureGrowEvent e) {
        for (BlockState s : e.getBlocks()) mark(s.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        for (Block b : e.blockList()) mark(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        mark(e.getBlock());
        for (Block b : e.blockList()) mark(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRedstone(BlockRedstoneEvent e) {
        mark(e.getBlock());
        mark(e.getBlock().getRelative(BlockFace.UP));
        mark(e.getBlock().getRelative(BlockFace.DOWN));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        int id = b.getTypeId();
        // doors, trapdoors and fence gates toggle their collision shape when used
        if (id == 64 || id == 71 || (id >= 193 && id <= 197) || id == 96 || id == 167 || id == 107 || (id >= 183 && id <= 187)) {
            mark(b);
            mark(b.getRelative(BlockFace.UP));
            mark(b.getRelative(BlockFace.DOWN));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        mark(e.getBlockClicked().getRelative(e.getBlockFace()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        mark(e.getBlockClicked().getRelative(e.getBlockFace()));
        mark(e.getBlockClicked());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkUnload(ChunkUnloadEvent e) {
        WorldCache c = worlds.get(e.getWorld().getName());
        if (c == null) return;
        long key = chunkKey(e.getChunk().getX(), e.getChunk().getZ());
        c.chunks.remove(key);
        c.capturedAt.remove(key);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent e) {
        worlds.remove(e.getWorld().getName());
    }

    /** Read-only, thread-safe accessor over the snapshots of one world. */
    public static final class WorldView {
        private final WorldCache cache;
        private long lastKey = Long.MIN_VALUE;
        private ChunkSnapshot last;

        WorldView(WorldCache cache) {
            this.cache = cache;
        }

        public boolean isValid() {
            return cache != null;
        }

        private ChunkSnapshot chunk(int x, int z) {
            if (cache == null) return null;
            long key = chunkKey(x >> 4, z >> 4);
            if (key == lastKey && last != null) return last;
            ChunkSnapshot s = cache.chunks.get(key);
            lastKey = key;
            last = s;
            return s;
        }

        public boolean isLoaded(int x, int z) {
            return chunk(x, z) != null;
        }

        /** Block id, 0 outside the world height, or -1 when the chunk is not cached. */
        public int getId(int x, int y, int z) {
            if (y < 0 || y > 255) return 0;
            ChunkSnapshot s = chunk(x, z);
            return s == null ? -1 : s.getBlockTypeId(x & 15, y, z & 15);
        }

        public int getData(int x, int y, int z) {
            if (y < 0 || y > 255) return 0;
            ChunkSnapshot s = chunk(x, z);
            return s == null ? 0 : s.getBlockData(x & 15, y, z & 15);
        }

        /** True if this block changed within the given time window (client may see a different state). */
        public boolean changedWithin(int x, int y, int z, long windowMs) {
            if (cache == null) return true;
            Long t = cache.recentChanges.get(blockKey(x, y, z));
            return t != null && System.currentTimeMillis() - t <= windowMs;
        }
    }
}
