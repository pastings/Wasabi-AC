package dev.wasabi.storage;

import java.util.UUID;

/** A persistent ban. Expired or lifted bans stay in storage as history (active = false). */
public final class BanRecord {

    private long id;
    private final UUID uuid;
    private final String name;
    private final String reason;
    private final String staff;
    private final long created;
    /** Absolute expiry time in ms, or -1 for permanent. */
    private final long expires;
    private final boolean automatic;
    private volatile boolean active;
    private volatile String removedBy;
    private volatile long removedAt;

    public BanRecord(long id, UUID uuid, String name, String reason, String staff, long created, long expires,
                     boolean automatic, boolean active, String removedBy, long removedAt) {
        this.id = id;
        this.uuid = uuid;
        this.name = name;
        this.reason = reason;
        this.staff = staff;
        this.created = created;
        this.expires = expires;
        this.automatic = automatic;
        this.active = active;
        this.removedBy = removedBy;
        this.removedAt = removedAt;
    }

    public boolean isPermanent() {
        return expires < 0;
    }

    public boolean isExpired(long now) {
        return expires >= 0 && now >= expires;
    }

    /** Active and not expired. */
    public boolean isEnforced(long now) {
        return active && !isExpired(now);
    }

    public long getDurationMs() {
        return expires < 0 ? -1L : expires - created;
    }

    public long getRemainingMs(long now) {
        return expires < 0 ? -1L : Math.max(0, expires - now);
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public UUID getUuid() {
        return uuid;
    }

    public String getName() {
        return name;
    }

    public String getReason() {
        return reason;
    }

    public String getStaff() {
        return staff;
    }

    public long getCreated() {
        return created;
    }

    public long getExpires() {
        return expires;
    }

    public boolean isAutomatic() {
        return automatic;
    }

    public boolean isActive() {
        return active;
    }

    public void lift(String by, long at) {
        this.active = false;
        this.removedBy = by;
        this.removedAt = at;
    }

    public String getRemovedBy() {
        return removedBy;
    }

    public long getRemovedAt() {
        return removedAt;
    }
}
