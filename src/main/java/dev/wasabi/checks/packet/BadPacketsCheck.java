package dev.wasabi.checks.packet;

import dev.wasabi.packet.PacketType;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/**
 * Packet sequences the 1.8 client never produces: re-selecting the held slot, repeated sprint / sneak state
 * changes, rotation packets without a rotation change, invalid client commands and settings, and position packets
 * without movement: the client only sends its position when it moved more than 0.03 blocks or every 20th tick, so
 * a position that barely changed sooner than that comes from a packet-spamming module (blink, disablers, fast-use
 * and regen exploits that multiply movement packets).
 */
public final class BadPacketsCheck extends Check implements PacketCheck {

    private static final class State {
        final Buffer slot = new Buffer();
        final Buffer action = new Buffer();
        final Buffer look = new Buffer();
        final Buffer position = new Buffer();
        final Buffer order = new Buffer();
        int ticksSincePosition;
        /** Sprint (1) / sneak (2) updates sent since the last movement packet, and when the last one arrived. */
        int pendingActions;
        long actionTime;
    }

    public BadPacketsCheck() {
        super("BadPackets", CheckCategory.PACKET, "Packets the vanilla client never sends", true);
        type('A', "Position", "Position packet without moving (position spam)");
        type('B', "Slot", "Selecting a hotbar slot that does not exist");
        type('C', "SlotRepeat", "Re-selecting the slot already held");
        type('D', "Action", "Repeating a sprint or sneak state already sent");
        type('E', "Rotation", "Rotation packet without a rotation change");
        type('F', "Command", "Invalid client command");
        type('G', "Settings", "Invalid client settings");
        type('H', "Order", "Sending packets after the sprint/sneak update, which the 1.8 client sends last");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    private void checkPosition(PlayerData d, WrappedPacket p, State s) {
        if (!p.hasPos) {
            if (s.ticksSincePosition < 1000) s.ticksSincePosition++;
            return;
        }
        int since = s.ticksSincePosition;
        s.ticksSincePosition = 0;
        if (!d.positionInitialized || d.teleports.hasPending() || d.ticksSinceTeleport <= 3 || d.insideVehicle
                || p.time - d.vehicleChange < 2000 || d.ticksSinceRespawn < 20 || d.ticksSinceJoin < 60) return;
        double dx = p.x - d.x, dy = p.y - d.y, dz = p.z - d.z;
        double distSq = dx * dx + dy * dy + dz * dz;
        // vanilla: send when distSq > 9.0E-4 or 20 ticks passed (since counts the ticks without a position)
        if (distSq <= 9.0E-4 && since < 19) {
            if (s.position.add(1, 10) > optInt("position-buffer", 3)) {
                flag(d, 'A', 0.5, "position packet without movement (" + Text.fmt3(Math.sqrt(distSq)) + " blocks, " + since + " ticks after the last)");
            }
        } else {
            s.position.decay(0.1);
        }
    }

    /**
     * Order (H): {@code EntityPlayerSP.onUpdateWalkingPlayer} sends the sprint and sneak updates and then, without
     * anything in between, the movement packet; all input (attacks, swings, placements, slot changes, clicks) is
     * handled earlier in the tick. A gameplay packet between a sprint/sneak update and the next movement packet, or
     * the same update twice, comes from a module that sends its own packets around an attack (sprint reset,
     * SuperKnockback, sneak-based NoSlow / disablers). Keep-alives and transactions are answered from other places
     * and are ignored. Only 1.8 clients follow this order (ViaVersion 1.9+ clients are skipped).
     */
    private void checkOrder(PlayerData d, WrappedPacket p, State s) {
        if (p.type == PacketType.FLYING) {
            if (s.pendingActions != 0) s.order.decay(0.02);
            s.pendingActions = 0;
            return;
        }
        if (d.gameMode == 3 || d.insideVehicle || p.time - d.vehicleChange < 2000 || !d.legacyClient() || d.ticksSinceJoin < 40
                || d.ticksSinceRespawn < 20 || d.dead) {
            s.pendingActions = 0;
            return;
        }
        int kind = 0;
        if (p.type == PacketType.ENTITY_ACTION) {
            if ("START_SPRINTING".equals(p.action) || "STOP_SPRINTING".equals(p.action)) kind = 1;
            else if ("START_SNEAKING".equals(p.action) || "STOP_SNEAKING".equals(p.action)) kind = 2;
        }
        String broke = null;
        boolean window = s.pendingActions != 0 && p.time - s.actionTime <= opt("order-window-ms", 10);
        if (kind == 2 && (s.pendingActions & 2) != 0 && window) {
            broke = "sneak toggled twice in one tick"; // sprint twice is Sprint (D)
        } else if (kind == 0 && window) {
            switch (p.type) {
                case USE_ENTITY: case ARM_ANIMATION: case BLOCK_DIG: case BLOCK_PLACE: case HELD_ITEM_SLOT:
                case WINDOW_CLICK: case CLOSE_WINDOW: case ABILITIES: case ENTITY_ACTION:
                    broke = p.type.name().toLowerCase(java.util.Locale.ROOT) + (p.action != null ? " " + p.action : "")
                            + " after the " + ((s.pendingActions & 1) != 0 ? "sprint" : "sneak") + " update";
                    break;
                default:
                    break;
            }
        }
        if (broke != null) {
            if (s.order.add(1, 20) > optInt("order-buffer", 2)) flag(d, 'H', broke);
        }
        if (kind != 0) {
            s.pendingActions |= kind;
            s.actionTime = p.time;
        }
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        checkOrder(d, p, s);
        switch (p.type) {
            case HELD_ITEM_SLOT:
                if (p.slot < 0 || p.slot > 8) {
                    flag(d, 'B', "invalid held slot " + p.slot);
                    p.cancelled = true; // the server would index out of the hotbar
                } else if (p.slot == d.heldSlot && d.ticksSinceJoin > 40) {
                    if (s.slot.add(1, 5) > 2) flag(d, 'C', 0.5, "re-selected the same slot " + p.slot);
                } else {
                    s.slot.decay(0.1);
                }
                break;
            case ENTITY_ACTION:
                String a = p.action;
                boolean dup = ("START_SPRINTING".equals(a) && d.sprinting) || ("STOP_SPRINTING".equals(a) && !d.sprinting)
                        || ("START_SNEAKING".equals(a) && d.sneaking) || ("STOP_SNEAKING".equals(a) && !d.sneaking);
                if (dup && d.ticksSinceRespawn > 20 && d.ticksSinceJoin > 40) {
                    if (s.action.add(1, 6) > 2) flag(d, 'D', 0.5, "repeated " + a);
                } else {
                    s.action.decay(0.05);
                }
                break;
            case FLYING:
                checkPosition(d, p, s);
                if (p.hasLook && p.yaw == d.yaw && p.pitch == d.pitch && !d.teleports.hasPending() && d.ticksSinceTeleport > 2
                        && !d.insideVehicle && p.time - d.vehicleChange > 2000 && d.ticksSinceRespawn > 20 && d.positionInitialized) {
                    if (s.look.add(1, 6) > 2) flag(d, 'E', 0.5, "rotation packet without rotation change");
                } else if (p.hasLook) {
                    s.look.decay(0.05);
                }
                break;
            case CLIENT_COMMAND:
                if ("INVALID".equals(p.action)) {
                    flag(d, 'F', "invalid client command");
                    p.cancelled = true;
                }
                break;
            case SETTINGS:
                if (p.viewDistance < 0 || p.viewDistance > 64) flag(d, 'G', "invalid view distance " + p.viewDistance);
                break;
            default:
                break;
        }
    }
}
