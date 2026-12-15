package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Replay stages: a private, empty world ({@code replay.stage.world}) where a replay is rebuilt away from the live
 * game. Only the part of the map the fight happened in is copied, and only the blocks that can be seen (a block is
 * copied when at least one side touches air, glass, leaves or another see-through block), so a survival-games
 * fight is redrawn as a floating diorama of what the players actually saw.
 * <p>
 * Threading: chunk snapshots are taken on the main thread, the visible-block scan runs asynchronously on the
 * snapshots (they are immutable copies), and blocks are placed and cleared on the main thread in batches of
 * {@code replay.stage.blocks-per-tick}.
 * <p>
 * Limitation: the map is copied as it is when the replay starts, not as it was during the fight. Blocks placed or
 * broken since then show in their current state, and signs, banners and heads lose their text and skins.
 */
public final class ReplayStage {

    /** A built stage: where it is and what was placed. */
    public static final class Stage {
        public final int slot;
        public final World world;
        /** Add to a recorded x/z to get the stage x/z (y is unchanged). */
        public final double ox, oz;
        final int minX, minY, minZ, maxX, maxY, maxZ;  // source box
        final List<int[]> placed = new ArrayList<int[]>();
        public int blocks;
        boolean released;

        Stage(int slot, World world, double ox, double oz, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            this.slot = slot;
            this.world = world;
            this.ox = ox;
            this.oz = oz;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        public int floorY() {
            return minY;
        }
    }

    public interface Ready {
        void ready(Stage stage, String error);
    }

    /** Empty chunks: nothing but void. */
    private static final class VoidGenerator extends ChunkGenerator {
        @Override
        public byte[][] generateBlockSections(World world, Random random, int x, int z, BiomeGrid biomes) {
            return new byte[world.getMaxHeight() / 16][];
        }

        @Override
        public List<BlockPopulator> getDefaultPopulators(World world) {
            return Collections.emptyList();
        }

        @Override
        public boolean canSpawn(World world, int x, int z) {
            return true;
        }

        @Override
        public Location getFixedSpawnLocation(World world, Random random) {
            return new Location(world, 0.5, 100, 0.5);
        }
    }

    private static final int SLOT_SPACING = 1024;

    private final Wasabi plugin;
    private final Set<Integer> usedSlots = new HashSet<Integer>();
    private World world;

    public ReplayStage(Wasabi plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.getConfiguration().bool("replay.stage.enabled", true);
    }

    public boolean isStageWorld(World w) {
        return world != null && w != null && w.getUID().equals(world.getUID());
    }

    /** The stage world, created on first use. */
    public World world() {
        if (world != null) return world;
        String name = plugin.getConfiguration().str("replay.stage.world", "wasabi_replays");
        World w = plugin.getServer().getWorld(name);
        if (w == null) {
            plugin.getLogger().info("Creating the replay stage world '" + name + "' (empty void world)");
            w = new WorldCreator(name).generator(new VoidGenerator()).environment(World.Environment.NORMAL)
                    .type(WorldType.FLAT).generateStructures(false).createWorld();
        }
        if (w != null) {
            w.setKeepSpawnInMemory(false);
            w.setAutoSave(false);
            w.setStorm(false);
            w.setThundering(false);
            w.setGameRuleValue("doDaylightCycle", "false");
            w.setGameRuleValue("doMobSpawning", "false");
            w.setGameRuleValue("doFireTick", "false");
            w.setGameRuleValue("mobGriefing", "false");
            w.setGameRuleValue("randomTickSpeed", "0");
            w.setTime(6000);
        }
        world = w;
        return w;
    }

    /**
     * Builds a stage around a source box (block coordinates, inclusive) and calls {@code ready} on the main thread.
     * The box is clamped to {@code replay.stage.max-width} / {@code max-height} around its centre.
     */
    public void build(World source, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, final Ready ready) {
        final World stageWorld;
        try {
            stageWorld = world();
        } catch (RuntimeException e) {
            plugin.getLog().error("Creating the replay stage world", e);
            ready.ready(null, "could not create the stage world (" + e.getMessage() + ")");
            return;
        }
        if (stageWorld == null) {
            ready.ready(null, "could not create the stage world");
            return;
        }
        int maxW = Math.max(16, plugin.getConfiguration().integer("replay.stage.max-width", 96));
        int maxH = Math.max(16, plugin.getConfiguration().integer("replay.stage.max-height", 48));
        if (maxX - minX + 1 > maxW) {
            int c = (minX + maxX) / 2;
            minX = c - maxW / 2;
            maxX = minX + maxW - 1;
        }
        if (maxZ - minZ + 1 > maxW) {
            int c = (minZ + maxZ) / 2;
            minZ = c - maxW / 2;
            maxZ = minZ + maxW - 1;
        }
        if (maxY - minY + 1 > maxH) {
            int c = (minY + maxY) / 2;
            minY = c - maxH / 2;
            maxY = minY + maxH - 1;
        }
        minY = Math.max(0, minY);
        maxY = Math.min(source.getMaxHeight() - 1, maxY);

        int slot = 0;
        while (usedSlots.contains(slot)) slot++;
        usedSlots.add(slot);
        int baseX = (slot + 1) * SLOT_SPACING;
        final Stage stage = new Stage(slot, stageWorld, baseX - minX, -minZ, minX, minY, minZ, maxX, maxY, maxZ);

        // main thread: snapshots of the source chunks and of the stage chunks (to clear leftovers)
        final Map<Long, ChunkSnapshot> src = new HashMap<Long, ChunkSnapshot>();
        final Map<Long, ChunkSnapshot> dst = new HashMap<Long, ChunkSnapshot>();
        try {
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                    src.put(key(cx, cz), source.getChunkAt(cx, cz).getChunkSnapshot(false, false, false));
                }
            }
            int sMinX = minX + (int) stage.ox, sMaxX = maxX + (int) stage.ox, sMinZ = minZ + (int) stage.oz, sMaxZ = maxZ + (int) stage.oz;
            for (int cx = sMinX >> 4; cx <= sMaxX >> 4; cx++) {
                for (int cz = sMinZ >> 4; cz <= sMaxZ >> 4; cz++) {
                    dst.put(key(cx, cz), stageWorld.getChunkAt(cx, cz).getChunkSnapshot(false, false, false));
                }
            }
        } catch (RuntimeException e) {
            release(stage);
            plugin.getLog().error("Reading the chunks for a replay stage", e);
            ready.ready(null, "could not read the map (" + e.getMessage() + ")");
            return;
        }

        final int x0 = minX, y0 = minY, z0 = minZ, x1 = maxX, y1 = maxY, z1 = maxZ;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            final List<int[]> visible = new ArrayList<int[]>();
            final int cap = Math.max(5000, plugin.getConfiguration().integer("replay.stage.max-blocks", 80000));
            final List<int[]> leftovers = new ArrayList<int[]>();
            try {
                for (int x = x0; x <= x1; x++) {
                    for (int z = z0; z <= z1; z++) {
                        for (int y = y0; y <= y1; y++) {
                            int id = typeAt(src, x, y, z);
                            if (id == 0) continue;
                            if (visible.size() < cap && exposed(src, x, y, z, x0, y0, z0, x1, y1, z1)) {
                                visible.add(new int[]{x + (int) stage.ox, y, z + (int) stage.oz, id, dataAt(src, x, y, z)});
                            }
                        }
                    }
                }
                for (int x = x0; x <= x1; x++) {
                    for (int z = z0; z <= z1; z++) {
                        int sx = x + (int) stage.ox, sz = z + (int) stage.oz;
                        for (int y = 0; y < 256; y++) if (typeAt(dst, sx, y, sz) != 0) leftovers.add(new int[]{sx, y, sz});
                    }
                }
            } catch (RuntimeException e) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    plugin.getLog().error("Scanning a replay stage", e);
                    release(stage);
                    ready.ready(null, "could not scan the map (" + e.getMessage() + ")");
                });
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> place(stage, leftovers, visible, ready));
        });
    }

    private void place(final Stage stage, final List<int[]> leftovers, final List<int[]> visible, final Ready ready) {
        final int perTick = Math.max(500, plugin.getConfiguration().integer("replay.stage.blocks-per-tick", 6000));
        final int[] i = {0, 0};
        stage.blocks = visible.size();
        new org.bukkit.scheduler.BukkitRunnable() {
            @Override
            public void run() {
                if (stage.released) {
                    cancel();
                    return;
                }
                try {
                    int budget = perTick;
                    while (budget > 0 && i[0] < leftovers.size()) {
                        int[] b = leftovers.get(i[0]++);
                        stage.world.getBlockAt(b[0], b[1], b[2]).setType(Material.AIR, false);
                        budget--;
                    }
                    while (budget > 0 && i[1] < visible.size()) {
                        int[] b = visible.get(i[1]++);
                        Block block = stage.world.getBlockAt(b[0], b[1], b[2]);
                        setBlock(block, b[3], b[4]);
                        stage.placed.add(new int[]{b[0], b[1], b[2]});
                        budget--;
                    }
                    if (i[0] >= leftovers.size() && i[1] >= visible.size()) {
                        cancel();
                        ready.ready(stage, null);
                    }
                } catch (RuntimeException e) {
                    cancel();
                    plugin.getLog().error("Placing a replay stage", e);
                    clear(stage, false);
                    ready.ready(null, "could not build the stage (" + e.getMessage() + ")");
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    @SuppressWarnings("deprecation")
    private static void setBlock(Block block, int id, int data) {
        block.setTypeIdAndData(id, (byte) data, false);
    }

    /** Removes a stage's blocks; in batches unless {@code now} (plugin shutdown). */
    public void clear(final Stage stage, boolean now) {
        if (stage == null || stage.released) return;
        stage.released = true;
        final List<int[]> blocks = new ArrayList<int[]>(stage.placed);
        stage.placed.clear();
        if (now) {
            for (int[] b : blocks) stage.world.getBlockAt(b[0], b[1], b[2]).setType(Material.AIR, false);
            release(stage);
            return;
        }
        final int perTick = Math.max(500, plugin.getConfiguration().integer("replay.stage.blocks-per-tick", 6000));
        final int[] i = {0};
        new org.bukkit.scheduler.BukkitRunnable() {
            @Override
            public void run() {
                try {
                    int budget = perTick;
                    while (budget-- > 0 && i[0] < blocks.size()) {
                        int[] b = blocks.get(i[0]++);
                        stage.world.getBlockAt(b[0], b[1], b[2]).setType(Material.AIR, false);
                    }
                } catch (RuntimeException e) {
                    plugin.getLog().error("Clearing a replay stage", e);
                    i[0] = blocks.size();
                }
                if (i[0] >= blocks.size()) {
                    cancel();
                    release(stage);
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private void release(Stage stage) {
        stage.released = true;
        usedSlots.remove(stage.slot);
    }

    private static long key(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xffffffffL);
    }

    @SuppressWarnings("deprecation")
    private static int typeAt(Map<Long, ChunkSnapshot> m, int x, int y, int z) {
        if (y < 0 || y > 255) return 0;
        ChunkSnapshot s = m.get(key(x >> 4, z >> 4));
        return s == null ? 0 : s.getBlockTypeId(x & 15, y, z & 15);
    }

    private static int dataAt(Map<Long, ChunkSnapshot> m, int x, int y, int z) {
        ChunkSnapshot s = m.get(key(x >> 4, z >> 4));
        return s == null ? 0 : s.getBlockData(x & 15, y, z & 15);
    }

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** True when at least one side of the block faces something see-through inside the box. */
    private static boolean exposed(Map<Long, ChunkSnapshot> m, int x, int y, int z, int x0, int y0, int z0, int x1, int y1, int z1) {
        int id = typeAt(m, x, y, z);
        boolean liquid = id >= 8 && id <= 11;
        if (!liquid && !occluding(id)) return true; // glass, leaves, slabs, torches...: always drawn
        for (int[] d : SIDES) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            if (nx < x0 || nx > x1 || nz < z0 || nz > z1 || ny < y0) continue; // the cut edges of the diorama stay hidden
            if (ny > y1) return true;
            int n = typeAt(m, nx, ny, nz);
            // a liquid only shows where it meets air; a solid wherever it meets anything see-through
            if (liquid ? n == 0 : !occluding(n)) return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static boolean occluding(int id) {
        if (id == 0) return false;
        Material mat = Material.getMaterial(id);
        return mat != null && mat.isOccluding();
    }
}
