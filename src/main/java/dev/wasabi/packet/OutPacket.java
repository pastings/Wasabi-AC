package dev.wasabi.packet;

/** Parsed view of an outbound packet (reused per player). */
public final class OutPacket {
    public PacketType type;
    public long time;
    public int entityId;
    public double vx, vy, vz;
    public double x, y, z;
    public float yaw, pitch;
    public boolean relX, relY, relZ;
    public int intValue;
    public int windowId;
    public short actionNumber;
    public int blockX, blockY, blockZ;
}
