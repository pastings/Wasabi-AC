package dev.wasabi.packet;

/**
 * Parsed view of an inbound packet. One instance is reused per player (packets of one player are always handled
 * sequentially on that player's Netty event loop), which keeps per-packet allocation at zero.
 * Only the fields relevant to {@link #type} are meaningful.
 */
public final class WrappedPacket {

    public PacketType type = PacketType.UNKNOWN;
    public long time;
    /** Set by checks to drop the packet before it reaches the server. */
    public boolean cancelled;
    /** Raw NMS packet object (do not retain). */
    public Object raw;

    public double x, y, z;
    public float yaw, pitch;
    public boolean onGround, hasPos, hasLook;

    // USE_ENTITY / ENTITY_ACTION
    public int entityId;
    /** ATTACK, INTERACT, INTERACT_AT for USE_ENTITY; START_SNEAKING ... for ENTITY_ACTION; enum names for others. */
    public String action;
    public boolean hasHitVec;
    public double hitX, hitY, hitZ;
    public int actionData;

    // BLOCK_DIG / BLOCK_PLACE / UPDATE_SIGN / TAB_COMPLETE
    public boolean hasBlock;
    public int blockX, blockY, blockZ;
    /** BLOCK_DIG: EnumDirection ordinal; BLOCK_PLACE: face 0-5 or 255 (use item). */
    public int face;
    public float cursorX, cursorY, cursorZ;

    // item carried by BLOCK_PLACE / WINDOW_CLICK / CREATIVE_SLOT
    public boolean hasItem;
    public int itemId;
    public int itemData;
    public int itemAmount;
    /** Node/size complexity of the item's NBT (0 if none, Integer.MAX_VALUE if over budget). */
    public int nbtComplexity;

    // KEEP_ALIVE / TRANSACTION / HELD_ITEM_SLOT / WINDOW_CLICK / CLOSE_WINDOW / CREATIVE_SLOT / ENCHANT_ITEM
    public int intValue;
    public int windowId;
    public short actionNumber;
    public boolean accepted;
    public int slot;
    public int button;
    public int mode;

    // CUSTOM_PAYLOAD / CHAT / SETTINGS / TAB_COMPLETE / RESOURCE_PACK_STATUS
    public String text;
    public int payloadSize;
    public String brand;
    public int viewDistance;
    public int skinParts;
    public int signLines;
    public int maxSignLineLength;

    public boolean abilityFlying, abilityCanFly, abilityInvulnerable, abilityInstabuild;
    public float flySpeed, walkSpeed;

    public float strafe, forward;
    public boolean jump, unmount;

    public void reset(PacketType t, Object raw, long now) {
        this.type = t;
        this.raw = raw;
        this.time = now;
        this.cancelled = false;
        this.hasPos = false;
        this.hasLook = false;
        this.hasHitVec = false;
        this.hasBlock = false;
        this.hasItem = false;
        this.itemId = 0;
        this.itemData = 0;
        this.itemAmount = 0;
        this.nbtComplexity = 0;
        this.action = null;
        this.text = null;
        this.brand = null;
        this.payloadSize = 0;
        this.signLines = 0;
        this.maxSignLineLength = 0;
        this.face = 0;
    }

    public boolean isAttack() {
        return type == PacketType.USE_ENTITY && "ATTACK".equals(action);
    }

    public boolean isUseItem() {
        return type == PacketType.BLOCK_PLACE && face == 255;
    }
}
