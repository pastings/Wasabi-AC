package dev.wasabi.checks.automation;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;

import java.util.HashMap;
import java.util.Map;

/**
 * Replayed input: the exact same sequence of rotation deltas (20 consecutive non-zero rotations with at least
 * 5 distinct values) occurring several times. Human mouse input never repeats float-exactly; macro and bot
 * replays do.
 */
public final class RepetitiveBehaviorCheck extends Check implements MoveCheck {

    private static final int LEN = 20;

    private static final class State {
        final long[] window = new long[LEN];
        int filled, head;
        final Map<Long, Integer> seen = new HashMap<Long, Integer>();
        int sinceReset;
    }

    public RepetitiveBehaviorCheck() {
        super("RepetitiveBehavior", CheckCategory.AUTOMATION, "Exactly repeated input sequences", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (++s.sinceReset > optInt("memory-ticks", 1200)) {
            s.seen.clear();
            s.sinceReset = 0;
        }
        if (!r.hasLook || (r.deltaYaw == 0 && r.deltaPitch == 0) || r.ticksSinceTeleport < 3) return;
        s.window[s.head] = ((long) Float.floatToIntBits(r.deltaYaw) << 32) | (Float.floatToIntBits(r.deltaPitch) & 0xFFFFFFFFL);
        s.head = (s.head + 1) % LEN;
        if (s.filled < LEN) {
            s.filled++;
            return;
        }
        long hash = 1125899906842597L;
        java.util.Set<Long> distinct = new java.util.HashSet<Long>();
        for (int i = 0; i < LEN; i++) {
            long v = s.window[(s.head + i) % LEN];
            distinct.add(v);
            hash = 31 * hash + v;
        }
        if (distinct.size() < optInt("min-distinct", 5)) return;
        Integer n = s.seen.get(hash);
        int count = n == null ? 1 : n + 1;
        s.seen.put(hash, count);
        if (s.seen.size() > 5000) s.seen.clear();
        if (count >= optInt("repetitions", 3)) {
            flag(d, "rotation sequence repeated " + count + " times");
            s.seen.remove(hash);
        }
    }
}
