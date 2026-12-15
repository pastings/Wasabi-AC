package dev.wasabi.checks.packet;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;

/**
 * Packets that cheat "disablers" send to confuse other anticheats, which the 1.8.9 client never sends in that
 * state. Each type is one family of disabler seen across public cheat clients:
 * <ul>
 *   <li>A Abilities: {@code C13PacketPlayerAbilities} is only sent when a player who may fly toggles flight; abilities
 *   packets without flight permission are ability spoofs (flying claims are GameModeAbuse).</li>
 *   <li>B Steer: {@code C0CPacketInput} is only sent while riding; empty steer packets on foot are disablers (steer
 *   packets with input are VehicleMovement).</li>
 *   <li>C Spectate: {@code C18PacketSpectate} is only sent by the spectator menu.</li>
 *   <li>D Transaction: the client answers every unaccepted window transaction with {@code accepted = true}; replies
 *   with {@code accepted = false} are forged.</li>
 *   <li>E Placement: block placements on a face that does not exist or outside the world height (void placement
 *   disablers).</li>
 * </ul>
 * Every packet is checked against the server's state with a grace of the player's ping, because the client only
 * learns about flight, game mode and vehicle changes when the server's packet arrives.
 */
public final class DisablerCheck extends Check implements PacketCheck {

    public DisablerCheck() {
        super("Disabler", CheckCategory.PACKET, "Packets cheat disablers send to confuse anticheats", true);
        type('A', "Abilities", "Abilities packets without permission to fly");
        type('B', "Steer", "Empty vehicle steering packets while on foot");
        type('C', "Spectate", "Spectate packets outside spectator mode");
        type('D', "Transaction", "Forged transaction replies (accepted = false)");
        type('E', "Placement", "Block placements on an invalid face or outside the world");
    }

    private boolean settled(PlayerData d, long now, long since) {
        return now - since > d.ping() + opt("grace-ms", 1500);
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (d.ticksSinceJoin < 40) return;
        long now = p.time;
        switch (p.type) {
            case ABILITIES:
                if (!p.abilityFlying && !d.allowFlight && d.gameMode != 1 && d.gameMode != 3
                        && settled(d, now, d.abilitiesChange) && settled(d, now, d.gameModeChange)) {
                    flag(d, 'A', "abilities packet without flight permission");
                    if (mitigates()) p.cancelled = true;
                }
                break;
            case STEER_VEHICLE:
                if (!d.insideVehicle && settled(d, now, d.vehicleChange) && p.strafe == 0 && p.forward == 0 && !p.jump) {
                    flag(d, 'B', "steer packet while not riding" + (p.unmount ? " (unmount)" : ""));
                    if (mitigates()) p.cancelled = true;
                }
                break;
            case SPECTATE:
                if (d.gameMode != 3 && settled(d, now, d.gameModeChange)) {
                    flag(d, 'C', "spectate packet in game mode " + d.gameMode);
                    p.cancelled = true; // only spectators may teleport to entities
                }
                break;
            case TRANSACTION:
                if (!p.accepted) {
                    flag(d, 'D', "transaction reply " + p.windowId + "/" + p.actionNumber + " with accepted=false");
                }
                break;
            case BLOCK_PLACE:
                if (p.face == 255) break;
                if (p.face < 0 || p.face > 5) {
                    flag(d, 'E', "placement on face " + p.face);
                    p.cancelled = true;
                } else if (p.hasBlock && (p.blockY < 0 || p.blockY > 255)) {
                    flag(d, 'E', "placement at y=" + p.blockY);
                    p.cancelled = true;
                }
                break;
            default:
                break;
        }
    }
}
