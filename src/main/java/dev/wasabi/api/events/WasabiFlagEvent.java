package dev.wasabi.api.events;

import dev.wasabi.detection.Check;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Fired on the main thread before a flag is recorded. Cancelling drops the flag entirely (no VL, no alert). */
public final class WasabiFlagEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final Check check;
    private double vlAdded;
    private final String info;
    private boolean cancelled;

    public WasabiFlagEvent(Player player, Check check, double vlAdded, String info) {
        this.player = player;
        this.check = check;
        this.vlAdded = vlAdded;
        this.info = info;
    }

    public Player getPlayer() { return player; }
    public Check getCheck() { return check; }
    public double getVlAdded() { return vlAdded; }
    /** Changes how much violation level this flag adds (must be finite and >= 0). */
    public void setVlAdded(double vl) {
        if (Double.isNaN(vl) || Double.isInfinite(vl) || vl < 0) throw new IllegalArgumentException("invalid vl " + vl);
        this.vlAdded = vl;
    }
    public String getInfo() { return info; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean c) { cancelled = c; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
