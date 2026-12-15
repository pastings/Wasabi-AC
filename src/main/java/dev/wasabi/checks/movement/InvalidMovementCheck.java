package dev.wasabi.checks.movement;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.prediction.TeleportTracker;
import dev.wasabi.util.Text;

/** Movement that is impossible regardless of physics details: huge single-tick moves, ignored teleports. */
public final class InvalidMovementCheck extends Check implements MoveCheck {

    private static final class State {
        TeleportTracker.Teleport reported;
    }

    public InvalidMovementCheck() {
        super("InvalidMovement", CheckCategory.MOVEMENT, "Impossible position changes and ignored teleports", true);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        if (!r.hasPos) return;
        State s = state(d);
        TeleportTracker.Teleport oldest = d.teleports.oldest();
        if (oldest != null && oldest.flyingsSince > optInt("max-teleport-ignore-ticks", 60) && s.reported != oldest) {
            s.reported = oldest;
            flag(d, "ignored teleport for " + oldest.flyingsSince + " ticks");
        }
        if (r.exempt) return;
        double maxH = opt("max-horizontal", 10.0), maxV = opt("max-vertical", 10.0);
        double velH = Math.hypot(r.velocityX, r.velocityZ);
        if ((r.distH > maxH + velH * 2 || Math.abs(r.dy) > maxV + Math.abs(r.velocityY) * 2) && r.ticksSinceVelocity > 5) {
            flag(d, "dist=" + Text.fmt3(r.distH) + " dy=" + Text.fmt3(r.dy));
            setback(d);
        }
    }
}
