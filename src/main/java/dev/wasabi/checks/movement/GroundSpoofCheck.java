package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.AABB;
import dev.wasabi.prediction.BlockShapes;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Lying about the ground state.
 * <ul>
 *   <li>A Ground: claiming to be on the ground with no block below (NoFall packet / edit modes, ground-spoof speed
 *   bypasses). Liquids are left to the Jesus check.</li>
 *   <li>B Air: claiming to be in the air while walking on the ground ("NoGround" criticals and speeds, fall damage
 *   dodges that never land). The 1.8.9 client derives onGround from the same collision the simulation runs, so a
 *   flat walk on solid ground is always sent with onGround = true.</li>
 * </ul>
 */
public final class GroundSpoofCheck extends Check implements MoveCheck {

    public GroundSpoofCheck() {
        super("GroundSpoof", CheckCategory.MOVEMENT, "Lying about standing on the ground", false);
        type('A', "Ground", "Claiming to stand on the ground while in the air (NoFall)");
        type('B', "Air", "Claiming to be in the air while walking on the ground (NoGround)");
    }

    private static final class State {
        final Buffer ground = new Buffer();
        final Buffer air = new Buffer();
        int airOnGround;
    }

    @Override
    protected Object createState() {
        return new State();
    }

    private void airClaim(PlayerData d, MoveResult r, State s) {
        if (!r.hasPos || r.exempt || r.uncertain || r.clientGround || r.nearEntity || r.inWater || r.inLava || r.onLadder
                || r.inWeb || r.liquidNear || r.onSlime || d.insideVehicle || d.serverFlying) {
            if (r.clientGround) s.air.decay(0.05);
            s.airOnGround = 0;
            return;
        }
        if (r.predictedGround && r.lastPredictedGround && Math.abs(r.dy) < 1.0E-9 && r.distH > 0.05 && r.offset < 0.03 + r.tolerance) {
            int need = optInt("air-moves", 8);
            if (++s.airOnGround >= need) {
                s.airOnGround = 0;
                if (s.air.add(1, 10) > optInt("air-buffer", 1)) {
                    flag(d, 'B', "walked " + need + " ticks on the ground claiming to be in the air");
                }
            }
        } else {
            s.airOnGround = 0;
        }
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State st = state(d);
        airClaim(d, r, st);
        if (!r.hasPos || r.exempt || r.uncertain || !r.clientGround) return;
        Buffer b = st.ground;
        if (r.predictedGround || r.nearEntity || r.inWater || r.inLava || r.onLadder) {
            b.decay(0.25);
            return;
        }
        AABB feet = AABB.player(r.toX, r.toY, r.toZ);
        AABB below = new AABB(feet.minX, feet.minY - opt("ground-margin", 0.08), feet.minZ, feet.maxX, feet.minY + 0.01, feet.maxZ);
        if (d.collision.hasCollisions(below)) {
            b.decay(0.25);
            return;
        }
        int id = d.collision.getId(MathUtil.floor(r.toX), MathUtil.floor(r.toY - 0.2), MathUtil.floor(r.toZ));
        if (BlockShapes.isLiquid(id)) return; // Jesus
        if (b.add(1, 10) > optInt("buffer", 2)) {
            flag(d, 'A', "ground=true y=" + Text.fmt3(r.toY) + " dy=" + Text.fmt3(r.dy) + " predGround=false");
            setback(d);
        }
    }
}
