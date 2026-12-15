package dev.wasabi.checks.movement;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.util.Text;

/**
 * Game speed: a 1.8 client sends exactly one movement packet per 50 ms tick. A balance accumulates
 * (50 ms - interval); a client that runs faster than 20 TPS gains balance continuously. Lag (late packets) lowers
 * the balance but only down to a bounded allowance, so delayed packets cannot be banked for later bursts.
 */
public final class TimerCheck extends Check implements MoveCheck {

    private static final class State {
        double balance;
        long lastFlag;
    }

    public TimerCheck() {
        super("Timer", CheckCategory.MOVEMENT, "Sending movement faster than 20 ticks per second", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (d.ticksSinceJoin < 40 || d.ticksSinceRespawn < 20 || d.insideVehicle) {
            s.balance = 0;
            return;
        }
        long interval = d.lastFlyingInterval;
        s.balance += 50 - interval;
        // the client answers a teleport with an extra movement packet
        if (r.teleportConfirmed) s.balance -= 50;
        double minBalance = -opt("max-lag-allowance-ms", 500);
        if (s.balance < minBalance) s.balance = minBalance;
        double max = opt("max-balance-ms", 120) + Math.min(250, d.transactionJitter * 2.0);
        if (s.balance > max) {
            long now = System.currentTimeMillis();
            flag(d, "balance=" + Text.fmt(s.balance) + "ms limit=" + Text.fmt(max) + " interval=" + interval + "ms");
            s.lastFlag = now;
            s.balance = 0;
            setback(d);
        }
    }
}
