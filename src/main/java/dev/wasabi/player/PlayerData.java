package dev.wasabi.player;

import dev.wasabi.packet.OutPacket;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.prediction.CollisionWorld;
import dev.wasabi.prediction.MovementSimulator;
import dev.wasabi.prediction.SensitivityResolver;
import dev.wasabi.prediction.TeleportTracker;
import dev.wasabi.prediction.VelocityTracker;
import dev.wasabi.storage.Records.PlayerProfile;
import dev.wasabi.violation.FlagEntry;
import dev.wasabi.violation.ViolationRecord;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * All per-player state.
 * <p>
 * <b>Threading model.</b>
 * <ul>
 *   <li>Packet state (positions, prediction, trackers, check states) is mutated on the player's Netty event loop
 *       while holding {@code synchronized (data)}; main-thread code that touches it also synchronises on the data.</li>
 *   <li>"Sync" fields (game mode, potions, inventory snapshot...) are written by the main thread and read by packet
 *       threads; they are volatile.</li>
 *   <li>Violation records and flag history are main-thread only.</li>
 * </ul>
 */
public final class PlayerData {

    private final UUID uuid;
    private final String name;
    private volatile Player player;
    private volatile int entityId;
    private volatile Object channel;
    public final long joinTime = System.currentTimeMillis();
    public volatile boolean quit;
    public volatile PlayerProfile profile;

    public volatile int gameMode;          // 0 survival, 1 creative, 2 adventure, 3 spectator
    public volatile boolean allowFlight, serverFlying, insideVehicle, dead, sleeping;
    public volatile long abilitiesChange, vehicleChange, gameModeChange;
    public volatile float walkSpeed = 0.2F;
    public volatile long walkSpeedChange;
    public volatile int speedAmp = -1, slowAmp = -1, jumpAmp = -1, hasteAmp = -1, fatigueAmp = -1;
    public volatile int prevSpeedAmp = -1, prevSlowAmp = -1, prevJumpAmp = -1;
    public volatile long potionChange;
    public volatile int depthStrider;
    public volatile boolean aquaAffinity;
    public volatile int foodLevel = 20;
    /** When the food level last changed (ms), and whether the player has blindness (sync fields). */
    public volatile long foodChange;
    public volatile boolean blind;
    public volatile boolean hasArrows;
    public volatile int knockbackLevel;
    /** Hotbar snapshot: item id and efficiency level per slot. Replaced atomically. */
    public volatile int[] hotbarIds = new int[9], hotbarEfficiency = new int[9];
    public volatile String worldName;
    public volatile int serverPing;
    public volatile int openContainerSize = -1;
    public volatile double health = 20;
    public volatile long lastRespawn;
    public volatile long lastWorldChange;

    // bypass permissions resolved on the main thread (index = check id)
    private volatile boolean[] bypass = new boolean[0];
    public volatile boolean globalBypass;

    public final WrappedPacket packet = new WrappedPacket();
    public final OutPacket outPacket = new OutPacket();
    public final CollisionWorld collision = new CollisionWorld();
    public final MovementSimulator.Context simContext = new MovementSimulator.Context();
    public final VelocityTracker velocity = new VelocityTracker();
    public final TeleportTracker teleports = new TeleportTracker();
    public final SensitivityResolver sensitivity = new SensitivityResolver();
    public final dev.wasabi.prediction.MoveResult move = new dev.wasabi.prediction.MoveResult();
    public final MovementLog movementLog = new MovementLog();

    // KillAura bot test (guarded by this object's lock; written by the bot manager, read by the packet thread)
    /** Entity id of the active test bot, or -1. */
    public int botEntityId = -1;
    public int botHits, botBlindHits;
    public double botClosestAngle = 180;
    /** Recent bot positions {time, x, y, z} for lag compensation (ring of 20). */
    public final double[][] botTrail = new double[20][4];
    public int botTrailHead;
    /** Combat mitigation: until when, and the share of hits to cancel (0-1). */
    public volatile long mitigateUntil;
    public volatile double mitigateLevel;
    /** True while the player bypasses checks only because they are an operator (bypass.operators). */
    public volatile boolean operatorBypass;
    /** True while this (staff) player watches a replay. */
    public volatile boolean watchingReplay;
    public int floodCount, floodPeak;
    public long floodWindowStart;
    public final int[] typeCounts = new int[dev.wasabi.packet.PacketType.values().length];

    public boolean positionInitialized;
    public double x, y, z, lastX, lastY, lastZ;
    public float yaw, pitch, lastYaw, lastPitch;
    public float deltaYaw, deltaPitch, lastDeltaYaw, lastDeltaPitch;
    public boolean clientGround, lastClientGround;
    public double motionX, motionY, motionZ;
    public boolean simGround, lastSimGround;
    public boolean inWebNext;
    public int unknownTicks;
    /** The current motion was re-derived after omitted position ticks (one tick of extra tolerance). */
    public boolean postSkipResync;
    /** Position was reset (teleport / join); the next move only re-synchronises the motion. */
    public boolean afterReset;
    public int flyingCount;
    public long lastFlying, lastFlyingInterval;
    /** System.nanoTime() of the latest and previous flying packet (precise timing for post-attack detection). */
    public long lastFlyingNano, prevFlyingNano;
    public int ticksSinceTeleport = 100, ticksSinceJoin;
    public int ticksSinceRespawn = 100;
    public boolean clientFlying;
    public boolean sprinting, sneaking;
    public int heldSlot;
    public boolean usingItem;
    public int usingItemId;
    public long usingSince;
    public int usingSinceFlying;
    public long usingChanged;
    /** Server-side sword block state, synced every tick on the main thread (cleared when the held item changes). */
    public volatile boolean serverBlocking;
    /** wasabi.ml.legit: this player's fights are recorded as legit training data. */
    public volatile boolean mlTrusted;
    /** Never share this player's fight windows with the Wasabi network ({@code wasabi.ml.noshare}). */
    public volatile boolean mlNoShare;
    /** Latest CombatModel window score (0-1), NaN before the first scored window. */
    public volatile double lastModelScore = Double.NaN;
    /** Lag-compensated result of the latest evaluated attack (Live Fight Inspector). */
    public volatile double lastHitReach = Double.NaN, lastHitAngle = Double.NaN;
    public volatile boolean lastHitRay;
    public volatile long lastHitTime;
    /** Time of the latest non-experimental flag (server calibration counts only clean players). */
    public volatile long lastRealFlag;
    /** Signature code already announced to staff as matching a banned player (main thread). */
    public String announcedSignature;
    /** Client protocol from ViaVersion (47 = 1.8.x); 1.9+ clients send packets in a different order and pace. */
    public volatile int protocol = 47;

    /** True for real 1.8.x clients, the only ones the 1.8 packet-order rules apply to. */
    public boolean legacyClient() {
        return protocol <= 47;
    }
    public volatile long serverBlockingChange;

    // per-tick action bookkeeping (reset after each flying)
    public int swingsThisTick, attacksThisTick, playerAttacksThisTick, placesThisTick, digsThisTick, clicksThisTick;
    public int lastAttackedEntity = -1;
    public long lastAttackTime;
    public int lastAttackFlying = -1000;
    public final List<PendingAttack> pendingAttacks = new ArrayList<PendingAttack>(4);

    public boolean digging;
    public int digX, digY, digZ;
    public double digProgress;
    public int digStartFlying;
    public long digStartTime;

    // windows / inventory
    public int openWindowId;
    public int previousWindowId;
    public long windowChangeTime;
    public long lastWindowClick;

    public volatile String brand;
    public volatile long brandTime;
    public volatile boolean settingsReceived;
    public volatile String locale;
    public volatile int viewDistance;
    public volatile int skinParts = -1;

    // latency (transaction-based and keep-alive based)
    private short nextTransaction = -1;
    private final ArrayDeque<long[]> pendingTransactions = new ArrayDeque<long[]>();
    public volatile int transactionPing;
    public volatile int lastTransactionPing;
    public volatile long lastTransactionReply;
    public volatile int transactionJitter;
    /** Snapshot time (ms) of the entity positions confirmed by the newest answered tick transaction. */
    public volatile long confirmedSnapshot;
    /** Wasabi transactions the client skipped or answered out of order (a vanilla client never does). */
    public volatile int transactionSkips;
    private final ArrayDeque<long[]> pendingKeepAlives = new ArrayDeque<long[]>();
    public volatile int keepAlivePing;

    // setbacks (written under lock, consumed on main thread)
    public volatile boolean setbackPending;
    public double safeX, safeY, safeZ;
    public boolean safeValid;
    public volatile long lastSetback;

    // per-check state (index = check id)
    private Object[] checkStates = new Object[64];

    private ViolationRecord[] violations = new ViolationRecord[64];
    public final ArrayDeque<FlagEntry> history = new ArrayDeque<FlagEntry>();
    public boolean alertsEnabled = true;
    public boolean verboseEnabled;
    public volatile boolean frozen;
    public volatile boolean kicking;
    public long sessionFlags;

    public PlayerData(Player player) {
        this.uuid = player.getUniqueId();
        this.name = player.getName();
        this.player = player;
        this.entityId = player.getEntityId();
        this.worldName = player.getWorld().getName();
    }

    public UUID getUuid() {
        return uuid;
    }

    public String getName() {
        return name;
    }

    /** Bukkit player handle. Only use its API on the main thread. */
    public Player getPlayer() {
        return player;
    }

    public int getEntityId() {
        return entityId;
    }

    public void refreshEntityId() {
        Player p = player;
        if (p != null) entityId = p.getEntityId();
    }

    public Object getChannel() {
        return channel;
    }

    public void setChannel(Object channel) {
        this.channel = channel;
    }

    public void setBypass(boolean[] bypass, boolean global) {
        this.bypass = bypass;
        this.globalBypass = global;
    }

    public boolean isBypassing(int checkId) {
        if (globalBypass) return true;
        boolean[] b = bypass;
        return checkId >= 0 && checkId < b.length && b[checkId];
    }

    public Object getCheckState(int id) {
        Object[] s = checkStates;
        return id < s.length ? s[id] : null;
    }

    public void setCheckState(int id, Object state) {
        if (id >= checkStates.length) {
            Object[] grown = new Object[Math.max(id + 16, checkStates.length * 2)];
            System.arraycopy(checkStates, 0, grown, 0, checkStates.length);
            checkStates = grown;
        }
        checkStates[id] = state;
    }

    public ViolationRecord violation(int checkId, String checkName) {
        if (checkId >= violations.length) {
            ViolationRecord[] grown = new ViolationRecord[Math.max(checkId + 16, violations.length * 2)];
            System.arraycopy(violations, 0, grown, 0, violations.length);
            violations = grown;
        }
        ViolationRecord r = violations[checkId];
        if (r == null) violations[checkId] = r = new ViolationRecord(checkName);
        return r;
    }

    public ViolationRecord violationIfPresent(int checkId) {
        return checkId < violations.length ? violations[checkId] : null;
    }

    public ViolationRecord[] violations() {
        return violations;
    }

    public double totalViolations() {
        double t = 0;
        for (ViolationRecord r : violations) if (r != null) t += r.vl;
        return t;
    }

    /** Allocates the next transaction id (negative, never colliding with vanilla inventory transactions). */
    public synchronized short nextTransactionId(long now) {
        return nextTransactionId(now, 0);
    }

    /**
     * Allocates a transaction id tied to an entity snapshot time. Must be called on the connection's event loop
     * right before the packet is written, so ids leave in allocation order (the order check relies on it).
     */
    public synchronized short nextTransactionId(long now, long snapshot) {
        short id = nextTransaction;
        nextTransaction--;
        if (nextTransaction > -1 || nextTransaction < -30000) nextTransaction = -1;
        pendingTransactions.add(new long[]{id, now, snapshot});
        if (pendingTransactions.size() > 400) pendingTransactions.pollFirst();
        return id;
    }

    /** @return true if the id belonged to Wasabi (and the reply was consumed). */
    public synchronized boolean onTransactionReply(short id, long now) {
        if (id >= 0) return false;
        boolean found = false;
        for (long[] p : pendingTransactions) {
            if (p[0] == id) {
                found = true;
                break;
            }
        }
        if (!found) return id < 0 && id >= -30000;
        int skipped = 0;
        while (!pendingTransactions.isEmpty()) {
            long[] p = pendingTransactions.pollFirst();
            if (p[0] != id) {
                skipped++;
                continue;
            }
            if (skipped > 0) transactionSkips += skipped;
            if (p[2] > 0) confirmedSnapshot = p[2];
            {
                int rtt = (int) (now - p[1]);
                lastTransactionPing = transactionPing;
                transactionPing = rtt;
                transactionJitter = (int) (transactionJitter * 0.8 + Math.abs(rtt - lastTransactionPing) * 0.2);
                lastTransactionReply = now;
                velocity.onTransaction(id);
                break;
            }
        }
        return true;
    }

    /** Snapshot time of the oldest unanswered tick transaction, or 0. */
    public synchronized long firstPendingSnapshot() {
        for (long[] p : pendingTransactions) if (p[2] > 0) return p[2];
        return 0;
    }

    public synchronized long oldestPendingTransactionAge(long now) {
        long[] p = pendingTransactions.peekFirst();
        return p == null ? 0 : now - p[1];
    }

    public synchronized void onKeepAliveSent(int id, long now) {
        pendingKeepAlives.add(new long[]{id, now});
        if (pendingKeepAlives.size() > 20) pendingKeepAlives.pollFirst();
    }

    /** True if a keep-alive with this id was sent and not answered yet (does not consume it). */
    public synchronized boolean isPendingKeepAlive(int id) {
        for (long[] p : pendingKeepAlives) if (p[0] == id) return true;
        return false;
    }

    /** Milliseconds since the keep-alive with this id was sent, or -1. */
    public synchronized long keepAliveAge(int id, long now) {
        for (long[] p : pendingKeepAlives) if (p[0] == id) return now - p[1];
        return -1;
    }

    /** @return -1 if the id was never sent (spoofed), otherwise the round trip time. */
    public synchronized int onKeepAliveReply(int id, long now) {
        while (!pendingKeepAlives.isEmpty()) {
            long[] p = pendingKeepAlives.pollFirst();
            if (p[0] == id) {
                keepAlivePing = (int) (now - p[1]);
                return keepAlivePing;
            }
        }
        return -1;
    }

    /** Best estimate of the real round trip latency in milliseconds. */
    public int ping() {
        int t = transactionPing;
        return t > 0 ? t : Math.max(0, serverPing);
    }

    public double eyeHeight() {
        return sneaking ? 1.54 : 1.62;
    }

    public boolean isCreativeOrSpectator() {
        return gameMode == 1 || gameMode == 3;
    }

    public void resetTickCounters() {
        swingsThisTick = 0;
        attacksThisTick = 0;
        playerAttacksThisTick = 0;
        placesThisTick = 0;
        digsThisTick = 0;
        clicksThisTick = 0;
    }

    /** An attack waiting to be evaluated with the rotation of the following movement packet. */
    public static final class PendingAttack {
        public final int target;
        public final long time;
        public final double x, y, z;
        public final float yaw, pitch;
        public final boolean sneaking;
        public final boolean swung;
        public final long sinceFlying;
        /** System.nanoTime() when the attack packet was handled. */
        public long nano;
        /** Server snapshot time (ms) of the newest entity positions the client had confirmed when it attacked, or 0. */
        public long confirmedSnapshot;
        /** Snapshot time of the first transaction it had not answered yet (positions it may already have), or 0. */
        public long nextSnapshot;

        public PendingAttack(int target, long time, double x, double y, double z, float yaw, float pitch,
                             boolean sneaking, boolean swung, long sinceFlying) {
            this.target = target;
            this.time = time;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.sneaking = sneaking;
            this.swung = swung;
            this.sinceFlying = sinceFlying;
        }
    }

    public void setPlayer(Player player) {
        this.player = player;
    }
}
