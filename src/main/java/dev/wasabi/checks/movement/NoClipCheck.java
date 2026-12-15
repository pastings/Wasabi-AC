package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/** Moving into solid blocks (the body overlaps collision boxes after the move). */
public final class NoClipCheck extends Check implements MoveCheck {

    public NoClipCheck() {
        super("NoClip", CheckCategory.MOVEMENT, "Moving inside solid blocks", false);
    }

    @Override
    protected Object createState() {
        return new Buffer();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos || r.exempt || r.uncertain) return;
        Buffer b = state(d);
        AABB from = AABB.player(r.fromX, r.fromY, r.fromZ);
        AABB to = AABB.player(r.toX, r.toY, r.toZ);
        // already stuck (sand fell on them, block placed inside): vanilla pushes them out, do not flag
        if (d.collision.isInsideBlock(from)) return;
        if (d.collision.isInsideBlock(to)) {
            if (b.add(1, 10) > optInt("buffer", 1)) {
                flag(d, "inside block at " + Text.fmt(r.toX) + "," + Text.fmt(r.toY) + "," + Text.fmt(r.toZ)
                        + " offset=" + Text.fmt3(r.offset));
                setback(d);
            }
        } else {
            b.decay(0.1);
        }
    }
}
