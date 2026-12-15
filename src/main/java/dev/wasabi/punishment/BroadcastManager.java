package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.util.Text;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Public "a player has been removed" message after a successful ban. It never contains the banned player's name,
 * is rate-limited by a cooldown (default 5 s) and is sent at most once per ban. Main thread only.
 */
public final class BroadcastManager {

    private final Wasabi plugin;
    private long lastBroadcast;
    private final Set<BanRecord> broadcasted = Collections.newSetFromMap(new IdentityHashMap<BanRecord, Boolean>());

    public BroadcastManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    public void onBan(BanRecord ban) {
        WasabiConfig c = plugin.getConfiguration();
        if (!c.bool("broadcast.enabled", true)) return;
        if (!broadcasted.add(ban)) return; // duplicate
        if (broadcasted.size() > 1000) broadcasted.clear();
        long now = System.currentTimeMillis();
        if (now - lastBroadcast < c.lng("broadcast.cooldown-ms", 5000)) return;
        lastBroadcast = now;
        List<String> lines = c.list("broadcast.lines");
        boolean requirePerm = c.bool("broadcast.require-permission", false);
        String perm = c.str("broadcast.permission", "wasabi.broadcast");
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (p.getUniqueId().equals(ban.getUuid())) continue;
            if (requirePerm && !p.hasPermission(perm)) continue;
            for (String line : lines) {
                // %player% is intentionally NOT supported: the banned player's name must never be revealed
                p.sendMessage(Text.color(line.replace("%player%", "A player")));
            }
        }
    }
}
