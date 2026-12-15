package dev.wasabi.prediction;

/**
 * Outcome of processing one movement packet. Reused per player; valid only during the listener call.
 */
public final class MoveResult {

    public boolean hasPos, hasLook;
    /** Prediction was not run (teleport confirmation, flying, vehicle, join grace...). */
    public boolean exempt;
    public String exemptReason;
    /** Prediction ran but the environment was not fully known; checks must not flag on precision. */
    public boolean uncertain;
    /** Uncertain only because of omitted position ticks; a horizontal bound still applies. */
    public boolean skipBounded;
    public String uncertainReason;
    public boolean teleportConfirmed;

    public double fromX, fromY, fromZ, toX, toY, toZ;
    public double dx, dy, dz, distH;
    public float yaw, pitch, deltaYaw, deltaPitch;

    /** Best candidate. */
    public double offset, offsetH, offsetV;
    public double predDx, predDy, predDz;
    /** Extra tolerance allowed this tick (flowing water, entity pushing, skipped ticks). */
    public double tolerance;

    public boolean clientGround, lastClientGround;
    public boolean predictedGround, lastPredictedGround;
    public boolean collidedH, collidedV;
    public boolean inWater, inLava, onLadder, inWeb, liquidNear, onSlime, onIce, nearEntity;
    public boolean jumped, sprinting, sneaking, usingItem;
    public float forward, strafe;
    public double startMotionX, startMotionY, startMotionZ;

    public boolean velocityRequired, velocityUsed;
    public double velocityX, velocityY, velocityZ;
    /** offset of best candidate without the required velocity minus offset with it (positive = ignored KB fits better). */
    public double bestWithVelocity = Double.MAX_VALUE, bestWithoutVelocity = Double.MAX_VALUE;
    public boolean velocityObstructed;

    // attack slow-down (sprint hits)
    public boolean attackSlowExpected;
    public double bestWithSlow = Double.MAX_VALUE, bestWithoutSlow = Double.MAX_VALUE;
    // item use (NoSlow): best offset assuming the client uses its item vs. assuming it does not; MAX when not tested
    public double bestUsing = Double.MAX_VALUE, bestNotUsing = Double.MAX_VALUE;

    public int ticksSinceTeleport, ticksSinceJoin, ticksSinceVelocity, unknownTicks;
    public int candidatesTested;

    public void reset() {
        hasPos = hasLook = exempt = uncertain = skipBounded = teleportConfirmed = false;
        exemptReason = uncertainReason = null;
        dx = dy = dz = distH = 0;
        offset = offsetH = offsetV = 0;
        predDx = predDy = predDz = 0;
        tolerance = 0;
        collidedH = collidedV = false;
        inWater = inLava = onLadder = inWeb = liquidNear = onSlime = onIce = nearEntity = false;
        jumped = sprinting = sneaking = usingItem = false;
        forward = strafe = 0;
        velocityRequired = velocityUsed = velocityObstructed = false;
        velocityX = velocityY = velocityZ = 0;
        bestWithVelocity = bestWithoutVelocity = Double.MAX_VALUE;
        attackSlowExpected = false;
        bestWithSlow = bestWithoutSlow = Double.MAX_VALUE;
        bestUsing = bestNotUsing = Double.MAX_VALUE;
        candidatesTested = 0;
    }

    /** True if precise movement checks may evaluate this result. */
    public boolean isPredictable() {
        return hasPos && !exempt && !uncertain;
    }
}
