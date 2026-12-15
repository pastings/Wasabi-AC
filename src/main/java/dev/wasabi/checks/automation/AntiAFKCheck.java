package dev.wasabi.checks.automation;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;

/**
 * AFK machines / macros that defeat AFK detection with perfectly periodic input: the only activity is a rotation
 * (or position) change repeated at an exact tick interval while the player otherwise stands still.
 */
public final class AntiAFKCheck extends Check implements MoveCheck {

    private static final class State {
        int ticksSinceActivity;
        final int[] intervals = new int[12];
        int count;
        int lastInterval = -1;
        int sameInRow;
    }

    public AntiAFKCheck() {
        super("AntiAFK", CheckCategory.AUTOMATION, "Perfectly periodic anti-AFK input", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        s.ticksSinceActivity++;
        boolean activity = r.hasLook && (r.deltaYaw != 0 || r.deltaPitch != 0);
        if (!activity) {
            if (s.ticksSinceActivity > 2400) s.sameInRow = 0; // genuinely idle
            return;
        }
        int interval = s.ticksSinceActivity;
        s.ticksSinceActivity = 0;
        if (interval < optInt("min-interval-ticks", 20)) {
            s.sameInRow = 0; // normal, continuous mouse use
            s.lastInterval = -1;
            return;
        }
        if (Math.abs(interval - s.lastInterval) <= optInt("interval-tolerance-ticks", 0) && r.distH < 0.05) {
            s.sameInRow++;
        } else {
            s.sameInRow = 0;
        }
        s.lastInterval = interval;
        if (s.sameInRow >= optInt("repetitions", 10)) {
            flag(d, "rotation every " + interval + " ticks x" + (s.sameInRow + 1));
            s.sameInRow = 0;
        }
    }
}
