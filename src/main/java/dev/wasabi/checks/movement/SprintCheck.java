package dev.wasabi.checks.movement;

import dev.wasabi.detection.Buffer;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Sprinting when the 1.8.9 client cannot. EntityPlayerSP only starts sprinting with more than 6 food (or flight
 * allowed), without blindness, while not sneaking (sneaking scales forward input to 0.3, below the 0.8 needed) and
 * not using an item, and it stops sprinting the tick one of those stops being true. Sprint modules with "hunger",
 * "omni" or "keep" options break these rules. Changes from the server (food, potions) get a grace period of the
 * player's ping plus {@code grace-ms}, because the client only knows about them once the packet arrives.
 * <p>
 * Reset (D): {@code onUpdateWalkingPlayer} compares the sprint state with the last one sent once per tick, so a 1.8
 * client sends at most one sprint toggle between two movement packets. Two toggles in the same tick, sent within a
 * few milliseconds, are W-tap / SuperKnockback / keep-sprint modules resetting the sprint around a hit.
 */
public final class SprintCheck extends Check implements PacketCheck {

    private static final class State {
        final Buffer start = new Buffer();
        final Buffer reset = new Buffer();
        int sneakSprintTicks, hungerSprintTicks;
        int togglesThisTick;
        long lastToggle;
    }

    public SprintCheck() {
        super("Sprint", CheckCategory.MOVEMENT, "Sprinting when the client cannot, or resetting sprint inside a tick", false);
        type('A', "Start", "Starting to sprint while hungry, blind, sneaking or using an item");
        type('B', "Sneak", "Keeping a sprint while sneaking");
        type('C', "Hunger", "Keeping a sprint with 6 food or less");
        type('D', "Reset", "Two sprint toggles in one tick (W-tap / SuperKnockback modules)");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    private void reset(PlayerData d, WrappedPacket p) {
        State s = state(d);
        if (p.type == PacketType.FLYING) {
            if (s.togglesThisTick < 2) s.reset.decay(0.02);
            s.togglesThisTick = 0;
            return;
        }
        if (p.type != PacketType.ENTITY_ACTION || !("START_SPRINTING".equals(p.action) || "STOP_SPRINTING".equals(p.action))) return;
        if (d.gameMode == 3 || d.insideVehicle || !d.legacyClient() || d.ticksSinceJoin < 20) return;
        s.togglesThisTick++;
        if (s.togglesThisTick >= 2 && p.time - s.lastToggle <= opt("reset-window-ms", 10)) {
            if (s.reset.add(1, 20) > optInt("reset-buffer", 1)) {
                flag(d, 'D', "toggled sprint " + s.togglesThisTick + " times in one tick (" + (p.time - s.lastToggle) + "ms apart)");
            }
        }
        s.lastToggle = p.time;
    }

    private boolean settled(PlayerData d, long now, long since) {
        return now - since > d.ping() + opt("grace-ms", 500);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        reset(d, p);
        if (d.allowFlight || d.gameMode == 1 || d.gameMode == 3 || d.insideVehicle || d.ticksSinceRespawn < 20 || d.ticksSinceJoin < 60) return;
        State s = state(d);
        long now = p.time;
        if (p.type == PacketType.ENTITY_ACTION && "START_SPRINTING".equals(p.action)) {
            String why = null;
            if (d.foodLevel <= 6 && settled(d, now, d.foodChange)) why = "with " + d.foodLevel + " food";
            else if (d.blind && settled(d, now, d.potionChange)) why = "while blind";
            else if (d.sneaking) why = "while sneaking";
            else if (d.usingItem && d.flyingCount - d.usingSinceFlying > 2) why = "while using an item";
            if (why != null) {
                if (s.start.add(1, 10) > optInt("buffer", 1)) flag(d, 'A', "started sprinting " + why);
            } else {
                s.start.decay(0.1);
            }
            return;
        }
        if (p.type != PacketType.FLYING || !d.sprinting) {
            if (p.type == PacketType.FLYING) s.sneakSprintTicks = s.hungerSprintTicks = 0;
            return;
        }
        // still sprinting: the client would have sent STOP_SPRINTING the same tick
        s.sneakSprintTicks = d.sneaking ? s.sneakSprintTicks + 1 : 0;
        s.hungerSprintTicks = d.foodLevel <= 6 && settled(d, now, d.foodChange) ? s.hungerSprintTicks + 1 : 0;
        int limit = optInt("max-ticks", 4);
        if (s.sneakSprintTicks > limit) {
            flag(d, 'B', "kept sprinting while sneaking for " + s.sneakSprintTicks + " ticks");
            s.sneakSprintTicks = 0;
        } else if (s.hungerSprintTicks > limit * 5) {
            flag(d, 'C', "kept sprinting with " + d.foodLevel + " food for " + s.hungerSprintTicks + " ticks");
            s.hungerSprintTicks = 0;
        }
    }
}
