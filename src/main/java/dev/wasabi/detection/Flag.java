package dev.wasabi.detection;

import dev.wasabi.player.PlayerData;

/** An immutable flag produced by a check, queued for main-thread processing. */
public final class Flag {
    public final Check check;
    public final PlayerData data;
    public final double vlAdded;
    public final String info;
    public final long time;
    public final int ping;
    public final double tps;
    public final double x, y, z;
    public final String world;
    /** False when the server was lagging or the player's latency was unstable at flag time. */
    public final boolean reliable;
    public final String unreliableReason;

    public Flag(Check check, PlayerData data, double vlAdded, String info, long time, int ping, double tps,
                double x, double y, double z, String world, boolean reliable, String unreliableReason) {
        this.check = check;
        this.data = data;
        this.vlAdded = vlAdded;
        this.info = info;
        this.time = time;
        this.ping = ping;
        this.tps = tps;
        this.x = x;
        this.y = y;
        this.z = z;
        this.world = world;
        this.reliable = reliable;
        this.unreliableReason = unreliableReason;
    }
}
