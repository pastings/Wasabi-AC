package dev.wasabi.api.events;

import dev.wasabi.detection.Check;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Fired on the main thread before an automatic punishment step runs. */
public final class WasabiPunishEvent extends Event implements Cancellable {
    public enum Type { KICK, BAN, COMMAND }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final Check check;
    private final Type type;
    private final double vl;
    private final boolean automatic;
    private boolean cancelled;

    public WasabiPunishEvent(Player player, Check check, Type type, double vl, boolean automatic) {
        this.player = player;
        this.check = check;
        this.type = type;
        this.vl = vl;
        this.automatic = automatic;
    }

    public Player getPlayer() { return player; }
    /** The check that triggered the punishment, or null for staff-issued ones. */
    public Check getCheck() { return check; }
    public Type getType() { return type; }
    public double getVl() { return vl; }
    public boolean isAutomatic() { return automatic; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean c) { cancelled = c; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
