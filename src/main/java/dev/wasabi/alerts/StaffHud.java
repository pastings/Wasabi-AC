package dev.wasabi.alerts;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.ActionBar;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The staff HUD: a live detection ticker in the action bar of staff members, so nobody has to read a scrolling
 * chat to see who is being flagged right now.
 * <pre>
 *   Wasabi » Daffily » Speed [|||||||·····] 14 VL  +2
 * </pre>
 * It shows the player flagged most recently, the check, a heat meter of that check's VL against its thresholds and
 * how many other players were flagged in the last seconds. It disappears a few seconds after the last flag.
 * Staff toggle it with {@code /wasabi hud}; it follows the same permission and alert toggle as chat alerts and is
 * paused while the staff member watches a replay (the replay uses the action bar). Main thread only.
 */
public final class StaffHud {

    private static final class Event {
        final String player;
        final String check;
        final double vl, alert, escalated;
        final long time;

        Event(String player, String check, double vl, double alert, double escalated, long time) {
            this.player = player;
            this.check = check;
            this.vl = vl;
            this.alert = alert;
            this.escalated = escalated;
            this.time = time;
        }
    }

    private final Wasabi plugin;
    /** Latest event per flagged player, in insertion order (most recent last). */
    private final LinkedHashMap<String, Event> recent = new LinkedHashMap<String, Event>();
    private final Set<UUID> disabled = new HashSet<UUID>();
    private final Set<UUID> showing = new HashSet<UUID>();

    public StaffHud(Wasabi plugin) {
        this.plugin = plugin;
    }

    /** Records a flag (called for every processed flag, also below the alert threshold). */
    public void onFlag(String player, String check, double vl, double alert, double escalated, boolean experimental) {
        WasabiConfig c = plugin.getConfiguration();
        if (!c.bool("alerts.hud.enabled", true)) return;
        if (experimental && !c.bool("alerts.alert-experimental", false)) return;
        if (vl < c.num("alerts.hud.min-vl", 1.0)) return;
        recent.remove(player);
        recent.put(player, new Event(player, check, vl, alert, escalated, System.currentTimeMillis()));
        if (recent.size() > 64) recent.remove(recent.keySet().iterator().next());
    }

    /** Toggles the HUD for one staff member. @return the new state */
    public boolean toggle(Player staff) {
        if (disabled.remove(staff.getUniqueId())) return true;
        disabled.add(staff.getUniqueId());
        if (showing.remove(staff.getUniqueId())) ActionBar.send(staff, "");
        return false;
    }

    public boolean isEnabled(Player staff) {
        return !disabled.contains(staff.getUniqueId());
    }

    /** Runs every few ticks: refreshes the action bar of every staff member with the HUD on. */
    public void tick() {
        WasabiConfig c = plugin.getConfiguration();
        boolean hudEnabled = c.bool("alerts.hud.enabled", true);
        long now = System.currentTimeMillis();
        long linger = c.lng("alerts.hud.linger-ms", 3000);
        Event latest = null;
        int others = 0;
        for (Map.Entry<String, Event> e : recent.entrySet()) {
            if (now - e.getValue().time > linger) continue;
            if (latest != null) others++;
            latest = e.getValue();
        }
        String perm = c.str("alerts.permission", "wasabi.alerts");
        String line = latest == null || !hudEnabled ? null : render(latest, others);
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            if (plugin.getReplays().isPlaying(p) || plugin.getInspector() != null && plugin.getInspector().isInspecting(p)) continue;
            PlayerData sd = plugin.getPlayers().get(p);
            boolean hudOn = !disabled.contains(id) && p.hasPermission(perm) && (sd == null || sd.alertsEnabled);
            if (hudOn && line != null) {
                if (ActionBar.send(p, line)) showing.add(id);
            } else if (plugin.getVanish().isVanished(p)) {
                if (ActionBar.send(p, plugin.getVanish().bar())) showing.add(id); // "VANISHED" while the ticker is quiet
            } else if (showing.remove(id)) {
                ActionBar.send(p, ""); // clear once when the ticker goes quiet
            }
        }
        if (latest == null && recent.size() > 0) {
            recent.entrySet().removeIf(e -> now - e.getValue().time > 60000);
        }
    }

    private String render(Event e, int others) {
        String vlColor = Style.vlColor(e.vl, e.alert, e.escalated);
        return Style.fmt("{p}&lWasabi {m}{arrow} {v}" + e.player + " {m}{arrow} {t}" + e.check + " "
                + Style.bar(e.vl, Math.max(e.escalated * 1.25, 1), 14, e.alert, e.escalated)
                + " " + vlColor + Text.fmt(Math.round(e.vl * 10) / 10.0) + " {m}VL"
                + (others > 0 ? "  {m}+" + others : ""));
    }

    public void clear(UUID staff) {
        disabled.remove(staff);
        showing.remove(staff);
    }
}
