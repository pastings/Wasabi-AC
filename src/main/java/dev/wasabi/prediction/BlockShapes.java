package dev.wasabi.prediction;

import java.util.List;

/**
 * Minecraft 1.8.9 block collision shapes and physical properties, keyed by legacy block id / data.
 * <p>
 * Shapes follow the 1.8 {@code getCollisionBoundingBox / addCollisionBoxesToList} implementations, including
 * neighbour-dependent shapes (fences, walls, panes, chests, doors). Shapes Wasabi cannot reproduce exactly
 * (stair corners, piston heads, moving blocks, cocoa) are reported as uncertain, so the prediction engine relaxes
 * instead of risking a false flag.
 */
public final class BlockShapes {

    private static final byte FULL = 0, NONE = 1, SPECIAL = 2, UNCERTAIN = 3;
    private static final byte[] TYPE = new byte[4096];
    private static final boolean[] OPAQUE = new boolean[4096];

    static {
        int[] none = {0, 6, 8, 9, 10, 11, 27, 28, 30, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 63, 66, 68, 69, 70, 72, 75, 76,
                77, 83, 90, 104, 105, 106, 115, 119, 131, 132, 141, 142, 143, 147, 148, 157, 175, 176, 177};
        for (int id : none) TYPE[id] = NONE;
        int[] special = {26, 29, 33, 44, 126, 182, 53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180,
                54, 146, 130, 64, 71, 193, 194, 195, 196, 197, 65, 78, 81, 85, 113, 188, 189, 190, 191, 192,
                107, 183, 184, 185, 186, 187, 88, 92, 93, 94, 149, 150, 96, 167, 101, 102, 160, 111, 116, 117, 118,
                120, 122, 139, 140, 144, 145, 151, 178, 154, 171};
        for (int id : special) TYPE[id] = SPECIAL;
        TYPE[34] = UNCERTAIN; // piston head
        TYPE[36] = UNCERTAIN; // moving piston block
        TYPE[127] = UNCERTAIN; // cocoa
        int[] opaque = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45, 46, 47, 48,
                49, 56, 57, 58, 61, 62, 73, 74, 80, 82, 84, 86, 87, 91, 97, 98, 99, 100, 103, 110, 112, 121, 123, 124,
                125, 129, 133, 137, 152, 153, 155, 158, 159, 162, 168, 170, 172, 173, 179, 181};
        for (int id : opaque) OPAQUE[id] = true;
    }

    private BlockShapes() {
    }

    public static boolean isWater(int id) {
        return id == 8 || id == 9;
    }

    public static boolean isLava(int id) {
        return id == 10 || id == 11;
    }

    public static boolean isLiquid(int id) {
        return id >= 8 && id <= 11;
    }

    public static boolean isClimbable(int id) {
        return id == 65 || id == 106;
    }

    public static boolean isOpaqueCube(int id) {
        return id >= 0 && id < OPAQUE.length && OPAQUE[id];
    }

    public static boolean hasNoCollision(int id) {
        return id >= 0 && id < TYPE.length && TYPE[id] == NONE;
    }

    public static boolean isStairs(int id) {
        return id == 53 || id == 67 || id == 108 || id == 109 || id == 114 || id == 128 || id == 134 || id == 135
                || id == 136 || id == 156 || id == 163 || id == 164 || id == 180;
    }

    public static boolean isFence(int id) {
        return id == 85 || id == 113 || (id >= 188 && id <= 192);
    }

    public static boolean isFenceGate(int id) {
        return id == 107 || (id >= 183 && id <= 187);
    }

    public static boolean isPane(int id) {
        return id == 101 || id == 102 || id == 160;
    }

    /** Block slipperiness used for ground friction (1.8 values). */
    public static float slipperiness(int id) {
        switch (id) {
            case 79:
            case 174:
                return 0.98F;
            case 165:
                return 0.8F;
            default:
                return 0.6F;
        }
    }

    /**
     * Adds the collision boxes of the block at (x,y,z), in world coordinates, that intersect {@code area}.
     *
     * @return false if the shape could not be determined exactly (caller should treat the area as uncertain)
     */
    public static boolean addBoxes(WorldTracker.WorldView w, int x, int y, int z, int id, int data, AABB area, List<AABB> out) {
        if (id <= 0) return id == 0;
        byte type = id < TYPE.length ? TYPE[id] : FULL;
        switch (type) {
            case NONE:
                return true;
            case FULL:
                add(out, area, x, y, z, 0, 0, 0, 1, 1, 1);
                return true;
            case UNCERTAIN:
                add(out, area, x, y, z, 0, 0, 0, 1, 1, 1);
                return false;
            default:
                return special(w, x, y, z, id, data, area, out);
        }
    }

    private static void add(List<AABB> out, AABB area, int x, int y, int z, double a, double b, double c, double d, double e, double f) {
        AABB box = new AABB(x + a, y + b, z + c, x + d, y + e, z + f);
        if (area == null || box.intersects(area) || (box.maxY == box.minY && area.maxY > box.minY && area.minY <= box.maxY
                && area.maxX > box.minX && area.minX < box.maxX && area.maxZ > box.minZ && area.minZ < box.maxZ)) {
            out.add(box);
        }
    }

    private static boolean special(WorldTracker.WorldView w, int x, int y, int z, int id, int data, AABB area, List<AABB> out) {
        final double f = 0.1875;
        switch (id) {
            case 26: // bed
                add(out, area, x, y, z, 0, 0, 0, 1, 0.5625, 1);
                return true;
            case 29:
            case 33: { // piston base
                if ((data & 8) == 0) {
                    add(out, area, x, y, z, 0, 0, 0, 1, 1, 1);
                    return true;
                }
                switch (data & 7) {
                    case 0: add(out, area, x, y, z, 0, 0.25, 0, 1, 1, 1); break;
                    case 1: add(out, area, x, y, z, 0, 0, 0, 1, 0.75, 1); break;
                    case 2: add(out, area, x, y, z, 0, 0, 0.25, 1, 1, 1); break;
                    case 3: add(out, area, x, y, z, 0, 0, 0, 1, 1, 0.75); break;
                    case 4: add(out, area, x, y, z, 0.25, 0, 0, 1, 1, 1); break;
                    case 5: add(out, area, x, y, z, 0, 0, 0, 0.75, 1, 1); break;
                    default: add(out, area, x, y, z, 0, 0, 0, 1, 1, 1); return false;
                }
                return true;
            }
            case 44:
            case 126:
            case 182: // slabs
                if ((data & 8) != 0) add(out, area, x, y, z, 0, 0.5, 0, 1, 1, 1);
                else add(out, area, x, y, z, 0, 0, 0, 1, 0.5, 1);
                return true;
            case 54:
            case 146: { // chests connect to the same chest type
                double a = 0.0625, c = 0.0625, d = 0.9375, ff = 0.9375;
                if (w.getId(x, y, z - 1) == id) c = 0;
                if (w.getId(x, y, z + 1) == id) ff = 1;
                if (w.getId(x - 1, y, z) == id) a = 0;
                if (w.getId(x + 1, y, z) == id) d = 1;
                add(out, area, x, y, z, a, 0, c, d, 0.875, ff);
                return true;
            }
            case 130: // ender chest
                add(out, area, x, y, z, 0.0625, 0, 0.0625, 0.9375, 0.875, 0.9375);
                return true;
            case 64:
            case 71:
            case 193:
            case 194:
            case 195:
            case 196:
            case 197:
                return door(w, x, y, z, id, data, area, out);
            case 65: // ladder
                switch (data) {
                    case 3: add(out, area, x, y, z, 0, 0, 0, 1, 1, 0.125); break;
                    case 4: add(out, area, x, y, z, 0.875, 0, 0, 1, 1, 1); break;
                    case 5: add(out, area, x, y, z, 0, 0, 0, 0.125, 1, 1); break;
                    default: add(out, area, x, y, z, 0, 0, 0.875, 1, 1, 1); break;
                }
                return true;
            case 78: // snow layer: height = (layers - 1) / 8
                add(out, area, x, y, z, 0, 0, 0, 1, (data & 7) * 0.125, 1);
                return true;
            case 81: // cactus
                add(out, area, x, y, z, 0.0625, 0, 0.0625, 0.9375, 0.9375, 0.9375);
                return true;
            case 85:
            case 113:
            case 188:
            case 189:
            case 190:
            case 191:
            case 192:
                fence(w, x, y, z, id, area, out);
                return true;
            case 107:
            case 183:
            case 184:
            case 185:
            case 186:
            case 187: { // fence gate
                if ((data & 4) != 0) return true; // open
                int facing = data & 3; // 0 S, 1 W, 2 N, 3 E
                if (facing == 0 || facing == 2) add(out, area, x, y, z, 0, 0, 0.375, 1, 1.5, 0.625);
                else add(out, area, x, y, z, 0.375, 0, 0, 0.625, 1.5, 1);
                return true;
            }
            case 88: // soul sand
                add(out, area, x, y, z, 0, 0, 0, 1, 0.875, 1);
                return true;
            case 92: { // cake
                double minX = (1 + (data & 7) * 2) / 16.0;
                add(out, area, x, y, z, minX, 0, 0.0625, 0.9375, 0.5, 0.9375);
                return true;
            }
            case 93:
            case 94:
            case 149:
            case 150: // repeaters / comparators
                add(out, area, x, y, z, 0, 0, 0, 1, 0.125, 1);
                return true;
            case 96:
            case 167: { // trapdoors
                boolean open = (data & 4) != 0;
                if (!open) {
                    if ((data & 8) != 0) add(out, area, x, y, z, 0, 1 - f, 0, 1, 1, 1);
                    else add(out, area, x, y, z, 0, 0, 0, 1, f, 1);
                } else {
                    switch (data & 3) {
                        case 0: add(out, area, x, y, z, 0, 0, 1 - f, 1, 1, 1); break; // north
                        case 1: add(out, area, x, y, z, 0, 0, 0, 1, 1, f); break; // south
                        case 2: add(out, area, x, y, z, 1 - f, 0, 0, 1, 1, 1); break; // west
                        default: add(out, area, x, y, z, 0, 0, 0, f, 1, 1); break; // east
                    }
                }
                return true;
            }
            case 101:
            case 102:
            case 160:
                pane(w, x, y, z, id, area, out);
                return true;
            case 111: // lily pad
                add(out, area, x, y, z, 0, 0, 0, 1, 0.015625, 1);
                return true;
            case 116: // enchanting table
                add(out, area, x, y, z, 0, 0, 0, 1, 0.75, 1);
                return true;
            case 117: // brewing stand
                add(out, area, x, y, z, 0.4375, 0, 0.4375, 0.5625, 0.875, 0.5625);
                add(out, area, x, y, z, 0, 0, 0, 1, 0.125, 1);
                return true;
            case 118: // cauldron
                add(out, area, x, y, z, 0, 0, 0, 1, 0.3125, 1);
                walls(out, area, x, y, z);
                return true;
            case 154: // hopper
                add(out, area, x, y, z, 0, 0, 0, 1, 0.625, 1);
                walls(out, area, x, y, z);
                return true;
            case 120: // end portal frame
                add(out, area, x, y, z, 0, 0, 0, 1, 0.8125, 1);
                if ((data & 4) != 0) add(out, area, x, y, z, 0.3125, 0.8125, 0.3125, 0.6875, 1, 0.6875);
                return true;
            case 122: // dragon egg
                add(out, area, x, y, z, 0.0625, 0, 0.0625, 0.9375, 1, 0.9375);
                return true;
            case 139:
                wall(w, x, y, z, area, out);
                return true;
            case 140: // flower pot
                add(out, area, x, y, z, 0.3125, 0, 0.3125, 0.6875, 0.375, 0.6875);
                return true;
            case 144: // skull
                switch (data & 7) {
                    case 2: add(out, area, x, y, z, 0.25, 0.25, 0.5, 0.75, 0.75, 1); break;
                    case 3: add(out, area, x, y, z, 0.25, 0.25, 0, 0.75, 0.75, 0.5); break;
                    case 4: add(out, area, x, y, z, 0.5, 0.25, 0.25, 1, 0.75, 0.75); break;
                    case 5: add(out, area, x, y, z, 0, 0.25, 0.25, 0.5, 0.75, 0.75); break;
                    default: add(out, area, x, y, z, 0.25, 0, 0.25, 0.75, 0.5, 0.75); break;
                }
                return true;
            case 145: { // anvil
                int facing = data & 3; // 0 S, 1 W, 2 N, 3 E
                if (facing == 1 || facing == 3) add(out, area, x, y, z, 0, 0, 0.125, 1, 1, 0.875);
                else add(out, area, x, y, z, 0.125, 0, 0, 0.875, 1, 1);
                return true;
            }
            case 151:
            case 178: // daylight sensor
                add(out, area, x, y, z, 0, 0, 0, 1, 0.375, 1);
                return true;
            case 171: // carpet
                add(out, area, x, y, z, 0, 0, 0, 1, 0.0625, 1);
                return true;
            default:
                if (isStairs(id)) return stairs(w, x, y, z, id, data, area, out);
                add(out, area, x, y, z, 0, 0, 0, 1, 1, 1);
                return true;
        }
    }

    private static void walls(List<AABB> out, AABB area, int x, int y, int z) {
        double t = 0.125;
        add(out, area, x, y, z, 0, 0, 0, t, 1, 1);
        add(out, area, x, y, z, 0, 0, 0, 1, 1, t);
        add(out, area, x, y, z, 1 - t, 0, 0, 1, 1, 1);
        add(out, area, x, y, z, 0, 0, 1 - t, 1, 1, 1);
    }

    private static boolean stairs(WorldTracker.WorldView w, int x, int y, int z, int id, int data, AABB area, List<AABB> out) {
        boolean top = (data & 4) != 0;
        if (top) add(out, area, x, y, z, 0, 0.5, 0, 1, 1, 1);
        else add(out, area, x, y, z, 0, 0, 0, 1, 0.5, 1);
        double y0 = top ? 0 : 0.5, y1 = top ? 0.5 : 1;
        int facing = data & 3; // 0 E, 1 W, 2 S, 3 N
        switch (facing) {
            case 0: add(out, area, x, y, z, 0.5, y0, 0, 1, y1, 1); break;
            case 1: add(out, area, x, y, z, 0, y0, 0, 0.5, y1, 1); break;
            case 2: add(out, area, x, y, z, 0, y0, 0.5, 1, y1, 1); break;
            default: add(out, area, x, y, z, 0, y0, 0, 1, y1, 0.5); break;
        }
        // Corner shapes depend on neighbouring stairs; when one is present the exact shape is not reproduced.
        boolean xAxis = facing < 2;
        int[][] neighbours = xAxis ? new int[][]{{1, 0}, {-1, 0}} : new int[][]{{0, 1}, {0, -1}};
        for (int[] n : neighbours) {
            int nid = w.getId(x + n[0], y, z + n[1]);
            if (isStairs(nid)) {
                int nd = w.getData(x + n[0], y, z + n[1]);
                boolean nTop = (nd & 4) != 0;
                boolean nXAxis = (nd & 3) < 2;
                if (nTop == top && nXAxis != xAxis) return false;
            }
        }
        return true;
    }

    private static boolean fenceConnects(int self, int other) {
        if (other == 166) return false; // barrier
        if (isFence(other)) return (self == 113) == (other == 113); // nether brick vs wooden fences
        if (isFenceGate(other)) return true;
        return isOpaqueCube(other) && other != 86 && other != 91 && other != 103;
    }

    private static void fence(WorldTracker.WorldView w, int x, int y, int z, int id, AABB area, List<AABB> out) {
        boolean n = fenceConnects(id, w.getId(x, y, z - 1));
        boolean s = fenceConnects(id, w.getId(x, y, z + 1));
        boolean we = fenceConnects(id, w.getId(x - 1, y, z));
        boolean e = fenceConnects(id, w.getId(x + 1, y, z));
        double a = 0.375, b = 0.625;
        if (n || s) add(out, area, x, y, z, a, 0, n ? 0 : a, b, 1.5, s ? 1 : b);
        if (we || e || !(n || s)) add(out, area, x, y, z, we ? 0 : a, 0, a, e ? 1 : b, 1.5, b);
    }

    private static boolean wallConnects(int other) {
        if (other == 166) return false;
        if (other == 139 || isFenceGate(other)) return true;
        return isOpaqueCube(other) && other != 86 && other != 91 && other != 103;
    }

    private static void wall(WorldTracker.WorldView w, int x, int y, int z, AABB area, List<AABB> out) {
        boolean n = wallConnects(w.getId(x, y, z - 1));
        boolean s = wallConnects(w.getId(x, y, z + 1));
        boolean we = wallConnects(w.getId(x - 1, y, z));
        boolean e = wallConnects(w.getId(x + 1, y, z));
        double minX = 0.25, maxX = 0.75, minZ = 0.25, maxZ = 0.75;
        if (n) minZ = 0;
        if (s) maxZ = 1;
        if (we) minX = 0;
        if (e) maxX = 1;
        if (n && s && !we && !e) {
            minX = 0.3125;
            maxX = 0.6875;
        } else if (!n && !s && we && e) {
            minZ = 0.3125;
            maxZ = 0.6875;
        }
        add(out, area, x, y, z, minX, 0, minZ, maxX, 1.5, maxZ);
    }

    private static boolean paneConnects(int other) {
        return isOpaqueCube(other) || isPane(other) || other == 20 || other == 95;
    }

    private static void pane(WorldTracker.WorldView w, int x, int y, int z, int id, AABB area, List<AABB> out) {
        boolean n = paneConnects(w.getId(x, y, z - 1));
        boolean s = paneConnects(w.getId(x, y, z + 1));
        boolean we = paneConnects(w.getId(x - 1, y, z));
        boolean e = paneConnects(w.getId(x + 1, y, z));
        boolean any = n || s || we || e;
        if ((!we || !e) && any) {
            if (we) add(out, area, x, y, z, 0, 0, 0.4375, 0.5, 1, 0.5625);
            else if (e) add(out, area, x, y, z, 0.5, 0, 0.4375, 1, 1, 0.5625);
        } else {
            add(out, area, x, y, z, 0, 0, 0.4375, 1, 1, 0.5625);
        }
        if ((!n || !s) && any) {
            if (n) add(out, area, x, y, z, 0.4375, 0, 0, 0.5625, 1, 0.5);
            else if (s) add(out, area, x, y, z, 0.4375, 0, 0.5, 0.5625, 1, 1);
        } else {
            add(out, area, x, y, z, 0.4375, 0, 0, 0.5625, 1, 1);
        }
    }

    private static boolean door(WorldTracker.WorldView w, int x, int y, int z, int id, int data, AABB area, List<AABB> out) {
        boolean top = (data & 8) != 0;
        int lower = top ? w.getData(x, y - 1, z) : data;
        int upper = top ? data : w.getData(x, y + 1, z);
        int otherId = top ? w.getId(x, y - 1, z) : w.getId(x, y + 1, z);
        boolean hingeLeft = (upper & 1) != 0;
        boolean open = (lower & 4) != 0;
        // EnumFacing.getHorizontal(meta & 3).rotateYCCW(): 0 -> EAST, 1 -> SOUTH, 2 -> WEST, 3 -> NORTH
        int facing = lower & 3;
        double f = 0.1875;
        if (open) {
            switch (facing) {
                case 0: if (!hingeLeft) add(out, area, x, y, z, 0, 0, 0, 1, 1, f); else add(out, area, x, y, z, 0, 0, 1 - f, 1, 1, 1); break;
                case 1: if (!hingeLeft) add(out, area, x, y, z, 1 - f, 0, 0, 1, 1, 1); else add(out, area, x, y, z, 0, 0, 0, f, 1, 1); break;
                case 2: if (!hingeLeft) add(out, area, x, y, z, 0, 0, 1 - f, 1, 1, 1); else add(out, area, x, y, z, 0, 0, 0, 1, 1, f); break;
                default: if (!hingeLeft) add(out, area, x, y, z, 0, 0, 0, f, 1, 1); else add(out, area, x, y, z, 1 - f, 0, 0, 1, 1, 1); break;
            }
        } else {
            switch (facing) {
                case 0: add(out, area, x, y, z, 0, 0, 0, f, 1, 1); break;
                case 1: add(out, area, x, y, z, 0, 0, 0, 1, 1, f); break;
                case 2: add(out, area, x, y, z, 1 - f, 0, 0, 1, 1, 1); break;
                default: add(out, area, x, y, z, 0, 0, 1 - f, 1, 1, 1); break;
            }
        }
        return otherId == id; // a half door without its other half has an undefined shape
    }
}
