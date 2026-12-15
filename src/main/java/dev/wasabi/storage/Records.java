package dev.wasabi.storage;

import java.util.UUID;

/** Small immutable value records persisted by {@link Storage}. */
public final class Records {

    private Records() {
    }

    /** A single detection flag. */
    public static final class FlagRecord {
        public final UUID uuid;
        public final String name;
        public final String check;
        public final double vl;
        public final String info;
        public final int ping;
        public final double tps;
        public final String world;
        public final double x, y, z;
        public final long time;

        public FlagRecord(UUID uuid, String name, String check, double vl, String info, int ping, double tps,
                          String world, double x, double y, double z, long time) {
            this.uuid = uuid;
            this.name = name;
            this.check = check;
            this.vl = vl;
            this.info = info;
            this.ping = ping;
            this.tps = tps;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.time = time;
        }
    }

    /** Any punishment (kick, ban, warn, unban, freeze...) */
    public static final class PunishmentRecord {
        public final UUID uuid;
        public final String name;
        public final String type;
        public final String reason;
        public final String staff;
        public final boolean automatic;
        public final long time;

        public PunishmentRecord(UUID uuid, String name, String type, String reason, String staff, boolean automatic, long time) {
            this.uuid = uuid;
            this.name = name;
            this.type = type;
            this.reason = reason;
            this.staff = staff;
            this.automatic = automatic;
            this.time = time;
        }
    }

    /** A staff moderation action (for attribution / audit). */
    public static final class StaffActionRecord {
        public final String staff;
        public final String action;
        public final String target;
        public final String details;
        public final long time;

        public StaffActionRecord(String staff, String action, String target, String details, long time) {
            this.staff = staff;
            this.action = action;
            this.target = target;
            this.details = details;
            this.time = time;
        }
    }

    /** Long-term per-player baseline used by the optional trust system and staff preferences. */
    public static final class PlayerProfile {
        public final UUID uuid;
        public volatile String name;
        public volatile long firstSeen;
        public volatile long lastSeen;
        public volatile long playtimeMs;
        public volatile int sessions;
        public volatile int cleanSessions;
        public volatile long totalFlags;
        public volatile boolean alerts = true;
        public volatile boolean verbose = false;

        public PlayerProfile(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
            this.firstSeen = System.currentTimeMillis();
            this.lastSeen = firstSeen;
        }
    }
}
