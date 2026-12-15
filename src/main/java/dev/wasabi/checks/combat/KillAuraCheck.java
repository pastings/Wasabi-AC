package dev.wasabi.checks.combat;

import dev.wasabi.util.Items;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.packet.PacketType;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.detection.AttackCheck;
import dev.wasabi.detection.AttackContext;
import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;

/**
 * Generic aura evidence:
 * <ul>
 *   <li>NoSwing: the 1.8 client always sends the arm swing before the attack packet in the same tick.</li>
 *   <li>KeepSprint: a sprinting player who hits another player is slowed to 60% that tick; the movement must
 *   only match the prediction without that slow-down.</li>
 *   <li>Post: the vanilla client handles input (attacks) during its tick and sends the movement packet at the
 *   end of the tick, so an attack arrives shortly <i>before</i> a flying packet. Many auras attack from a
 *   motion-update hook after the movement packet was sent: the attack then arrives right <i>after</i> a flying
 *   packet with a long gap to the next one. Only samples with an unambiguous, non-bunched timing are counted,
 *   so lag (packets arriving in clumps) produces no samples instead of false ones.</li>
 *   <li>Snap-back: silent-rotation auras turn the sent rotation onto the target for the tick of the attack and
 *   straight back to the camera the next tick. A large turn on the attack tick that is undone the next tick, again
 *   and again, does not come from a mouse.</li>
 *   <li>Switch: two different targets hit within one tick that are more than {@code switch-angle} degrees apart
 *   as seen from the attacker (switch / multi auras that cycle targets).</li>
 *   <li>AutoBlock: while the 1.8.9 client is using an item, {@code Minecraft.runTick} drains every attack key
 *   press without sending anything. An attack that arrives while a sword block or bow draw is still active (started
 *   over a round trip ago, never released, and for swords still active on the server) can only come from a
 *   module.</li>
 *   <li>Unblock: the client only stops using an item in the "is using" branch of its input handling, and that
 *   branch never attacks. A release followed by an attack before the next movement packet is the
 *   unblock-hit-reblock pattern of packet autoblocks.</li>
 * </ul>
 */
public final class KillAuraCheck extends Check implements AttackCheck, MoveCheck, PacketCheck {

    private static final class State {
        final Buffer noSwing = new Buffer();
        final Buffer keepSprint = new Buffer();
        final boolean[] postWindow = new boolean[20];
        int postIndex, postSamples;
        final Buffer snapBack = new Buffer();
        final Buffer switchAura = new Buffer();
        long lastMoveTime;
        boolean prevAttackTick;
        float prevDelta;
        int lastTarget = -1;
        long lastTargetTime;
        double lastTargetYaw;
        final Buffer autoBlock = new Buffer();
        boolean releasedThisTick;
    }

    public KillAuraCheck() {
        super("KillAura", CheckCategory.COMBAT, "Automated attacking (swing, timing, rotations, autoblock)", false);
        type('A', "NoSwing", "Attacking without the arm swing the 1.8 client sends first");
        type('B', "Post", "Attacking from a post-motion hook, right after the movement packet");
        type('C', "KeepSprint", "Keeping full speed after a sprint hit (no 60% slow-down)");
        type('D', "Snap-back", "Silent rotations: snapping onto the target for one tick and back");
        type('E', "Switch", "Switch aura: hitting targets far apart within one tick");
        type('F', "AutoBlock", "Attacking while blocking or drawing a bow (the client discards those clicks)");
        type('G', "Unblock", "Unblocking and attacking in the same tick (packet autoblock)");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            s.releasedThisTick = false;
        } else if (p.type == PacketType.BLOCK_DIG && "RELEASE_USE_ITEM".equals(p.action)) {
            s.releasedThisTick = true;
        } else if (p.type == PacketType.USE_ENTITY && "ATTACK".equals(p.action)) {
            if (d.gameMode == 3 || d.ticksSinceRespawn < 5 || !d.legacyClient()) return; // 1.9+ clients: no sword block
            if (s.releasedThisTick) {
                flag(d, 'G', "released the block and attacked in the same tick");
                return;
            }
            // the client is still blocking: started before the last movement packet and never released
            boolean sword = Items.isSword(d.usingItemId);
            boolean blocking = d.usingItem && (sword || d.usingItemId == 261) && d.flyingCount - d.usingSinceFlying > 1
                    && p.time - d.usingChanged > d.ping() + 100
                    && (!sword || d.serverBlocking && p.time - d.serverBlockingChange > 100);
            if (blocking) {
                if (s.autoBlock.add(1, 10) > optInt("autoblock-buffer", 1)) {
                    flag(d, 'F', "attacked while " + (sword ? "blocking" : "drawing a bow") + " for " + (d.flyingCount - d.usingSinceFlying) + " ticks");
                    if (mitigates()) p.cancelled = true;
                }
            } else {
                s.autoBlock.decay(0.1);
            }
        }
    }

    @Override
    public void onAttack(PlayerData d, AttackContext a) {
        State s = state(d);
        switchAura(d, a, s);
        if (!a.attack.swung) {
            if (s.noSwing.add(1, 10) > optInt("noswing-buffer", 2)) {
                flag(d, 'A', "attack without arm swing (target " + a.attack.target + ")");
            }
        } else {
            s.noSwing.decay(0.25);
        }
        post(d, a, s);
    }

    private void post(PlayerData d, AttackContext a, State s) {
        if (a.attack.nano == 0 || d.prevFlyingNano == 0 || d.lastFlyingNano <= a.attack.nano) return;
        double interval = (d.lastFlyingNano - d.prevFlyingNano) / 1e6;
        if (interval < 40 || interval > 65) return; // only judge ticks that arrived at a normal pace
        double after = (a.attack.nano - d.prevFlyingNano) / 1e6;  // attack time after the previous flying
        double before = (d.lastFlyingNano - a.attack.nano) / 1e6; // gap to the flying that follows
        double postMax = opt("post-max-ms", 10), gapMin = opt("post-gap-ms", 35);
        boolean post = after < postMax && before > gapMin;
        boolean legit = before < postMax && after > gapMin;
        if (!post && !legit) return;
        s.postWindow[s.postIndex] = post;
        s.postIndex = (s.postIndex + 1) % s.postWindow.length;
        if (s.postSamples < s.postWindow.length) s.postSamples++;
        int minSamples = Math.max(8, Math.min(s.postWindow.length, optInt("post-samples", 15)));
        if (s.postSamples < minSamples) return;
        int posts = 0;
        for (int i = 0; i < s.postSamples; i++) if (s.postWindow[i]) posts++;
        double ratio = posts / (double) s.postSamples;
        if (post && ratio >= opt("post-ratio", 0.9)) {
            flag(d, 'B', "post attacks " + posts + "/" + s.postSamples + " (after flying " + Text.fmt(Math.round(after * 10) / 10.0)
                    + "ms, next in " + Text.fmt(Math.round(before * 10) / 10.0) + "ms)");
        }
    }

    private void switchAura(PlayerData d, AttackContext a, State s) {
        if (a.target == null || a.targetPositions.isEmpty() || a.creative) return;
        double[] p = a.targetPositions.get(0);
        double yaw = Math.toDegrees(Math.atan2(-(p[0] - a.eyeX), p[2] - a.eyeZ));
        long t = a.attack.time;
        if (s.lastTarget != -1 && s.lastTarget != a.attack.target && t - s.lastTargetTime <= 60) {
            double apart = Math.abs(MathUtil.wrapDegrees(yaw - s.lastTargetYaw));
            if (apart > opt("switch-angle", 90)) {
                if (s.switchAura.add(1, 15) > optInt("switch-buffer", 2)) {
                    flag(d, 'E', "hit two targets " + Math.round(apart) + " degrees apart within " + (t - s.lastTargetTime) + "ms");
                }
            }
        }
        s.lastTarget = a.attack.target;
        s.lastTargetTime = t;
        s.lastTargetYaw = yaw;
    }

    /**
     * Snap-back: a big turn that is reversed the very next tick, with the attack in one of the two ticks (pre-timed
     * auras attack on the snap tick, post-timed ones on the tick after).
     */
    private void snapBack(PlayerData d, MoveResult r, State s) {
        long now = System.currentTimeMillis();
        boolean attackTick = d.lastAttackTime > s.lastMoveTime;
        s.lastMoveTime = now;
        if (!r.hasLook || r.ticksSinceTeleport < 3) {
            s.prevAttackTick = false;
            return;
        }
        float delta = r.deltaYaw;
        double min = opt("snap-min-degrees", 30);
        if ((s.prevAttackTick || attackTick) && Math.abs(s.prevDelta) > min && Math.abs(delta) > min && Math.signum(delta) != Math.signum(s.prevDelta)
                && Math.abs(s.prevDelta + delta) < Math.abs(s.prevDelta) * 0.25) {
            if (s.snapBack.add(1, 20) > optInt("snap-buffer", 3)) {
                flag(d, 'D', "snapped " + Math.round(s.prevDelta) + " degrees to hit, then " + Math.round(delta) + " back");
            }
        } else if (attackTick) {
            s.snapBack.decay(0.1);
        }
        s.prevAttackTick = attackTick;
        s.prevDelta = delta;
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        snapBack(d, r, state(d));
        if (!r.isPredictable() || !r.attackSlowExpected || r.nearEntity) return;
        State s = state(d);
        double threshold = opt("keepsprint-threshold", 0.02) + r.tolerance;
        if (r.bestWithSlow > threshold && r.bestWithoutSlow < r.bestWithSlow - 0.01 && r.bestWithoutSlow <= threshold) {
            if (s.keepSprint.add(1, 10) > optInt("keepsprint-buffer", 3)) {
                flag(d, 'C', "keep-sprint withSlow=" + Text.fmt3(r.bestWithSlow) + " without=" + Text.fmt3(r.bestWithoutSlow));
            }
        } else if (r.bestWithSlow <= threshold) {
            s.keepSprint.decay(0.5);
        }
    }
}
