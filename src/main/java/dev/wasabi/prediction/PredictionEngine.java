package dev.wasabi.prediction;

import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.MathUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * Predicts each movement by simulating every plausible combination of client inputs (W/A/S/D, jump, item use)
 * from the previous state, together with pending knockback, explosion motion and sprint-attack slow-down,
 * and keeps the candidate closest to what the client reported.
 * <p>
 * A movement is only suspicious when <i>no</i> legitimate candidate explains it. The offset of the best candidate
 * (in blocks) is published in {@link MoveResult} for the movement checks. Anything Wasabi cannot model exactly
 * (unloaded chunks, recent block changes, missing position packets, entity pushing) is marked uncertain or adds
 * tolerance instead of producing flags.
 */
public final class PredictionEngine {

    private final WorldTracker worlds;
    private final EntityTracker entities;
    private volatile int joinGraceTicks = 40;
    private volatile long uncertaintyBaseMs = 300;
    private volatile double resyncThreshold = 0.01;
    private volatile double pushTolerance = 0.08;

    private final ThreadLocal<MovementSimulator.Result> resultPool = new ThreadLocal<MovementSimulator.Result>() {
        @Override
        protected MovementSimulator.Result initialValue() {
            return new MovementSimulator.Result();
        }
    };

    public PredictionEngine(WorldTracker worlds, EntityTracker entities) {
        this.worlds = worlds;
        this.entities = entities;
    }

    public void configure(int joinGraceTicks, long uncertaintyBaseMs, double resyncThreshold, double pushTolerance) {
        this.joinGraceTicks = joinGraceTicks;
        this.uncertaintyBaseMs = uncertaintyBaseMs;
        this.resyncThreshold = resyncThreshold;
        this.pushTolerance = pushTolerance;
    }

    /** One start-motion hypothesis. */
    private static final class Start {
        final double mx, my, mz;
        final VelocityTracker.Entry velocity;
        final boolean slowed;

        Start(double mx, double my, double mz, VelocityTracker.Entry velocity, boolean slowed) {
            this.mx = mx;
            this.my = my;
            this.mz = mz;
            this.velocity = velocity;
            this.slowed = slowed;
        }
    }

    /** Must be called with the PlayerData lock held, on the player's packet thread. */
    public void process(PlayerData d, WrappedPacket p, MoveResult r, long now) {
        r.reset();
        r.hasPos = p.hasPos;
        r.hasLook = p.hasLook;
        d.ticksSinceTeleport++;
        d.ticksSinceJoin++;
        d.ticksSinceRespawn++;
        d.teleports.onFlying();

        d.lastDeltaYaw = d.deltaYaw;
        d.lastDeltaPitch = d.deltaPitch;
        if (p.hasLook) {
            d.lastYaw = d.yaw;
            d.lastPitch = d.pitch;
            d.deltaYaw = p.yaw - d.yaw;
            d.deltaPitch = p.pitch - d.pitch;
            d.yaw = p.yaw;
            d.pitch = p.pitch;
            if (d.ticksSinceTeleport > 1) d.sensitivity.onRotation(d.deltaYaw, d.deltaPitch, d.pitch);
        } else {
            d.deltaYaw = 0;
            d.deltaPitch = 0;
        }
        r.yaw = d.yaw;
        r.pitch = d.pitch;
        r.deltaYaw = d.deltaYaw;
        r.deltaPitch = d.deltaPitch;
        d.lastClientGround = d.clientGround;
        d.clientGround = p.onGround;
        r.clientGround = p.onGround;
        r.lastClientGround = d.lastClientGround;
        r.ticksSinceJoin = d.ticksSinceJoin;
        r.ticksSinceVelocity = d.velocity.ticksSinceVelocity();
        r.sprinting = d.sprinting;
        r.sneaking = d.sneaking;
        r.fromX = d.x;
        r.fromY = d.y;
        r.fromZ = d.z;

        if (!p.hasPos) {
            // The 1.8 client omits the position when it moved less than 0.03 blocks this tick.
            if (d.positionInitialized) d.unknownTicks++;
            exempt(r, "no position");
            r.toX = d.x;
            r.toY = d.y;
            r.toZ = d.z;
            r.unknownTicks = d.unknownTicks;
            r.ticksSinceTeleport = d.ticksSinceTeleport;
            d.velocity.onFlying();
            return;
        }

        r.toX = p.x;
        r.toY = p.y;
        r.toZ = p.z;
        r.dx = p.x - d.x;
        r.dy = p.y - d.y;
        r.dz = p.z - d.z;
        r.distH = Math.sqrt(r.dx * r.dx + r.dz * r.dz);
        r.unknownTicks = d.unknownTicks;

        TeleportTracker.Teleport tp = d.teleports.confirm(p.x, p.y, p.z);
        if (tp != null || !d.positionInitialized) {
            resetTo(d, p.x, p.y, p.z, p.onGround);
            d.ticksSinceTeleport = 0;
            d.positionInitialized = true;
            r.teleportConfirmed = tp != null;
            r.ticksSinceTeleport = 0;
            exempt(r, tp != null ? "teleport" : "initial position");
            d.velocity.onFlying();
            return;
        }
        r.ticksSinceTeleport = d.ticksSinceTeleport;

        int ping = d.ping();
        String reason = null;
        if (d.insideVehicle || now - d.vehicleChange < ping + 1000) reason = "vehicle";
        else if (d.gameMode == 3) reason = "spectator";
        else if (d.serverFlying || (d.allowFlight && d.clientFlying) || now - d.abilitiesChange < ping + 1000) reason = "flying";
        else if (d.dead || d.health <= 0) reason = "dead";
        else if (d.sleeping) reason = "sleeping";
        else if (d.ticksSinceJoin < joinGraceTicks) reason = "join grace";
        else if (d.ticksSinceRespawn < 20 || now - d.lastWorldChange < 2000) reason = "respawn";
        else if (now - d.walkSpeedChange < ping + 1000) reason = "walk speed change";
        if (reason != null) {
            exempt(r, reason);
            resyncFromDelta(d, r, p, null);
            d.velocity.onFlying();
            return;
        }

        WorldTracker.WorldView view = worlds.view(d.worldName);
        if (!view.isValid()) {
            exempt(r, "world not cached");
            resyncFromDelta(d, r, p, null);
            d.velocity.onFlying();
            return;
        }
        CollisionWorld cw = d.collision;
        cw.reset(view, ping + uncertaintyBaseMs);

        MovementSimulator.Context c = d.simContext;
        c.x = d.x;
        c.y = d.y;
        c.z = d.z;
        c.yaw = d.yaw;
        c.sneaking = d.sneaking;
        c.onGround = d.simGround;
        AABB bb = AABB.player(d.x, d.y, d.z);
        c.inWater = cw.isInWater(bb);
        c.inLava = !c.inWater && cw.isInLava(bb);
        c.onLadder = MovementSimulator.isOnLadder(cw, d.x, d.y, d.z);
        c.inWeb = d.inWebNext;
        c.depthStrider = d.depthStrider;
        boolean envUncertain = cw.isUncertain();
        String envReason = cw.getUncertainReason();

        r.inWater = c.inWater;
        r.inLava = c.inLava;
        r.onLadder = c.onLadder || MovementSimulator.isOnLadder(cw, p.x, p.y, p.z);
        r.inWeb = c.inWeb;
        AABB to = AABB.player(p.x, p.y, p.z);
        r.liquidNear = cw.isAnyLiquid(bb.expand(0.3, 0.3, 0.3).addCoord(0, -0.6, 0)) || cw.isAnyLiquid(to.expand(0.3, 0.3, 0.3).addCoord(0, -0.6, 0));
        int below = cw.getId(MathUtil.floor(p.x), MathUtil.floor(p.y - 0.5), MathUtil.floor(p.z));
        r.onSlime = below == 165 || cw.getId(MathUtil.floor(d.x), MathUtil.floor(d.y - 0.5), MathUtil.floor(d.z)) == 165;
        r.onIce = below == 79 || below == 174;
        r.startMotionX = d.motionX;
        r.startMotionY = d.motionY;
        r.startMotionZ = d.motionZ;

        double tolerance = 0;
        if (c.inWater && cw.isFlowingWaterNear(bb)) tolerance += 0.015;
        // The motion was re-derived from a move that followed omitted (< 0.03) position ticks: up to 0.03 of
        // drift may be folded into it.
        if (d.postSkipResync) tolerance += 0.03;
        r.nearEntity = entities.collidableNear(d.worldName, bb.expand(0.5, 0.5, 0.5), d.getEntityId());
        if (r.nearEntity) tolerance += pushTolerance;
        r.tolerance = tolerance;

        List<Start> starts = new ArrayList<Start>(4);
        starts.add(new Start(d.motionX, d.motionY, d.motionZ, null, false));
        if (d.unknownTicks > 0) starts.add(new Start(0, d.motionY, 0, null, false));
        VelocityTracker.Entry required = d.velocity.required();
        for (VelocityTracker.Entry e : d.velocity.candidates()) {
            if (e.explosion) starts.add(new Start(d.motionX + e.x, d.motionY + e.y, d.motionZ + e.z, e, false));
            else starts.add(new Start(e.x, e.y, e.z, e, false));
        }
        boolean slowPossible = d.playerAttacksThisTick > 0 && (d.sprinting || d.knockbackLevel > 0 || d.velocity.hasPending());
        if (slowPossible) {
            double f = Math.pow(0.6, Math.min(4, d.playerAttacksThisTick));
            int n = starts.size();
            for (int i = 0; i < n; i++) {
                Start s = starts.get(i);
                starts.add(new Start(s.mx * f, s.my, s.mz * f, s.velocity, true));
            }
            r.attackSlowExpected = d.sprinting;
        }
        if (required != null) {
            r.velocityRequired = true;
            r.velocityX = required.x;
            r.velocityY = required.y;
            r.velocityZ = required.z;
        }

        boolean potionUncertain = now - d.potionChange < ping + 500;
        int variants = potionUncertain ? 2 : 1;
        boolean[] usingOptions = (d.usingItem || now - d.usingChanged < ping + 250) ? new boolean[]{false, true} : new boolean[]{false};

        MovementSimulator.Input input = new MovementSimulator.Input();
        MovementSimulator.Result best = new MovementSimulator.Result();
        MovementSimulator.Result tmp = resultPool.get();
        double bestOffset = Double.MAX_VALUE;
        Start bestStart = null;
        float bestForward = 0, bestStrafe = 0;
        boolean bestJump = false, bestUsing = false, bestSprint = false;
        int tested = 0;

        for (int v = 0; v < variants; v++) {
            int speedAmp = v == 0 ? d.speedAmp : d.prevSpeedAmp;
            int slowAmp = v == 0 ? d.slowAmp : d.prevSlowAmp;
            int jumpAmp = v == 0 ? d.jumpAmp : d.prevJumpAmp;
            c.moveSpeed = attributeSpeed(d.walkSpeed, speedAmp, slowAmp, false);
            c.moveSpeedSprint = attributeSpeed(d.walkSpeed, speedAmp, slowAmp, true);
            c.jumpBoost = jumpAmp + 1;
            for (Start s : starts) {
                for (boolean using : usingOptions) {
                    for (int fwd = 1; fwd >= -1; fwd--) {
                        for (int str = -1; str <= 1; str++) {
                            boolean sprint = d.sprinting && fwd == 1 && !d.sneaking && !using;
                            boolean canJump = c.onGround || c.inWater || c.inLava || (d.lastClientGround && d.ticksSinceTeleport < 3);
                            for (int j = 0; j < (canJump ? 2 : 1); j++) {
                                input.forward = fwd;
                                input.strafe = str;
                                input.jump = j == 1;
                                input.sprint = sprint;
                                input.usingItem = using;
                                cw.clearUncertain();
                                MovementSimulator.simulate(c, input, s.mx, s.my, s.mz, cw, tmp);
                                tested++;
                                double ox = tmp.x - p.x, oy = tmp.y - p.y, oz = tmp.z - p.z;
                                double off = Math.sqrt(ox * ox + oy * oy + oz * oz);
                                if (required != null) {
                                    if (s.velocity == required) r.bestWithVelocity = Math.min(r.bestWithVelocity, off);
                                    else r.bestWithoutVelocity = Math.min(r.bestWithoutVelocity, off);
                                }
                                if (usingOptions.length == 2) {
                                    if (using) r.bestUsing = Math.min(r.bestUsing, off);
                                    else r.bestNotUsing = Math.min(r.bestNotUsing, off);
                                }
                                if (slowPossible) {
                                    if (s.slowed) r.bestWithSlow = Math.min(r.bestWithSlow, off);
                                    else r.bestWithoutSlow = Math.min(r.bestWithoutSlow, off);
                                }
                                if (off < bestOffset) {
                                    bestOffset = off;
                                    copy(tmp, best);
                                    bestStart = s;
                                    bestForward = fwd;
                                    bestStrafe = str;
                                    bestJump = input.jump;
                                    bestUsing = using;
                                    bestSprint = sprint;
                                }
                            }
                        }
                    }
                }
            }
        }
        r.candidatesTested = tested;

        r.offset = bestOffset;
        r.predDx = best.x - d.x;
        r.predDy = best.y - d.y;
        r.predDz = best.z - d.z;
        r.offsetH = MathUtil.hypot(r.dx - r.predDx, r.dz - r.predDz);
        r.offsetV = Math.abs(r.dy - r.predDy);
        r.predictedGround = best.onGround;
        r.lastPredictedGround = d.simGround;
        r.collidedH = best.collidedH;
        r.collidedV = best.collidedV;
        r.forward = bestForward;
        r.strafe = bestStrafe;
        r.jumped = bestJump;
        r.usingItem = bestUsing;
        r.sprinting = bestSprint || d.sprinting;
        r.velocityUsed = bestStart != null && bestStart.velocity != null;
        r.velocityObstructed = best.collidedV || c.inWeb || best.inWebAfter || c.inWater || c.inLava || r.onLadder || r.nearEntity;

        boolean uncertain = envUncertain || best.uncertain || d.unknownTicks > 0 || d.afterReset || potionUncertain && bestOffset > 0.01;
        // Only the omitted position ticks make this move uncertain: the client stood (almost) still before it, so
        // the horizontal move can still be bounded by one simulated tick plus the omitted drift.
        r.skipBounded = d.unknownTicks > 0 && !d.afterReset && !envUncertain && !best.uncertain && !(potionUncertain && bestOffset > 0.01);
        if (uncertain) {
            r.uncertain = true;
            r.uncertainReason = d.afterReset ? "first move after teleport" : d.unknownTicks > 0 ? "skipped position ticks" : (best.uncertain ? best.uncertainReason
                    : (envUncertain ? envReason : "potion change"));
        }

        if (bestStart != null && bestStart.velocity != null) d.velocity.markUsed(bestStart.velocity);
        if (required != null && !r.velocityUsed) required.used = true; // evaluated once; never re-required
        d.lastX = d.x;
        d.lastY = d.y;
        d.lastZ = d.z;
        // after a skip resync the motion is re-derived once more from this exact single-tick move
        if (r.uncertain || d.postSkipResync || bestOffset > resyncThreshold + tolerance) {
            resyncFromDelta(d, r, p, best);
        } else {
            d.motionX = best.mx;
            d.motionY = best.my;
            d.motionZ = best.mz;
            d.x = p.x;
            d.y = p.y;
            d.z = p.z;
        }
        d.lastSimGround = d.simGround;
        d.simGround = r.uncertain ? p.onGround : best.onGround;
        d.inWebNext = best.inWebAfter;
        d.postSkipResync = d.unknownTicks > 0;
        d.unknownTicks = 0;
        d.afterReset = false;
        d.velocity.onFlying();
        if (!r.uncertain && bestOffset <= resyncThreshold + tolerance && !cw.isInsideBlock(to)) {
            d.safeX = p.x;
            d.safeY = p.y;
            d.safeZ = p.z;
            d.safeValid = true;
        }
    }

    private static void exempt(MoveResult r, String reason) {
        r.exempt = true;
        r.exemptReason = reason;
    }

    private static void resetTo(PlayerData d, double x, double y, double z, boolean ground) {
        d.lastX = d.x = x;
        d.lastY = d.y = y;
        d.lastZ = d.z = z;
        // A teleport keeps the client's motion, which is unknown here: the next move only re-synchronises.
        d.motionX = d.motionZ = 0;
        d.motionY = ground ? -0.0784000015258789D : 0;
        d.afterReset = true;
        d.simGround = ground;
        d.lastSimGround = ground;
        d.inWebNext = false;
        d.unknownTicks = 0;
        d.postSkipResync = false;
        d.safeX = x;
        d.safeY = y;
        d.safeZ = z;
        d.safeValid = true;
    }

    /**
     * Derives the motion the client must carry into the next tick from the observed movement, using the
     * environment factors of the best candidate (or plain air physics when none is available).
     */
    private static void resyncFromDelta(PlayerData d, MoveResult r, WrappedPacket p, MovementSimulator.Result env) {
        // After omitted position ticks the client moved less than 0.03 blocks in total before this tick, so
        // (almost) the whole delta belongs to the last tick; the remaining drift is covered by postSkipResync.
        double dx = p.x - d.x, dy = p.y - d.y, dz = p.z - d.z;
        double hf = 0.91, vf = 0.9800000190734863D, g = 0.08;
        boolean liquidOrder = false;
        if (env != null) {
            if (env.collidedX) dx = 0;
            if (env.collidedZ) dz = 0;
            if (env.collidedV) dy = 0;
            hf = env.horizontalFactor;
            vf = env.verticalFactor;
            g = env.gravity;
            liquidOrder = env.liquidOrder;
        }
        if (liquidOrder) {
            d.motionY = dy * vf - g;
        } else {
            d.motionY = (dy - g) * vf;
        }
        d.motionX = dx * hf;
        d.motionZ = dz * hf;
        d.lastX = d.x;
        d.lastY = d.y;
        d.lastZ = d.z;
        d.x = p.x;
        d.y = p.y;
        d.z = p.z;
        if (env == null) {
            d.lastSimGround = d.simGround;
            d.simGround = p.onGround;
            d.unknownTicks = 0;
            d.postSkipResync = false;
            d.safeX = p.x;
            d.safeY = p.y;
            d.safeZ = p.z;
            d.safeValid = true;
        }
    }

    private static void copy(MovementSimulator.Result a, MovementSimulator.Result b) {
        b.x = a.x;
        b.y = a.y;
        b.z = a.z;
        b.mx = a.mx;
        b.my = a.my;
        b.mz = a.mz;
        b.onGround = a.onGround;
        b.collidedH = a.collidedH;
        b.collidedV = a.collidedV;
        b.collidedX = a.collidedX;
        b.collidedZ = a.collidedZ;
        b.inWebAfter = a.inWebAfter;
        b.horizontalFactor = a.horizontalFactor;
        b.verticalFactor = a.verticalFactor;
        b.gravity = a.gravity;
        b.liquidOrder = a.liquidOrder;
        b.ladderClamp = a.ladderClamp;
        b.uncertain = a.uncertain;
        b.uncertainReason = a.uncertainReason;
    }

    /**
     * Vanilla movement speed attribute: base = walkSpeed / 2, sprint (+30%), speed (+20%/level) and
     * slowness (-15%/level) are all "multiply total" (operation 2) modifiers.
     */
    public static float attributeSpeed(float bukkitWalkSpeed, int speedAmp, int slowAmp, boolean sprint) {
        double v = (double) (bukkitWalkSpeed / 2.0F);
        if (sprint) v *= 1.0D + 0.30000001192092896D;
        if (speedAmp >= 0) v *= 1.0D + 0.20000000298023224D * (speedAmp + 1);
        if (slowAmp >= 0) v *= 1.0D + -0.15000000596046448D * (slowAmp + 1);
        if (v < 0) v = 0;
        return (float) v;
    }
}
