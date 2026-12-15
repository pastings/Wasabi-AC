package dev.wasabi.api.events;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** Fired on the main thread before a ban is stored. Reason and duration may be changed. */
public final class WasabiBanEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID uuid;
    private final String name;
    private String reason;
    private long durationMs;
    private final String staff;
    private final boolean automatic;
    private boolean cancelled;

    public WasabiBanEvent(UUID uuid, String name, String reason, long durationMs, String staff, boolean automatic) {
        this.uuid = uuid;
        this.name = name;
        this.reason = reason;
        this.durationMs = durationMs;
        this.staff = staff;
        this.automatic = automatic;
    }

    public UUID getUuid() { return uuid; }
    public String getName() { return name; }
    public String getReason() { return reason; }
    public void setReason(String reason) { if (reason != null) this.reason = reason; }
    /** -1 for permanent. */
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) {
        if (durationMs != -1 && durationMs <= 0) throw new IllegalArgumentException("duration must be -1 or positive");
        this.durationMs = durationMs;
    }
    public String getStaff() { return staff; }
    public boolean isAutomatic() { return automatic; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean c) { cancelled = c; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
