package dev.wasabi.detection;

import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;

/** Receives the prediction result of every movement packet (Netty thread, PlayerData lock held). */
public interface MoveCheck {
    void onMove(PlayerData data, MoveResult result);
}
