package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Items;
import dev.wasabi.util.Text;

/**
 * Moving at full speed while blocking, eating, drinking or drawing a bow (the 1.8.9 client multiplies its input by
 * 0.2 while it uses an item). Families seen across public cheat clients:
 * <ul>
 *   <li>A Packet: "NCP / Hypixel / AAC" modes stop using the item before the movement packet and start again after it
 *   (or the other way round), every tick, so the server never sees the player slowed. The client only stops using an
 *   item in the "is using" branch of its input handling and only starts in the other branch, so a 1.8 client never
 *   sends both in one tick. (With an attack in between it is KillAura (G).)</li>
 *   <li>B Speed: "Vanilla" modes just drop the slow-down. While the server knows the item is in use, the movement
 *   only fits the simulation without the slow-down.</li>
 * </ul>
 */
public final class NoSlowCheck extends Check implements PacketCheck, MoveCheck {

    private static final class State {
        final Buffer packet = new Buffer();
        final Buffer speed = new Buffer();
        boolean used, released, attacked;
        long firstTime;
    }

    public NoSlowCheck() {
        super("NoSlow", CheckCategory.MOVEMENT, "Moving without the item-use slow-down", false);
        type('A', "Packet", "Stopping and starting to use an item in the same tick");
        type('B', "Speed", "Moving faster than the item-use slow-down allows");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        switch (p.type) {
            case FLYING:
                if (s.used && s.released && !s.attacked && d.legacyClient() && d.gameMode != 3 && !d.insideVehicle) {
                    if (s.packet.add(1, 20) > optInt("packet-buffer", 2)) {
                        flag(d, 'A', "stopped and started using an item in one tick");
                    }
                } else if (s.used || s.released) {
                    s.packet.decay(0.05);
                }
                s.used = s.released = s.attacked = false;
                break;
            case BLOCK_DIG:
                if ("RELEASE_USE_ITEM".equals(p.action)) s.released = true;
                break;
            case BLOCK_PLACE:
                if (p.face == 255 && p.hasItem && Items.startsUsing(p.itemId, p.itemData, d.foodLevel, d.gameMode == 1, d.hasArrows)) {
                    s.used = true;
                }
                break;
            case USE_ENTITY:
                s.attacked = true;
                break;
            default:
                break;
        }
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!d.usingItem || !r.isPredictable() || r.bestUsing == Double.MAX_VALUE || r.inWater || r.inLava || r.nearEntity) return;
        long now = System.currentTimeMillis();
        // the client has certainly started: the use is older than a round trip, and the item is still in the hand
        if (now - d.usingChanged < d.ping() + opt("grace-ms", 300) || d.flyingCount - d.usingSinceFlying < 4) return;
        int[] hotbar = d.hotbarIds;
        if (hotbar == null || d.heldSlot < 0 || d.heldSlot > 8 || hotbar[d.heldSlot] != d.usingItemId) return;
        if (Items.isSword(d.usingItemId) && !d.serverBlocking) return;
        State s = state(d);
        double threshold = opt("threshold", 0.03) + r.tolerance;
        if (r.bestNotUsing <= threshold && r.bestUsing > threshold && r.bestUsing - r.bestNotUsing > opt("min-difference", 0.02)
                && r.distH > 0.1) {
            if (s.speed.add(1, 20) > optInt("speed-buffer", 3)) {
                flag(d, 'B', Math.min(3, 1 + (r.bestUsing - threshold) * 5), "dist=" + Text.fmt3(r.distH) + " offset using="
                        + Text.fmt3(r.bestUsing) + " without=" + Text.fmt3(r.bestNotUsing) + " item=" + d.usingItemId);
            }
        } else if (r.bestUsing <= threshold) {
            s.speed.decay(0.25);
        }
    }
}
