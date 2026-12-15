package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;

/**
 * Aim suite: ten rotation properties of a real mouse that aimbots and KillAura rotation modes break, each its own
 * type. The heuristics live in {@link AimAnalyzer} (tested offline); this check feeds it every rotation with the
 * player's resolved mouse step and the bearing to the last attacked entity as the client renders it (1.8 clients
 * move other players a third of the remaining way to the newest server position every tick).
 */
public final class AimCheck extends Check implements MoveCheck {

    private static final class State {
        final AimAnalyzer analyzer = new AimAnalyzer();
        final AimAnalyzer.Tick tick = new AimAnalyzer.Tick();
        final TargetView view = new TargetView();
    }

    public AimCheck() {
        super("Aim", CheckCategory.COMBAT, "Rotations no mouse produces (aimbots, KillAura rotations)", false);
        type('A', "SubStep", "Turns smaller than one mouse count of the player's sensitivity");
        type('B', "Linear", "The exact same turn several ticks in a row (linear interpolation)");
        type('C', "Proportional", "Yaw and pitch close the exact same share of the remaining aim error (2-D smoothing)");
        type('D', "Pattern", "A handful of different turns reused over and over (randomiser tables)");
        type('E', "Rounded", "Turns that are round decimal numbers");
        type('F', "Tracking", "The aim error stays constant while the target strafes fast (aim lock)");
        type('G', "Lock", "Large snaps that land exactly on the target and stop dead");
        type('H', "Wrap", "Yaw jumps by about 360 degrees (aimbots writing wrapped yaw)");
        type('I', "Jitter", "Turning direction flips almost every tick (rotation randomisation)");
        type('J', "Easing", "Constant acceleration over several ticks (eased rotation curves)");
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onMove(final PlayerData d, MoveResult r) {
        State s = state(d);
        if (!r.hasLook || r.ticksSinceTeleport < 3 || d.insideVehicle || d.ticksSinceRespawn < 5 || !d.legacyClient()
                || d.gameMode == 3) {
            s.analyzer.reset();
            return;
        }
        AimAnalyzer.Tick k = s.tick;
        k.yaw = r.yaw;
        k.pitch = r.pitch;
        k.dyaw = r.deltaYaw;
        k.dpitch = r.deltaPitch;
        k.step = d.sensitivity.isResolved() && !d.sensitivity.isCinematic() ? d.sensitivity.getStep() : Double.NaN;
        k.pingTicks = d.ping() / 50;
        k.combat = System.currentTimeMillis() - d.lastAttackTime <= optInt("combat-ms", 800) && !d.sensitivity.isCinematic();
        k.targetYaw = k.targetPitch = Double.NaN;
        if (k.combat && s.view.update(d, plugin.getEntityTracker(), 6)) {
            k.targetYaw = s.view.yaw;
            k.targetPitch = s.view.pitch;
        } else if (!k.combat) {
            s.view.clear();
        }
        s.analyzer.tick(k, new AimAnalyzer.Options() {
            @Override
            public double get(String key, double def) {
                return opt(key, def);
            }
        }, new AimAnalyzer.Sink() {
            @Override
            public void flag(char type, double weight, String info) {
                AimCheck.this.flag(d, type, weight, info);
            }
        });
    }
}
