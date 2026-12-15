package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Walking, sprinting or turning while an inventory screen is open. The 1.8 client releases all keys when a screen
 * opens and does not turn the camera, so after momentum has decayed the movement must match zero input.
 * The player's own inventory is tracked through the OPEN_INVENTORY client command the client sends on opening it.
 */
public final class InventoryMoveCheck extends Check implements PacketCheck, MoveCheck {

    private static final class State {
        boolean ownInventory;
        long ownOpened;
        int openTicks;
        final Buffer move = new Buffer();
        final Buffer look = new Buffer();
    }

    public InventoryMoveCheck() {
        super("InventoryMove", CheckCategory.INVENTORY, "Moving with an inventory open", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.CLIENT_COMMAND && "OPEN_INVENTORY_ACHIEVEMENT".equals(p.action)) {
            s.ownInventory = true;
            s.ownOpened = p.time;
        } else if (p.type == PacketType.CLOSE_WINDOW) {
            s.ownInventory = false;
            s.openTicks = 0;
        } else if (p.type == PacketType.ENTITY_ACTION && "START_SPRINTING".equals(p.action) && isOpen(d, s, p.time)
                && s.openTicks > 3) {
            flag(d, "started sprinting with inventory open");
        }
    }

    private static boolean isOpen(PlayerData d, State s, long now) {
        if (s.ownInventory && now - s.ownOpened > 100) return true;
        return d.openWindowId > 0 && now - d.windowChangeTime > d.ping() + 150;
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        long now = System.currentTimeMillis();
        if (!isOpen(d, s, now) || d.dead || d.insideVehicle) {
            s.openTicks = 0;
            return;
        }
        s.openTicks++;
        if (r.hasLook && s.openTicks > 5 && r.ticksSinceTeleport > 3 && (Math.abs(r.deltaYaw) > 0.5 || Math.abs(r.deltaPitch) > 0.5)) {
            if (s.look.add(1, 10) > optInt("rotation-buffer", 3)) {
                flag(d, "rotated with inventory open (" + Text.fmt(r.deltaYaw) + "/" + Text.fmt(r.deltaPitch) + ")");
            }
        } else {
            s.look.decay(0.1);
        }
        if (!r.isPredictable() || s.openTicks < optInt("momentum-ticks", 10) || r.inWater || r.inLava) return;
        boolean input = r.forward != 0 || r.strafe != 0;
        if (input && r.distH > opt("min-distance", 0.08) && r.ticksSinceVelocity > 20) {
            if (s.move.add(1, 10) > optInt("buffer", 3)) {
                flag(d, "moving with inventory open dist=" + Text.fmt3(r.distH) + " input=" + r.forward + "/" + r.strafe);
                setback(d);
            }
        } else {
            s.move.decay(0.2);
        }
    }
}
