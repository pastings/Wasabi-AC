package dev.wasabi.checks.combat;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Criticals modules make every hit a critical one (the server requires falling, not on ground, when it applies
 * the attack). The two families seen across public 1.8.9 cheat clients:
 * <ul>
 *   <li>A Packet: offsets sent around the hit ({@code y + 0.0625}, {@code y + 1.0E-6}, {@code y + 0.11} ...) and then
 *   the take-off height again, all claiming to be in the air. A vanilla client that comes back down to the height
 *   it took off from has landed and says so ({@code onGround = true}); being back at the exact take-off height in
 *   the air only happens with crafted packets.</li>
 *   <li>B MiniJump: a real hop lower than a jump ({@code motionY = 0.1 / 0.11 / 0.2}) with a hit in it. The hop must
 *   leave the ground with less than a jump while nothing (ceiling, web, liquid, knockback) explains it.</li>
 * </ul>
 * "NoGround" criticals (never claiming the ground) are GroundSpoof (B).
 */
public final class CriticalsCheck extends Check implements MoveCheck {

    private static final class State {
        final Buffer packet = new Buffer();
        final Buffer miniJump = new Buffer();
        boolean grounded;
        double takeoffY;
        long takeoffTime;
        int airMoves;
        boolean rose, lowHop, lowHopFlagged;
        double firstDy;
        long fakeTime;
        double fakeRise;
    }

    public CriticalsCheck() {
        super("Criticals", CheckCategory.COMBAT, "Faking a fall to make every hit critical", false);
        type('A', "Packet", "Fake hop packets that return to the take-off height in the air");
        type('B', "MiniJump", "Hitting during a hop lower than a jump");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        long now = System.currentTimeMillis();
        // a fake hop is judged when the attack arrives (just after the offsets) or by the next movement
        if (s.fakeTime != 0) {
            if (d.lastAttackTime >= s.fakeTime - opt("attack-window-ms", 100)) {
                if (s.packet.add(1, 20) > optInt("packet-buffer", 1)) {
                    flag(d, 'A', "back at the take-off height in the air after a " + Text.fmt3(s.fakeRise) + " hop, then hit");
                }
                s.fakeTime = 0;
            } else if (now - s.fakeTime > opt("attack-window-ms", 100)) {
                s.fakeTime = 0;
            }
        }
        if (!r.hasPos) return;
        if (r.exempt || r.inWater || r.inLava || r.onLadder || r.inWeb || r.liquidNear || r.onSlime || d.insideVehicle
                || d.serverFlying || d.gameMode == 3 || r.ticksSinceTeleport < 3) {
            s.grounded = false;
            s.takeoffTime = 0;
            return;
        }
        if (r.clientGround) {
            s.grounded = true;
            s.takeoffY = r.toY;
            s.takeoffTime = 0;
            s.lowHop = false;
            s.lowHopFlagged = false;
            return;
        }
        if (s.grounded) { // first movement in the air
            s.grounded = false;
            s.takeoffTime = now;
            s.airMoves = 0;
            s.rose = false;
            s.firstDy = r.dy;
            s.lowHop = r.isPredictable() && r.lastPredictedGround && r.dy > 1.0E-3 && r.dy < opt("mini-jump-max", 0.40)
                    && !r.collidedV && r.offsetV > 0.01 && d.jumpAmp < 0 && !r.velocityUsed && r.ticksSinceVelocity > 3;
            s.lowHopFlagged = false;
        }
        if (s.takeoffTime == 0) return;
        s.airMoves++;
        if (r.toY > s.takeoffY + 1.0E-9) s.rose = true;
        if (s.rose && s.airMoves <= 4 && Math.abs(r.toY - s.takeoffY) < 1.0E-4) {
            s.fakeTime = now;
            s.fakeRise = s.firstDy;
            s.takeoffTime = 0; // judged once
            if (d.lastAttackTime >= now - opt("attack-window-ms", 100)) {
                if (s.packet.add(1, 20) > optInt("packet-buffer", 1)) {
                    flag(d, 'A', "back at the take-off height in the air after a " + Text.fmt3(s.fakeRise) + " hop, hit just before");
                }
                s.fakeTime = 0;
            }
            return;
        }
        if (s.lowHop && !s.lowHopFlagged && d.lastAttackTime > s.takeoffTime) {
            s.lowHopFlagged = true;
            if (s.miniJump.add(1, 20) > optInt("mini-jump-buffer", 2)) {
                flag(d, 'B', "hit during a " + Text.fmt3(s.firstDy) + " hop (a jump is 0.42)");
            }
        }
    }
}
