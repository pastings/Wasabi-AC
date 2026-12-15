package dev.wasabi.checks.protection;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.InventoryHolder;

/**
 * Opening block containers from out of reach, and editing signs that are far away or with lines longer than the
 * vanilla sign editor allows (90 pixels, at most 45 of the narrowest characters).
 */
public final class InvalidWorldInteractionCheck extends Check implements EventCheck {

    public InvalidWorldInteractionCheck() {
        super("InvalidWorldInteraction", CheckCategory.PROTECTION, "Container and sign interactions out of reach", true);
    }

    @Override
    public void onInventoryOpen(PlayerData d, InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        InventoryHolder holder = e.getInventory().getHolder();
        Location loc = null;
        if (holder instanceof BlockState) loc = ((BlockState) holder).getLocation();
        else if (holder instanceof DoubleChest) loc = ((DoubleChest) holder).getLocation();
        if (loc == null) return;
        Player p = (Player) e.getPlayer();
        if (!p.getWorld().equals(loc.getWorld())) return;
        double dist = p.getEyeLocation().distance(loc.clone().add(0.5, 0.5, 0.5));
        double max = opt("max-container-distance", 6.5);
        if (dist > max) {
            flag(d, "opened container at distance " + Text.fmt(dist));
            if (mitigates()) e.setCancelled(true);
        }
    }

    @Override
    public void onSignChange(PlayerData d, SignChangeEvent e) {
        int maxLen = optInt("max-sign-line-length", 45);
        for (String line : e.getLines()) {
            if (line != null && line.length() > maxLen) {
                flag(d, "sign line length " + line.length());
                if (mitigates()) e.setCancelled(true);
                return;
            }
        }
        Player p = e.getPlayer();
        double dist = p.getEyeLocation().distance(e.getBlock().getLocation().add(0.5, 0.5, 0.5));
        if (dist > opt("max-sign-distance", 8.0)) {
            flag(d, "edited sign at distance " + Text.fmt(dist));
            if (mitigates()) e.setCancelled(true);
        }
    }
}
