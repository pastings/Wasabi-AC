package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.api.events.WasabiBanEvent;
import dev.wasabi.api.events.WasabiUnbanEvent;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.storage.BanRecord;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Storage;
import dev.wasabi.storage.StorageManager;
import dev.wasabi.util.Text;
import dev.wasabi.util.TimeUtil;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistent bans. Active bans are cached in memory (authoritative for enforcement) and written through to storage
 * asynchronously. Bans are enforced in {@link AsyncPlayerPreLoginEvent} (before the player joins) with the full
 * custom ban screen, and immediately on online players. There is deliberately no ban animation.
 */
public final class BanManager implements Listener {

    public enum Result { SUCCESS, ALREADY_BANNED, CANCELLED }

    private final Wasabi plugin;
    private final Map<UUID, BanRecord> active = new ConcurrentHashMap<UUID, BanRecord>();

    public BanManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    /** Startup: loads active bans synchronously so enforcement is ready before anyone can join. */
    public void load(List<BanRecord> bans) {
        active.clear();
        long now = System.currentTimeMillis();
        for (BanRecord b : bans) {
            if (b.isExpired(now)) {
                expire(b);
                continue;
            }
            BanRecord existing = active.get(b.getUuid());
            if (existing == null || b.getCreated() > existing.getCreated()) active.put(b.getUuid(), b);
        }
    }

    public Collection<BanRecord> activeBans() {
        return active.values();
    }

    /** Active, non-expired ban or null. Thread-safe. */
    public BanRecord getActiveBan(UUID uuid) {
        BanRecord b = active.get(uuid);
        if (b == null) return null;
        if (b.isExpired(System.currentTimeMillis())) {
            if (active.remove(uuid, b)) expire(b);
            return null;
        }
        return b;
    }

    public boolean isBanned(UUID uuid) {
        return getActiveBan(uuid) != null;
    }

    private void expire(final BanRecord b) {
        b.lift("expired", System.currentTimeMillis());
        plugin.getStorage().write("expire ban #" + b.getId(), new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                if (b.getId() > 0) s.updateBanLifted(b.getId(), "expired", b.getRemovedAt());
            }
        }, true);
        plugin.getLog().punishment("Ban of " + b.getName() + " (" + b.getUuid() + ") expired");
    }

    /**
     * Bans a player (online or offline). Main thread.
     *
     * @param durationMs -1 for permanent
     */
    /**
     * Who every ban, kick, unban and warning is shown as coming from: always Wasabi ({@code ban-message.staff}),
     * never the staff member. The real issuer is only written to the server's own punishment and staff logs.
     */
    public String issuer() {
        String s = plugin.getConfiguration().str("ban-message.staff", "Wasabi");
        return s == null || s.trim().isEmpty() ? "Wasabi" : s;
    }

    /** Writes an Evidence File of the banned player's last fight (evidence.on-ban) and tells staff where it is. */
    private void evidence(UUID uuid, String name, String reason, boolean automatic) {
        dev.wasabi.evidence.EvidenceManager ev = plugin.getEvidence();
        if (ev == null || !ev.enabled() || !plugin.getConfiguration().bool(automatic ? "evidence.on-ban.automatic" : "evidence.on-ban.manual", true)) return;
        int seconds = Math.max(5, Math.min(30, plugin.getConfiguration().integer("evidence.seconds", 30)));
        ev.create(name, uuid, seconds, (automatic ? "Automatic ban: " : "Ban: ") + Text.sanitize(reason), ev.extras(uuid), (id, error) -> {
            if (id == null) return; // the error is already in the console
            for (Player staff : plugin.getServer().getOnlinePlayers()) if (staff.hasPermission("wasabi.evidence")) ev.announce(staff, id);
        });
    }

    public Result ban(final UUID uuid, String name, String reason, long durationMs, String staff, boolean automatic) {
        if (getActiveBan(uuid) != null) return Result.ALREADY_BANNED;
        Player online = plugin.getServer().getPlayer(uuid);
        WasabiBanEvent event = new WasabiBanEvent(uuid, name, reason, durationMs, staff, automatic);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return Result.CANCELLED;
        long now = System.currentTimeMillis();
        final BanRecord record = new BanRecord(-1, uuid, name, event.getReason(), staff, now,
                event.getDurationMs() < 0 ? -1L : now + event.getDurationMs(), automatic, true, null, 0);
        active.put(uuid, record);
        plugin.getStorage().write("insert ban of " + name, new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                record.setId(s.insertBan(record));
            }
        }, true);
        final PunishmentRecord pr = new PunishmentRecord(uuid, name, "BAN", record.getReason(), staff, automatic, now);
        plugin.getStorage().write("record ban punishment", new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertPunishment(pr);
            }
        }, false);
        plugin.getLog().punishment((automatic ? "AUTO-BAN " : "BAN ") + name + " (" + uuid + ") by " + staff + " for '"
                + record.getReason() + "' duration=" + TimeUtil.formatDuration(record.getDurationMs()));
        dev.wasabi.player.PlayerData banned = plugin.getPlayers().get(uuid);
        if (banned != null && plugin.getFingerprints() != null) plugin.getFingerprints().record(banned, true);
        evidence(uuid, name, record.getReason(), automatic);
        if (online != null && online.isOnline()) {
            online.kickPlayer(buildMessage(record));
        }
        plugin.getBroadcasts().onBan(record);
        plugin.getReports().onBan(uuid);
        if (plugin.getCombatData() != null) plugin.getCombatData().onBan(uuid, name, automatic);
        plugin.getWebhooks().onBan(record, automatic);
        plugin.getAlerts().staffMessage(Text.color(plugin.getConfiguration().str("messages.staff-ban-notice",
                        "%prefix%&2%player% &fwas banned by &f%staff% &f(%duration%): &f%reason%")
                .replace("%prefix%", plugin.getConfiguration().str("general.prefix", dev.wasabi.config.WasabiConfig.DEFAULT_PREFIX))
                .replace("%player%", name).replace("%staff%", issuer())
                .replace("%duration%", TimeUtil.formatDuration(record.getDurationMs()))
                .replace("%reason%", Text.sanitize(record.getReason()))), false);
        return Result.SUCCESS;
    }

    /** Lifts the active ban. Historical records are preserved. Main thread. */
    public boolean unban(UUID uuid, final String staff) {
        final BanRecord b = active.remove(uuid);
        if (b == null) return false;
        final long now = System.currentTimeMillis();
        b.lift(staff, now);
        plugin.getServer().getPluginManager().callEvent(new WasabiUnbanEvent(uuid, b.getName(), staff));
        plugin.getStorage().write("lift ban of " + b.getName(), new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                if (b.getId() > 0) s.updateBanLifted(b.getId(), staff, now);
            }
        }, true);
        final PunishmentRecord pr = new PunishmentRecord(uuid, b.getName(), "UNBAN", "", staff, false, now);
        plugin.getStorage().write("record unban", new StorageManager.Task() {
            @Override
            public void run(Storage s) throws Exception {
                s.insertPunishment(pr);
            }
        }, false);
        plugin.getLog().punishment("UNBAN " + b.getName() + " (" + uuid + ") by " + staff);
        plugin.getWebhooks().onUnban(b, staff);
        return true;
    }

    /** Builds the disconnect screen from ban-message.lines. */
    public String buildMessage(BanRecord b) {
        WasabiConfig c = plugin.getConfiguration();
        long now = System.currentTimeMillis();
        Map<String, String> ph = new HashMap<String, String>();
        ph.put("player", b.getName());
        ph.put("reason", Text.sanitize(b.getReason()));
        ph.put("staff", issuer());
        String pattern = c.str("ban-message.date-format", "yyyy-MM-dd HH:mm:ss z");
        ph.put("date", TimeUtil.formatDate(b.getCreated(), pattern));
        ph.put("duration", b.isPermanent() ? c.str("ban-message.permanent-duration", "Permanent") : TimeUtil.formatDuration(b.getDurationMs()));
        ph.put("remaining", b.isPermanent() ? c.str("ban-message.permanent-remaining", "Never") : TimeUtil.formatDuration(b.getRemainingMs(now)));
        ph.put("expires", b.isPermanent() ? c.str("ban-message.permanent-remaining", "Never") : TimeUtil.formatDate(b.getExpires(), pattern));
        ph.put("id", Long.toString(b.getId()));
        List<String> lines = b.isPermanent() || c.list("ban-message.temporary-lines").isEmpty()
                ? c.list("ban-message.lines") : c.list("ban-message.temporary-lines");
        if (lines.isEmpty() || !c.bool("ban-message.enabled", true)) {
            lines = new ArrayList<String>();
            lines.add("&2&lYou are banned from this server");
            lines.add("");
            lines.add("&fReason: &f%reason%");
            lines.add("");
            lines.add("&2&lBan Information");
            lines.add("&2\u00bb &fIssued by: &f%staff%");
            lines.add("&2\u00bb &fDate: &f%date%");
            if (!b.isPermanent()) lines.add("&2\u00bb &fRemaining: &f%remaining%");
            lines.add("");
            lines.add("&fPlease read the server rules!");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(Text.color(Text.replace(lines.get(i), ph)));
        }
        return sb.toString();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (!plugin.getConfiguration().bool("ban-system.enabled", true)) return;
        BanRecord b = getActiveBan(e.getUniqueId());
        if (b != null) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, buildMessage(b));
    }

    /** Second line of defence (e.g. a ban issued between pre-login and login). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent e) {
        if (!plugin.getConfiguration().bool("ban-system.enabled", true)) return;
        BanRecord b = getActiveBan(e.getPlayer().getUniqueId());
        if (b != null) e.disallow(PlayerLoginEvent.Result.KICK_BANNED, buildMessage(b));
    }
}
