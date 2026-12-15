package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Window clicks the client cannot produce: clicking a window that is not open, slots outside the window, and
 * click mode / button combinations that do not exist in 1.8.
 */
public final class InvalidInventoryActionsCheck extends Check implements PacketCheck {

    public InvalidInventoryActionsCheck() {
        super("InvalidInventoryActions", CheckCategory.INVENTORY, "Impossible inventory clicks", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.WINDOW_CLICK) return;
        String reason = validate(d, p);
        if (reason != null) {
            flag(d, reason);
            if (mitigates()) p.cancelled = true;
        }
    }

    private String validate(PlayerData d, WrappedPacket p) {
        if (!validButton(p.mode, p.button)) return "mode " + p.mode + " with button " + p.button;
        if (p.slot < -1 && p.slot != -999) return "slot " + p.slot;
        long grace = d.ping() + 300L;
        boolean recent = p.time - d.windowChangeTime < grace;
        if (p.windowId != d.openWindowId && !(recent && p.windowId == d.previousWindowId) && p.windowId != 0) {
            return "clicked window " + p.windowId + " while " + d.openWindowId + " is open";
        }
        if (p.windowId == 0 && p.slot >= 45) return "slot " + p.slot + " in player inventory";
        int top = d.openContainerSize;
        if (p.windowId != 0 && p.windowId == d.openWindowId && !recent && top > 0 && p.time - d.windowChangeTime > 1500
                && p.slot >= top + 36) {
            return "slot " + p.slot + " outside window of " + (top + 36);
        }
        return null;
    }

    private static boolean validButton(int mode, int button) {
        switch (mode) {
            case 0:
            case 1:
            case 4:
                return button == 0 || button == 1;
            case 2:
                return button >= 0 && button <= 8;
            case 3:
                return button == 2;
            case 5:
                return button == 0 || button == 1 || button == 2 || button == 4 || button == 5 || button == 6
                        || button == 8 || button == 9 || button == 10;
            case 6:
                return button == 0;
            default:
                return false;
        }
    }
}
