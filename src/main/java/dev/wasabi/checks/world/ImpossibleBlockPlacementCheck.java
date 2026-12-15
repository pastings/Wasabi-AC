package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.BlockShapes;
import dev.wasabi.prediction.WorldTracker;

/**
 * Block placements that cannot come from the vanilla crosshair: invalid faces, cursor positions that are not on
 * the clicked face, clicking a face that points away from the player's eyes, or placing against air / liquids.
 */
public final class ImpossibleBlockPlacementCheck extends Check implements PacketCheck {

    public ImpossibleBlockPlacementCheck() {
        super("ImpossibleBlockPlacement", CheckCategory.WORLD, "Placing blocks against invisible or invalid faces", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type != PacketType.BLOCK_PLACE || p.face == 255) return;
        String reason = check(d, p);
        if (reason != null) {
            flag(d, reason);
            if (mitigates()) p.cancelled = true;
        }
    }

    private String check(PlayerData d, WrappedPacket p) {
        if (p.face < 0 || p.face > 5) return "invalid face " + p.face;
        if (p.cursorX < 0 || p.cursorX > 1 || p.cursorY < 0 || p.cursorY > 1 || p.cursorZ < 0 || p.cursorZ > 1) {
            return "cursor out of range " + p.cursorX + "," + p.cursorY + "," + p.cursorZ;
        }
        if (d.gameMode == 3 || !d.positionInitialized) return null;
        WorldTracker.WorldView view = plugin.getWorldTracker().view(d.worldName);
        if (!view.isValid() || !view.isLoaded(p.blockX, p.blockZ)) return null;
        if (view.changedWithin(p.blockX, p.blockY, p.blockZ, d.ping() + 500L)) return null;
        int id = view.getId(p.blockX, p.blockY, p.blockZ);
        if (id < 0) return null;
        if (id == 0) return "placed against air";
        if (BlockShapes.isLiquid(id)) return "placed against liquid";
        if (!BlockShapes.isOpaqueCube(id)) return null; // partial shapes: faces are not at the block bounds

        double c = 0.07; // cursor is truncated to 1/16 and the client hit vector is a float
        boolean cursorOk;
        switch (p.face) {
            case 0: cursorOk = p.cursorY <= c; break;
            case 1: cursorOk = p.cursorY >= 1 - c; break;
            case 2: cursorOk = p.cursorZ <= c; break;
            case 3: cursorOk = p.cursorZ >= 1 - c; break;
            case 4: cursorOk = p.cursorX <= c; break;
            default: cursorOk = p.cursorX >= 1 - c; break;
        }
        if (!cursorOk) return "cursor not on face " + p.face + " (" + p.cursorX + "," + p.cursorY + "," + p.cursorZ + ")";

        double tol = opt("tolerance", 0.03) + (d.unknownTicks > 0 ? 0.03 : 0);
        double eyeLow = d.y + 1.54, eyeHigh = d.y + 1.62;
        boolean visible;
        switch (p.face) {
            case 0: visible = eyeLow <= p.blockY + tol; break;
            case 1: visible = eyeHigh >= p.blockY + 1 - tol; break;
            case 2: visible = d.z <= p.blockZ + tol; break;
            case 3: visible = d.z >= p.blockZ + 1 - tol; break;
            case 4: visible = d.x <= p.blockX + tol; break;
            default: visible = d.x >= p.blockX + 1 - tol; break;
        }
        return visible ? null : "face " + p.face + " not visible from eye position";
    }
}
