package dev.wasabi.api.events;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Fired on the main thread when a player is frozen (cancellable) or thawed (cancel ignored). */
public final class WasabiFreezeEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String staff;
    private final boolean freezing;
    private boolean cancelled;

    public WasabiFreezeEvent(Player player, String staff, boolean freezing) {
        this.player = player;
        this.staff = staff;
        this.freezing = freezing;
    }

    public Player getPlayer() { return player; }
    public String getStaff() { return staff; }
    public boolean isFreezing() { return freezing; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean c) { cancelled = c; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
