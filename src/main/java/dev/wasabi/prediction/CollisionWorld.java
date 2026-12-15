package dev.wasabi.prediction;

import dev.wasabi.util.MathUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-player collision accessor used during one movement tick. Wraps a {@link WorldTracker.WorldView}, caches block
 * shapes for the duration of the tick, and records whether any queried block was uncertain (unloaded chunk,
 * recently changed block or a shape that cannot be reproduced exactly).
 */
public final class CollisionWorld {

    private static final AABB[] EMPTY = new AABB[0];
    private WorldTracker.WorldView view;
    private long uncertainWindowMs;
    private boolean uncertain;
    private String uncertainReason;
    private final Map<Long, AABB[]> shapeCache = new HashMap<Long, AABB[]>();
    private final Map<Long, String> uncertainCache = new HashMap<Long, String>();
    private final List<AABB> scratch = new ArrayList<AABB>();

    public void reset(WorldTracker.WorldView view, long uncertainWindowMs) {
        this.view = view;
        this.uncertainWindowMs = uncertainWindowMs;
        this.uncertain = false;
        this.uncertainReason = null;
        this.shapeCache.clear();
        this.uncertainCache.clear();
    }

    public WorldTracker.WorldView view() {
        return view;
    }

    public boolean isUncertain() {
        return uncertain;
    }

    public String getUncertainReason() {
        return uncertainReason;
    }

    public void markUncertain(String reason) {
        if (!uncertain) {
            uncertain = true;
            uncertainReason = reason;
        }
    }

    /** Clears the uncertainty flag (used to evaluate several candidates independently). */
    public void clearUncertain() {
        uncertain = false;
        uncertainReason = null;
    }

    public int getId(int x, int y, int z) {
        int id = view.getId(x, y, z);
        if (id < 0) {
            markUncertain("unloaded chunk");
            return 0;
        }
        return id;
    }

    private AABB[] shape(int x, int y, int z) {
        long key = WorldTracker.blockKey(x, y, z);
        AABB[] cached = shapeCache.get(key);
        if (cached != null) {
            String reason = uncertainCache.get(key);
            if (reason != null) markUncertain(reason);
            return cached;
        }
        int id = view.getId(x, y, z);
        String reason = null;
        AABB[] arr;
        if (id < 0) {
            reason = "unloaded chunk";
            arr = EMPTY;
        } else {
            if (view.changedWithin(x, y, z, uncertainWindowMs)) reason = "recent block change";
            if (id == 0) {
                arr = EMPTY;
            } else {
                scratch.clear();
                boolean exact = BlockShapes.addBoxes(view, x, y, z, id, view.getData(x, y, z), null, scratch);
                if (!exact && reason == null) reason = "complex block shape";
                arr = scratch.isEmpty() ? EMPTY : scratch.toArray(new AABB[scratch.size()]);
            }
        }
        shapeCache.put(key, arr);
        if (reason != null) {
            uncertainCache.put(key, reason);
            markUncertain(reason);
        }
        return arr;
    }

    /** Vanilla getCollidingBoundingBoxes (blocks only). */
    public List<AABB> getCollisions(AABB bb) {
        List<AABB> out = new ArrayList<AABB>();
        int i = MathUtil.floor(bb.minX), j = MathUtil.floor(bb.maxX + 1.0D);
        int k = MathUtil.floor(bb.minY), l = MathUtil.floor(bb.maxY + 1.0D);
        int i1 = MathUtil.floor(bb.minZ), j1 = MathUtil.floor(bb.maxZ + 1.0D);
        for (int x = i; x < j; x++) {
            for (int z = i1; z < j1; z++) {
                for (int y = k - 1; y < l; y++) {
                    for (AABB box : shape(x, y, z)) {
                        if (box.intersects(bb) || (box.maxY == box.minY && bb.maxX > box.minX && bb.minX < box.maxX
                                && bb.maxZ > box.minZ && bb.minZ < box.maxZ && bb.maxY > box.minY && bb.minY <= box.maxY)) {
                            out.add(box);
                        }
                    }
                }
            }
        }
        return out;
    }

    public boolean hasCollisions(AABB bb) {
        return !getCollisions(bb).isEmpty();
    }

    /** Vanilla isInWater: water anywhere in the integer cell range of bb.expand(0,-0.4,0).contract(0.001). */
    public boolean isInWater(AABB entityBox) {
        AABB bb = entityBox.expand(0, -0.4, 0).contract(0.001, 0.001, 0.001);
        return anyIn(bb, true, false, false);
    }

    /** Vanilla isInLava: lava in bb.expand(-0.1,-0.4,-0.1). */
    public boolean isInLava(AABB entityBox) {
        AABB bb = entityBox.expand(-0.1, -0.4, -0.1);
        return anyIn(bb, false, true, false);
    }

    public boolean isAnyLiquid(AABB bb) {
        return anyIn(bb, true, true, false);
    }

    /** True if non-source water (which pushes the player) is present near the box. */
    public boolean isFlowingWaterNear(AABB entityBox) {
        AABB bb = entityBox.expand(1.0, 0, 1.0).expand(0, -0.4, 0);
        return anyIn(bb, true, false, true);
    }

    private boolean anyIn(AABB bb, boolean water, boolean lava, boolean flowingOnly) {
        int i = MathUtil.floor(bb.minX), j = MathUtil.floor(bb.maxX + 1.0D);
        int k = MathUtil.floor(bb.minY), l = MathUtil.floor(bb.maxY + 1.0D);
        int i1 = MathUtil.floor(bb.minZ), j1 = MathUtil.floor(bb.maxZ + 1.0D);
        for (int x = i; x < j; x++) {
            for (int y = k; y < l; y++) {
                for (int z = i1; z < j1; z++) {
                    int id = getId(x, y, z);
                    if ((water && BlockShapes.isWater(id)) || (lava && BlockShapes.isLava(id))) {
                        if (!flowingOnly) return true;
                        if (id == 8 || view.getData(x, y, z) != 0) return true;
                    }
                }
            }
        }
        return false;
    }

    /** Block ids touched by doBlockCollisions (bb contracted by 0.001, inclusive cell range). */
    public boolean touches(AABB entityBox, int blockId) {
        int i = MathUtil.floor(entityBox.minX + 0.001), j = MathUtil.floor(entityBox.maxX - 0.001);
        int k = MathUtil.floor(entityBox.minY + 0.001), l = MathUtil.floor(entityBox.maxY - 0.001);
        int i1 = MathUtil.floor(entityBox.minZ + 0.001), j1 = MathUtil.floor(entityBox.maxZ - 0.001);
        for (int x = i; x <= j; x++) {
            for (int y = k; y <= l; y++) {
                for (int z = i1; z <= j1; z++) {
                    if (getId(x, y, z) == blockId) return true;
                }
            }
        }
        return false;
    }

    /** True when the player's box overlaps any collision box (contracted slightly to ignore touching). */
    public boolean isInsideBlock(AABB entityBox) {
        return hasCollisions(entityBox.contract(0.0625, 0.0625, 0.0625));
    }
}
