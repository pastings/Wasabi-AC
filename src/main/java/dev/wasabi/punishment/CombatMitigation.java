package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.config.CheckSettings;
import dev.wasabi.player.PlayerData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;

import java.util.Random;

/**
 * Silent combat mitigation (in the spirit of Polar). A player whose combat checks flag stops being effective in
 * fights for a while, without being told: a share of their hits is cancelled and the rest deal less damage. The
 * share grows with the check's VL relative to its escalated threshold. This protects the people they fight while
 * the evidence builds up towards a punishment, and false positives cost a legitimate player only a few hits.
 * <p>
 * Silent checks and checks with mitigation turned off never trigger it. Main thread only.
 */
public final class CombatMitigation implements Listener {

    private final Wasabi plugin;
    private final Random random = new Random();

    public CombatMitigation(Wasabi plugin) {
        this.plugin = plugin;
    }

    /** A flag was processed (main thread). */
    public void onFlag(PlayerData d, Check c, double vl) {
        WasabiConfig cfg = plugin.getConfiguration();
        if (!cfg.bool("mitigation.combat.enabled", true) || c.getCategory() != CheckCategory.COMBAT) return;
        CheckSettings s = c.getSettings();
        if (s.silent || !s.mitigation || s.experimental) return;
        if (vl < cfg.num("mitigation.combat.min-vl", 3.0)) return;
        double esc = Math.max(1.0, s.escalatedThreshold);
        double level = Math.min(cfg.num("mitigation.combat.max-cancel", 0.6), Math.max(0.1, vl / esc * cfg.num("mitigation.combat.max-cancel", 0.6)));
        long until = System.currentTimeMillis() + cfg.integer("mitigation.combat.duration-seconds", 20) * 1000L;
        if (level >= d.mitigateLevel || System.currentTimeMillis() > d.mitigateUntil) d.mitigateLevel = level;
        d.mitigateUntil = Math.max(d.mitigateUntil, until);
    }

    public boolean isMitigated(PlayerData d) {
        return System.currentTimeMillis() < d.mitigateUntil;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player)) return;
        PlayerData d = plugin.getPlayers().get((Player) e.getDamager());
        if (d == null || !isMitigated(d)) return;
        if (random.nextDouble() < d.mitigateLevel) {
            e.setCancelled(true);
            return;
        }
        double reduce = plugin.getConfiguration().num("mitigation.combat.damage-reduction", 0.35);
        e.setDamage(e.getDamage() * Math.max(0, 1.0 - reduce * d.mitigateLevel / 0.6));
    }
}
