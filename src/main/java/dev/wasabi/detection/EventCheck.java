package dev.wasabi.detection;

import dev.wasabi.player.PlayerData;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;

/**
 * Bukkit event hooks. All run on the main thread except {@link #onChat}, which runs on the async chat thread.
 * Implementations must lock the PlayerData ({@code synchronized (data)}) when reading packet state.
 */
public interface EventCheck {
    default void onBlockBreak(PlayerData data, BlockBreakEvent event) {
    }

    default void onBlockPlace(PlayerData data, BlockPlaceEvent event) {
    }

    default void onChat(PlayerData data, AsyncPlayerChatEvent event) {
    }

    default void onCommand(PlayerData data, PlayerCommandPreprocessEvent event) {
    }

    default void onConsume(PlayerData data, PlayerItemConsumeEvent event) {
    }

    default void onShootBow(PlayerData data, EntityShootBowEvent event) {
    }

    default void onInventoryOpen(PlayerData data, InventoryOpenEvent event) {
    }

    default void onSignChange(PlayerData data, SignChangeEvent event) {
    }

    default void onGameModeChange(PlayerData data, PlayerGameModeChangeEvent event) {
    }
}
