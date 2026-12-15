package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * AutoSoup / AutoPot / auto-refill. In one 1.8.9 client tick, every hotbar change (scroll, number keys) is handled
 * before the item is used, and the slot is sent at most once before the use. So "switch slot, use the item, switch
 * back" with no movement packet in between cannot come from a keyboard: it is the classic AutoSoup / AutoPot
 * sequence of kit-PvP servers. Any slot change after an item use within the same tick counts; soups and potions are
 * named in the alert.
 */
public final class AutoHealCheck extends Check implements PacketCheck {

    private static final class State {
        final Buffer buffer = new Buffer();
        int usedTick = -1, usedItem;
    }

    public AutoHealCheck() {
        super("AutoHeal", CheckCategory.INVENTORY, "Switching slots after using an item in the same tick (AutoSoup, AutoPot)", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.BLOCK_PLACE) {
            if (p.hasItem && !p.hasBlock) {
                s.usedTick = d.flyingCount;
                s.usedItem = p.itemId;
            }
            return;
        }
        if (p.type != PacketType.HELD_ITEM_SLOT || s.usedTick != d.flyingCount || d.ticksSinceJoin < 40) return;
        String what = s.usedItem == 282 ? "soup" : s.usedItem == 373 ? "potion" : "item " + s.usedItem;
        s.usedTick = -1;
        if (s.buffer.add(1, 20) > optInt("buffer", 2)) {
            flag(d, "switched to slot " + p.slot + " in the same tick as using a " + what);
        }
    }
}
