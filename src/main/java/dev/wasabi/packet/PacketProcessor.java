package dev.wasabi.packet;

import dev.wasabi.util.MathUtil;

import dev.wasabi.Wasabi;
import dev.wasabi.player.MovementLog;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Items;

/**
 * Turns raw packets into Wasabi state and drives the detection pipeline:
 * <ol>
 *   <li>parse the packet into the player's reusable {@link WrappedPacket};</li>
 *   <li>dispatch it to packet checks (which may cancel it);</li>
 *   <li>update tracked state (sprint, sneak, item use, digging, windows, latency...);</li>
 *   <li>for movement packets: run the prediction engine, evaluate pending attacks, dispatch movement checks.</li>
 * </ol>
 * Runs on the player's Netty event loop. All PlayerData mutation happens inside {@code synchronized (data)}.
 */
public final class PacketProcessor implements PacketInjector.Handler {

    private final Wasabi plugin;
    private final ThreadLocal<PacketReader> readers;

    public PacketProcessor(final Wasabi plugin) {
        this.plugin = plugin;
        this.readers = new ThreadLocal<PacketReader>() {
            @Override
            protected PacketReader initialValue() {
                return new PacketReader(plugin.getConfiguration().integer("checks.packet.crashexploits.options.max-nbt-complexity", 4096),
                        plugin.getConfiguration().integer("checks.packet.crashexploits.options.max-nbt-depth", 24));
            }
        };
    }

    @Override
    public boolean inbound(PlayerData d, Object raw, Object channel) {
        if (d.quit) return true;
        PacketType t = PacketType.of(raw.getClass());
        long now = System.currentTimeMillis();
        synchronized (d) {
            // cheap flood accounting before any parsing
            if (now - d.floodWindowStart >= 1000) {
                d.floodPeak = Math.max(d.floodPeak, d.floodCount);
                d.floodCount = 0;
                d.floodWindowStart = now;
                java.util.Arrays.fill(d.typeCounts, 0);
            }
            d.floodCount++;
            d.typeCounts[t.ordinal()]++;
            int hard = plugin.getConfiguration().integer("checks.packet.packetflood.options.hard-limit-per-second", 1500);
            if (hard > 0 && d.floodCount > hard) {
                if (d.floodCount == hard + 1) {
                    plugin.getPunishments().emergencyKick(d, "Packet flood (" + d.floodCount + "/s)", "PacketFlood");
                }
                return false;
            }
            if (t == PacketType.UNKNOWN) return true;

            WrappedPacket w = d.packet;
            w.reset(t, raw, now);
            try {
                readers.get().read(raw, w);
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLog().error("Could not parse " + raw.getClass().getSimpleName() + " from " + d.getName(), e);
                return true;
            }

            if (t == PacketType.TRANSACTION && w.windowId == 0 && w.actionNumber < 0) {
                boolean ours = d.onTransactionReply(w.actionNumber, now);
                if (ours) {
                    plugin.getDetection().dispatchPacket(d, w);
                    return false; // Wasabi's own latency probe: never forwarded to the server
                }
            }

            if (t == PacketType.USE_ENTITY && d.watchingReplay) {
                return false; // staff hitting replay ghosts (client-side fakes): never a real interaction
            }
            if (t == PacketType.USE_ENTITY && d.botEntityId != -1 && w.entityId == d.botEntityId) {
                if ("ATTACK".equals(w.action)) botHit(d, now);
                return false; // the bot only exists on this client; the server must never see the interaction
            }
            plugin.getDetection().dispatchPacket(d, w);
            if (w.cancelled) return false;
            if (t == PacketType.FLYING && !validFlying(w)) {
                // Never let non-finite / absurd coordinates reach the simulator or the server, even when the
                // InvalidPosition check is disabled (it is the one that flags this).
                return false;
            }
            update(d, w, now);
            return !w.cancelled;
        }
    }

    /**
     * An attack on the hidden test bot. Counted as "blind" when every bot position the client could have been
     * seeing (the last ping + 150 ms of the bot's trail) was outside the configured field of view.
     */
    private void botHit(PlayerData d, long now) {
        d.botHits++;
        double eyeY = d.y + d.eyeHeight();
        double[] look = dev.wasabi.detection.AttackContext.look(d.yaw, d.pitch);
        long window = d.ping() + 150L;
        double best = 180;
        for (double[] p : d.botTrail) {
            if (p[0] == 0 || now - p[0] > window) continue;
            double dx = p[1] - d.x, dy = (p[2] + 1.0) - eyeY, dz = p[3] - d.z;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len < 1.0E-6) continue;
            double cos = (dx * look[0] + dy * look[1] + dz * look[2]) / len;
            best = Math.min(best, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos)))));
        }
        d.botClosestAngle = Math.min(d.botClosestAngle, best);
        double fov = plugin.getConfiguration().num("checks.combat.aurabot.options.fov-degrees", 90);
        if (best > fov) d.botBlindHits++;
    }

    /** Tells staff which client a player joined with. The brand is self-reported: information, not proof. */
    private void announceBrand(final PlayerData d) {
        if (!plugin.getConfiguration().bool("alerts.client-brand.notify", true)) return;
        final String brand = d.brand.length() > 40 ? d.brand.substring(0, 40) + "..." : d.brand;
        plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
            @Override
            public void run() {
                String fmt = plugin.getConfiguration().str("alerts.client-brand.format", "{brand} {m}{arrow} {v}%player% {t}joined using {a}%brand%");
                plugin.getAlerts().staffMessage(dev.wasabi.util.Style.fmt(fmt.replace("%player%", d.getName())
                        .replace("%brand%", dev.wasabi.util.Text.sanitize(brand))), false);
            }
        });
    }

        /** Coordinates within the world border limit and finite rotations. */
    public static boolean validFlying(WrappedPacket w) {
        if (w.hasPos) {
            if (!MathUtil.isFinite(w.x) || !MathUtil.isFinite(w.y) || !MathUtil.isFinite(w.z)) return false;
            if (Math.abs(w.x) > 3.0E7 || Math.abs(w.z) > 3.0E7 || Math.abs(w.y) > 1.0E9) return false;
        }
        if (w.hasLook) {
            if (!MathUtil.isFinite(w.yaw) || !MathUtil.isFinite(w.pitch)) return false;
        }
        return true;
    }

    private void update(PlayerData d, WrappedPacket w, long now) {
        switch (w.type) {
            case FLYING:
                handleFlying(d, w, now);
                break;
            case USE_ENTITY:
                if ("ATTACK".equals(w.action)) {
                    d.attacksThisTick++;
                    EntityTracker.Tracked target = plugin.getEntityTracker().get(w.entityId);
                    if (target != null && target.player) d.playerAttacksThisTick++;
                    PlayerData.PendingAttack pa = new PlayerData.PendingAttack(w.entityId, now, d.x, d.y, d.z, d.yaw, d.pitch,
                            d.sneaking, d.swingsThisTick > 0, now - d.lastFlying);
                    pa.nano = System.nanoTime();
                    pa.confirmedSnapshot = d.confirmedSnapshot;
                    pa.nextSnapshot = d.firstPendingSnapshot();
                    d.pendingAttacks.add(pa);
                    d.lastAttackedEntity = w.entityId;
                    d.lastAttackTime = now;
                    d.lastAttackFlying = d.flyingCount;
                }
                break;
            case ARM_ANIMATION:
                d.swingsThisTick++;
                break;
            case BLOCK_DIG:
                if ("START_DESTROY_BLOCK".equals(w.action)) {
                    d.digging = true;
                    d.digX = w.blockX;
                    d.digY = w.blockY;
                    d.digZ = w.blockZ;
                    d.digProgress = 0;
                    d.digStartFlying = d.flyingCount;
                    d.digStartTime = now;
                    d.digsThisTick++;
                } else if ("ABORT_DESTROY_BLOCK".equals(w.action) || "STOP_DESTROY_BLOCK".equals(w.action)) {
                    d.digging = false;
                    if ("STOP_DESTROY_BLOCK".equals(w.action)) d.digsThisTick++;
                } else if ("RELEASE_USE_ITEM".equals(w.action)) {
                    if (d.usingItem) d.usingChanged = now;
                    d.usingItem = false;
                }
                break;
            case BLOCK_PLACE:
                if (w.face == 255) {
                    if (w.hasItem && Items.startsUsing(w.itemId, w.itemData, d.foodLevel, d.gameMode == 1, d.hasArrows)) {
                        if (!d.usingItem) {
                            d.usingChanged = now;
                            d.usingSince = now;
                            d.usingSinceFlying = d.flyingCount;
                        }
                        d.usingItem = true;
                        d.usingItemId = w.itemId;
                    }
                } else {
                    d.placesThisTick++;
                }
                break;
            case ENTITY_ACTION:
                if ("START_SPRINTING".equals(w.action)) d.sprinting = true;
                else if ("STOP_SPRINTING".equals(w.action)) d.sprinting = false;
                else if ("START_SNEAKING".equals(w.action)) d.sneaking = true;
                else if ("STOP_SNEAKING".equals(w.action)) d.sneaking = false;
                break;
            case HELD_ITEM_SLOT:
                if (w.slot >= 0 && w.slot < 9) {
                    d.heldSlot = w.slot;
                    if (d.usingItem) {
                        d.usingItem = false;
                        d.usingChanged = now;
                    }
                }
                break;
            case KEEP_ALIVE:
                d.onKeepAliveReply(w.intValue, now);
                break;
            case WINDOW_CLICK:
                d.clicksThisTick++;
                d.lastWindowClick = now;
                break;
            case CLOSE_WINDOW:
                d.previousWindowId = d.openWindowId;
                d.openWindowId = 0;
                d.windowChangeTime = now;
                break;
            case CUSTOM_PAYLOAD:
                if (w.brand != null) {
                    boolean first = d.brand == null;
                    d.brand = w.brand.replaceAll("[^\\x20-\\x7E]", "?");
                    d.brandTime = now;
                    if (first) announceBrand(d);
                }
                break;
            case SETTINGS:
                d.settingsReceived = true;
                d.locale = w.text;
                d.viewDistance = w.viewDistance;
                d.skinParts = w.skinParts;
                break;
            case ABILITIES:
                d.clientFlying = w.abilityFlying;
                break;
            case CLIENT_COMMAND:
                if ("PERFORM_RESPAWN".equals(w.action)) d.ticksSinceRespawn = 0;
                break;
            default:
                break;
        }
    }

    private void handleFlying(PlayerData d, WrappedPacket w, long now) {
        d.flyingCount++;
        d.lastFlyingInterval = d.lastFlying == 0 ? 50 : now - d.lastFlying;
        d.lastFlying = now;
        d.prevFlyingNano = d.lastFlyingNano;
        d.lastFlyingNano = System.nanoTime();
        MoveResult r = d.move;
        plugin.getEngine().process(d, w, r, now);
        {   // every movement packet, so swings and attacks while standing still are kept for replays
            int act = (d.swingsThisTick > 0 ? MovementLog.SWING : 0) | (d.sneaking ? MovementLog.SNEAK : 0)
                    | (d.sprinting ? MovementLog.SPRINT : 0) | (d.attacksThisTick > 0 ? MovementLog.ATTACK : 0);
            if (d.positionInitialized) {
                d.movementLog.add(now, r.toX, r.toY, r.toZ, d.yaw, d.pitch, w.onGround, r.exempt ? 0 : r.offset, r.exempt, r.uncertain, act,
                        d.attacksThisTick > 0 ? d.lastAttackedEntity : -1);
                if (!r.exempt && !r.uncertain && plugin.getCalibration() != null) plugin.getCalibration().record("move-offset", r.offsetH, d);
            }
        }
        plugin.getDetection().evaluateAttacks(d);
        plugin.getDetection().dispatchMove(d, r);
        // 1.8 clients finish eating / drinking after 32 ticks on their own
        if (d.usingItem && Items.isFoodOrDrink(d.usingItemId, 0) && d.flyingCount - d.usingSinceFlying > 34) {
            d.usingItem = false;
            d.usingChanged = now;
        }
        d.resetTickCounters();
    }

    @Override
    public void outbound(PlayerData d, Object raw, PacketInjector.ExtraWriter writer) {
        PacketType t = PacketType.of(raw.getClass());
        if (!t.isOutbound()) return;
        long now = System.currentTimeMillis();
        synchronized (d) {
            OutPacket o = d.outPacket;
            o.type = t;
            o.time = now;
            try {
                readers.get().readOut(raw, o);
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLog().error("Could not parse outbound " + raw.getClass().getSimpleName(), e);
                return;
            }
            switch (t) {
                case OUT_VELOCITY:
                    if (o.entityId == d.getEntityId()) {
                        short id = d.nextTransactionId(now);
                        try {
                            writer.write(NMS.newTransaction(0, id, false));
                        } catch (ReflectiveOperationException e) {
                            plugin.getLog().error("Could not create transaction packet", e);
                        }
                        d.velocity.add(o.vx, o.vy, o.vz, false, id, now);
                    }
                    break;
                case OUT_EXPLOSION:
                    if (o.vx != 0 || o.vy != 0 || o.vz != 0) {
                        short id = d.nextTransactionId(now);
                        try {
                            writer.write(NMS.newTransaction(0, id, false));
                        } catch (ReflectiveOperationException e) {
                            plugin.getLog().error("Could not create transaction packet", e);
                        }
                        d.velocity.add(o.vx, o.vy, o.vz, true, id, now);
                    }
                    break;
                case OUT_POSITION: {
                    double x = o.relX ? d.x + o.x : o.x;
                    double y = o.relY ? d.y + o.y : o.y;
                    double z = o.relZ ? d.z + o.z : o.z;
                    d.teleports.add(x, y, z, o.relX || o.relY || o.relZ, now);
                    break;
                }
                case OUT_KEEP_ALIVE:
                    d.onKeepAliveSent(o.intValue, now);
                    break;
                case OUT_OPEN_WINDOW:
                    d.previousWindowId = d.openWindowId;
                    d.openWindowId = o.windowId;
                    d.windowChangeTime = now;
                    break;
                case OUT_CLOSE_WINDOW:
                    d.previousWindowId = d.openWindowId;
                    d.openWindowId = 0;
                    d.windowChangeTime = now;
                    break;
                case OUT_RESPAWN:
                    d.ticksSinceRespawn = 0;
                    d.positionInitialized = false;
                    // the client creates a new player entity: its sprint / sneak / item-use state starts fresh
                    d.sprinting = false;
                    d.sneaking = false;
                    d.usingItem = false;
                    d.velocity.clear();
                    d.teleports.clear();
                    break;
                case OUT_BLOCK_CHANGE:
                    if (d.worldName != null) plugin.getWorldTracker().markChanged(d.worldName, o.blockX, o.blockY, o.blockZ);
                    break;
                default:
                    break;
            }
        }
    }
}
