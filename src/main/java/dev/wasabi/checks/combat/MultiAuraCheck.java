package dev.wasabi.checks.combat;

import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.player.PlayerData;

/**
 * More than one distinct entity attacked within a single client tick. The 1.8 client resolves the crosshair target
 * once per tick, so every click in one tick hits the same entity.
 */
public final class MultiAuraCheck extends Check implements AttackCheck {

    private static final class State {
        int lastFlagged = -1;
    }

    public MultiAuraCheck() {
        super("MultiAura", CheckCategory.COMBAT, "Attacking several entities in one tick", true);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        State s = state(d);
        if (a.distinctTargetsInTick > 1 && s.lastFlagged != d.flyingCount) {
            s.lastFlagged = d.flyingCount;
            flag(d, a.distinctTargetsInTick - 1, a.distinctTargetsInTick + " targets in one tick");
        }
    }
}
