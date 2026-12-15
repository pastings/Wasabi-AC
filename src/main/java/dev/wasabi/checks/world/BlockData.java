package dev.wasabi.checks.world;

/**
 * 1.8.9 block hardness and tool data by block id, used to compute vanilla mining speed
 * (Block#getPlayerRelativeBlockHardness). Unknown ids return {@code Float.NaN} so callers skip them.
 */
final class BlockData {

    private static final float[] HARDNESS = new float[256];
    private static final byte[] TOOL = new byte[256]; // 0 none, 1 pickaxe, 2 axe, 3 shovel
    private static final byte[] HARVEST = new byte[256]; // required pickaxe tier + 1 (0 = any tool)
    private static final boolean[] KNOWN = new boolean[256];

    static final int PICKAXE = 1, AXE = 2, SHOVEL = 3;

    private static void set(float hardness, int tool, int harvest, int... ids) {
        for (int id : ids) {
            HARDNESS[id] = hardness;
            TOOL[id] = (byte) tool;
            HARVEST[id] = (byte) harvest;
            KNOWN[id] = true;
        }
    }

    static {
        set(0, 0, 0, 0, 6, 31, 32, 37, 38, 39, 40, 46, 50, 51, 55, 59, 75, 76, 83, 93, 94, 104, 105, 111, 115, 131, 132,
                140, 141, 142, 149, 150, 165, 175);
        set(-1, 0, 0, 7, 8, 9, 10, 11, 36, 90, 119, 120, 137, 166);
        // pickaxe, needs any pickaxe
        set(1.5F, PICKAXE, 1, 1, 98, 109, 168);
        set(2, PICKAXE, 1, 4, 43, 44, 45, 48, 67, 108, 112, 113, 114, 139, 181, 182);
        set(3, PICKAXE, 1, 16, 121, 153);
        set(3, PICKAXE, 2, 15, 21, 22);
        set(3, PICKAXE, 3, 14, 56, 73, 74, 129);
        set(5, PICKAXE, 3, 41, 57, 133);
        set(5, PICKAXE, 2, 42);
        set(50, PICKAXE, 4, 49);
        set(3.5F, PICKAXE, 1, 23, 61, 62, 158);
        set(0.8F, PICKAXE, 1, 24, 128, 155, 156, 179, 180);
        set(0.4F, PICKAXE, 1, 87);
        set(5, PICKAXE, 1, 52, 71, 101, 116, 145, 152, 167, 173);
        set(0.5F, PICKAXE, 1, 70, 117, 147, 148);
        set(2, PICKAXE, 1, 118);
        set(3, PICKAXE, 1, 154);
        set(22.5F, PICKAXE, 1, 130);
        set(1.25F, PICKAXE, 1, 159, 172);
        set(0.7F, PICKAXE, 0, 27, 28, 66, 157);
        set(0.5F, PICKAXE, 0, 79, 174);
        set(2, AXE, 0, 5, 17, 53, 85, 107, 125, 126, 134, 135, 136, 162, 163, 164, 183, 184, 185, 186, 187, 188, 189, 190, 191, 192);
        set(1.5F, AXE, 0, 47);
        set(2.5F, AXE, 0, 54, 58, 146);
        set(3, AXE, 0, 64, 96, 193, 194, 195, 196, 197);
        set(1, AXE, 0, 63, 68, 86, 91, 103, 176, 177);
        set(0.8F, AXE, 0, 25);
        set(2, AXE, 0, 84);
        set(0.4F, AXE, 0, 65);
        set(0.2F, AXE, 0, 99, 100, 106, 127, 151, 178);
        set(0.6F, SHOVEL, 0, 2, 13, 60, 82, 110);
        set(0.5F, SHOVEL, 0, 3, 12, 88);
        set(0.1F, SHOVEL, 5, 78); // snow layer: needs a shovel to drop, any tier
        set(0.2F, SHOVEL, 5, 80);
        set(0.2F, 0, 0, 18, 161, 26);
        set(0.6F, 0, 0, 19);
        set(0.3F, 0, 0, 20, 89, 95, 102, 123, 124, 160, 169);
        set(0.8F, 0, 0, 35);
        set(0.5F, 0, 0, 29, 33, 34, 69, 77, 92, 143, 170);
        set(4, 0, 0, 30);
        set(0.4F, 0, 0, 81);
        set(0.75F, 0, 0, 97);
        set(1, 0, 0, 144);
        set(3, 0, 0, 122, 138);
        set(0.1F, 0, 0, 171);
    }

    private BlockData() {
    }

    static boolean isKnown(int id) {
        return id >= 0 && id < 256 && KNOWN[id];
    }

    static float hardness(int id) {
        return isKnown(id) ? HARDNESS[id] : Float.NaN;
    }

    /** Tool category of an item id: 1 pickaxe, 2 axe, 3 shovel, 4 sword, 5 shears, 0 other. */
    static int toolType(int item) {
        switch (item) {
            case 270: case 274: case 257: case 278: case 285: return PICKAXE;
            case 271: case 275: case 258: case 279: case 286: return AXE;
            case 269: case 273: case 256: case 277: case 284: return SHOVEL;
            case 268: case 272: case 267: case 276: case 283: return 4;
            case 359: return 5;
            default: return 0;
        }
    }

    /** Tool material tier: 0 wood/gold, 1 stone, 2 iron, 3 diamond, -1 not a tiered tool. */
    static int tier(int item) {
        switch (item) {
            case 270: case 271: case 269: case 268: case 285: case 286: case 284: case 283: return 0;
            case 274: case 275: case 273: case 272: return 1;
            case 257: case 258: case 256: case 267: return 2;
            case 278: case 279: case 277: case 276: return 3;
            default: return -1;
        }
    }

    static float toolEfficiency(int item) {
        switch (item) {
            case 285: case 286: case 284: return 12;
            default:
                switch (tier(item)) {
                    case 0: return 2;
                    case 1: return 4;
                    case 2: return 6;
                    case 3: return 8;
                    default: return 1;
                }
        }
    }

    /** Dig speed multiplier of the held item for a block (ItemTool#getStrVsBlock, sword, shears). */
    static float strVsBlock(int item, int block) {
        int type = toolType(item);
        if (type == 4) {
            if (block == 30) return 15;
            if (block == 18 || block == 161 || block == 106 || block == 86 || block == 91 || block == 103
                    || block == 31 || block == 32 || block == 175 || block == 127) return 1.5F;
            return 1;
        }
        if (type == 5) {
            if (block == 30 || block == 18 || block == 161) return 15;
            if (block == 35) return 5;
            return 1;
        }
        if (type == 0 || type > 3) return 1;
        return TOOL[block] == type ? toolEfficiency(item) : 1;
    }

    static boolean canHarvest(int item, int block) {
        int h = HARVEST[block];
        if (h == 0) return block != 30 || toolType(item) == 4 || toolType(item) == 5;
        if (h == 5) return toolType(item) == SHOVEL;
        if (toolType(item) != PICKAXE) return false;
        int tier = tier(item); // gold pickaxe is tier 0
        return tier + 1 >= h;
    }

    /**
     * Damage per tick (getPlayerRelativeBlockHardness) for vanilla 1.8.9.
     * @return NaN when the block is unknown or unbreakable
     */
    static double damagePerTick(int block, int item, int efficiency, int hasteAmp, int fatigueAmp,
                                boolean eyesInWater, boolean aquaAffinity, boolean onGround) {
        float hardness = hardness(block);
        if (Float.isNaN(hardness) || hardness < 0) return Double.NaN;
        if (hardness == 0) return Double.POSITIVE_INFINITY;
        float f = strVsBlock(item, block);
        if (f > 1.0F && efficiency > 0) f += efficiency * efficiency + 1;
        if (hasteAmp >= 0) f *= 1.0F + (hasteAmp + 1) * 0.2F;
        if (fatigueAmp >= 0) {
            switch (fatigueAmp) {
                case 0: f *= 0.3F; break;
                case 1: f *= 0.09F; break;
                case 2: f *= 0.0027F; break;
                default: f *= 8.1E-4F; break;
            }
        }
        if (eyesInWater && !aquaAffinity) f /= 5.0F;
        if (!onGround) f /= 5.0F;
        return canHarvest(item, block) ? f / hardness / 30.0F : f / hardness / 100.0F;
    }
}
