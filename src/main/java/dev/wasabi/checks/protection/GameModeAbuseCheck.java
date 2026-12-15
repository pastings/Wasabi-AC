package dev.wasabi.checks.protection;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;

/**
 * Client-side abilities that contradict the server: creative inventory actions outside creative mode, claiming
 * flight without permission, claiming instant-build, or a walk speed different from the one the server set.
 */
public final class GameModeAbuseCheck extends Check implements PacketCheck {

    public GameModeAbuseCheck() {
        super("GameModeAbuse", CheckCategory.PROTECTION, "Using abilities of another game mode", true);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        long grace = d.ping() + 1500L;
        if (p.type == PacketType.CREATIVE_SLOT) {
            if (d.gameMode != 1 && p.time - d.gameModeChange > grace) {
                flag(d, "creative inventory action in game mode " + d.gameMode);
                p.cancelled = true; // never let a survival player create items
            }
        } else if (p.type == PacketType.ABILITIES) {
            if (p.time - d.abilitiesChange < grace || p.time - d.gameModeChange < grace) return;
            if (p.abilityFlying && !d.allowFlight) flag(d, "claims flight while not allowed to fly");
            else if (p.abilityInstabuild && d.gameMode != 1) flag(d, "claims instant build outside creative");
            else if (Math.abs(p.walkSpeed - d.walkSpeed / 2.0F) > 0.001F && p.time - d.walkSpeedChange > grace) {
                flag(d, 0.5, "client walk speed " + Text.fmt3(p.walkSpeed) + " vs server " + Text.fmt3(d.walkSpeed / 2.0F));
            }
        }
    }
}
