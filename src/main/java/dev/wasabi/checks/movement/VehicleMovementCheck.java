package dev.wasabi.checks.movement;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/**
 * Vehicle control packets a 1.8 client cannot produce: steering inputs beyond +-1, steering while not riding, and
 * position packets while riding (the riding client only sends rotation + steering).
 */
public final class VehicleMovementCheck extends Check implements PacketCheck {

    public VehicleMovementCheck() {
        super("VehicleMovement", CheckCategory.MOVEMENT, "Invalid vehicle control packets", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        long now = p.time;
        boolean settled = now - d.vehicleChange > d.ping() + opt("transition-grace-ms", 1500);
        if (p.type == PacketType.STEER_VEHICLE) {
            if (Math.abs(p.strafe) > 1.0001F || Math.abs(p.forward) > 1.0001F || Float.isNaN(p.strafe) || Float.isNaN(p.forward)) {
                flag(d, "steer strafe=" + Text.fmt3(p.strafe) + " forward=" + Text.fmt3(p.forward));
                if (mitigates()) p.cancelled = true;
                return;
            }
            if (!d.insideVehicle && settled && !p.unmount && (p.strafe != 0 || p.forward != 0 || p.jump)) {
                flag(d, 0.5, "steering while not in a vehicle");
            }
        } else if (p.type == PacketType.FLYING && p.hasPos && d.insideVehicle && settled && d.ticksSinceTeleport > 5) {
            flag(d, "position packet while riding");
            if (mitigates()) p.cancelled = true;
        }
    }
}
