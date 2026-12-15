package dev.wasabi.api.events;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/** Fired on the main thread after a ban was lifted. */
public final class WasabiUnbanEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID uuid;
    private final String name;
    private final String staff;

    public WasabiUnbanEvent(UUID uuid, String name, String staff) {
        this.uuid = uuid;
        this.name = name;
        this.staff = staff;
    }

    public UUID getUuid() { return uuid; }
    public String getName() { return name; }
    public String getStaff() { return staff; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
