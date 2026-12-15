package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Vanish: the player disappears for everyone who lacks {@code vanish.see-permission} (from the world and the tab
 * list), and the others are shown a fake "left the game" message, so it looks as if they went offline. Unvanishing
 * shows a fake "joined the game". Vanished players cannot pick up items, are ignored by mobs, take no damage, do
 * not get hungry, cannot trigger pressure plates, and (by default) cannot hurt anyone.
 * <p>
 * Vanish survives relogs until the server restarts; the join and quit messages of a vanished player are hidden.
 * Limitation: the player count in the server list still includes vanished players (Bukkit 1.8 has no API to
 * change it). Main thread only.
 */
public final class VanishManager implements Listener {

    private final Wasabi plugin;
    private final Set<UUID> vanished = new HashSet<UUID>();
    /** Vanished only for a staff tool (spectate, replay, staff mode); dropped on quit. */
    private final Set<UUID> temporary = new HashSet<UUID>();

    public VanishManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    private WasabiConfig cfg() {
        return plugin.getConfiguration();
    }

    public boolean isVanished(Player p) {
        return vanished.contains(p.getUniqueId());
    }

    public boolean canSeeVanished(Player viewer) {
        return viewer.hasPermission(cfg().str("vanish.see-permission", "wasabi.vanish.see"));
    }

    /**
     * Vanishes a player.
     *
     * @param announce  show the fake quit message to players who cannot see vanished players
     * @param temporary vanish only for a staff tool: forgotten when the player leaves
     * @return false if already vanished
     */
    public boolean vanish(Player p, boolean announce, boolean temporary) {
        if (!vanished.add(p.getUniqueId())) return false;
        if (temporary) this.temporary.add(p.getUniqueId());
        apply(p);
        if (announce && cfg().bool("vanish.fake-messages", true)) {
            broadcastToUnseeing(cfg().str("vanish.fake-quit-message", "&e%player% left the game.").replace("%player%", p.getName()), p);
        }
        notifyStaff(p, true);
        return true;
    }

    /** @return false if not vanished */
    public boolean unvanish(Player p, boolean announce) {
        if (!vanished.remove(p.getUniqueId())) return false;
        temporary.remove(p.getUniqueId());
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            if (!other.equals(p)) other.showPlayer(p);
        }
        if (announce && cfg().bool("vanish.fake-messages", true)) {
            broadcastToUnseeing(cfg().str("vanish.fake-join-message", "&e%player% joined the game.").replace("%player%", p.getName()), p);
        }
        notifyStaff(p, false);
        return true;
    }

    /** Toggles vanish (with fake messages); returns the new state. */
    public boolean toggle(Player p) {
        if (isVanished(p)) {
            unvanish(p, true);
            return false;
        }
        vanish(p, true, false);
        return true;
    }

    /** Hides a vanished player from everyone who may not see them. */
    private void apply(Player p) {
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            if (other.equals(p)) continue;
            if (canSeeVanished(other)) other.showPlayer(p);
            else other.hidePlayer(p);
        }
    }

    private void broadcastToUnseeing(String message, Player subject) {
        String m = Text.color(message);
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            if (!other.equals(subject) && !canSeeVanished(other)) other.sendMessage(m);
        }
    }

    private void notifyStaff(Player p, boolean now) {
        String m = Style.fmt(Style.prefix() + "{v}" + p.getName() + (now ? " {t}vanished {m}(only staff can see them)" : " {t}is visible again"));
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            if (canSeeVanished(other)) other.sendMessage(m);
        }
    }

    /** Makes an existing vanish temporary (dropped when the player leaves). */
    public void markTemporary(Player p) {
        if (isVanished(p)) temporary.add(p.getUniqueId());
    }

    /** "VANISHED" in the action bar, shown by the staff HUD while nothing else is on it. */
    public String bar() {
        return Style.fmt("{p}&lVANISHED {m}{arrow} {t}only staff can see you");
    }

    /** Re-applies visibility (permissions can change at runtime). Called once a second. */
    public void tick() {
        for (UUID id : vanished) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) apply(p);
        }
    }

    public void unvanishAll() {
        for (UUID id : new HashSet<UUID>(vanished)) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) unvanish(p, false);
        }
        vanished.clear();
        temporary.clear();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        // hide every vanished player from the newcomer
        if (!canSeeVanished(p)) {
            for (UUID id : vanished) {
                Player v = plugin.getServer().getPlayer(id);
                if (v != null && !v.equals(p)) p.hidePlayer(v);
            }
        }
        if (isVanished(p)) {
            e.setJoinMessage(null);
            apply(p);
            p.sendMessage(Style.info("You are still {v}vanished{t}. Use {v}/vanish {t}to become visible."));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!vanished.contains(id)) return;
        e.setQuitMessage(null);
        if (temporary.remove(id)) vanished.remove(id);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(PlayerPickupItemEvent e) {
        if (isVanished(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent e) {
        if (e.getTarget() instanceof Player && isVanished((Player) e.getTarget())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player && isVanished((Player) e.getEntity()) && cfg().bool("vanish.invulnerable", true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamageOthers(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player && isVanished((Player) e.getDamager()) && cfg().bool("vanish.prevent-attacking", true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHunger(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player && isVanished((Player) e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPhysical(PlayerInteractEvent e) {
        if (e.getAction() == Action.PHYSICAL && isVanished(e.getPlayer())) e.setCancelled(true);
    }
}
