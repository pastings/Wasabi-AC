package dev.wasabi.detection;

import dev.wasabi.player.PlayerData;

/**
 * Receives attacks, evaluated when the movement packet that follows the attack arrives (so the rotation before
 * and after the click are both known). Netty thread, PlayerData lock held.
 */
public interface AttackCheck {
    void onAttack(PlayerData data, AttackContext attack);
}
