package dev.wasabi.checks.inventory;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import org.bukkit.event.player.PlayerItemConsumeEvent;

/**
 * Finishing eating / drinking sooner than 32 ticks after starting. The 1.8 server counts the use duration in
 * movement packets, so FastEat clients spam them; Wasabi measures real time from the start-using packet instead.
 */
public final class InstantEatCheck extends Check implements EventCheck {

    public InstantEatCheck() {
        super("InstantEat", CheckCategory.INVENTORY, "Eating or drinking too fast", false);
    }

    @Override
    public void onConsume(PlayerData d, PlayerItemConsumeEvent e) {
        long since;
        int flyings;
        synchronized (d) {
            if (d.usingSince == 0) return;
            since = System.currentTimeMillis() - d.usingSince;
            flyings = d.flyingCount - d.usingSinceFlying;
        }
        long min = (long) opt("min-duration-ms", 1200);
        if (since < min) {
            flag(d, Math.min(4, 1 + (min - since) / 300.0), "consumed after " + since + "ms (" + flyings + " movement packets)");
            if (mitigates()) e.setCancelled(true);
        }
    }
}
