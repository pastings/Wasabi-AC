package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ban waves. When enabled, automatic bans are not executed at once: the
 * player is queued (and keeps playing under combat mitigation), and every {@code punishments.ban-wave.interval-minutes}
 * the whole queue is banned together. Cheat developers then cannot tell which feature got them caught, or when.
 * Staff bans are always immediate. The queue survives restarts ({@code banwave.yml}). Main thread only.
 */
public final class BanWaveManager {

    public static final class Entry {
        public final UUID uuid;
        public final String name, reason, check;
        public final long durationMs, queuedAt;

        Entry(UUID uuid, String name, String reason, String check, long durationMs, long queuedAt) {
            this.uuid = uuid;
            this.name = name;
            this.reason = reason;
            this.check = check;
            this.durationMs = durationMs;
            this.queuedAt = queuedAt;
        }
    }

    private final Wasabi plugin;
    private final File file;
    private final Map<UUID, Entry> queue = new LinkedHashMap<UUID, Entry>();
    private long nextWave;
    private int lastWaveSize;
    private long lastWaveAt;

    public BanWaveManager(Wasabi plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "banwave.yml");
    }

    public boolean enabled() {
        return plugin.getConfiguration().bool("punishments.ban-wave.enabled", false);
    }

    private long intervalMs() {
        return Math.max(1, plugin.getConfiguration().integer("punishments.ban-wave.interval-minutes", 30)) * 60_000L;
    }

    public void load() {
        queue.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection s = y.getConfigurationSection("queue");
        if (s != null) {
            for (String k : s.getKeys(false)) {
                ConfigurationSection e = s.getConfigurationSection(k);
                if (e == null) continue;
                try {
                    UUID id = UUID.fromString(k);
                    queue.put(id, new Entry(id, e.getString("name"), e.getString("reason"), e.getString("check"),
                            e.getLong("duration-ms"), e.getLong("queued-at")));
                } catch (IllegalArgumentException ex) {
                    plugin.getLog().warn("banwave.yml: ignoring invalid UUID " + k);
                }
            }
        }
        nextWave = y.getLong("next-wave", 0);
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-wave", nextWave);
        for (Entry e : queue.values()) {
            String p = "queue." + e.uuid + ".";
            y.set(p + "name", e.name);
            y.set(p + "reason", e.reason);
            y.set(p + "check", e.check);
            y.set(p + "duration-ms", e.durationMs);
            y.set(p + "queued-at", e.queuedAt);
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            plugin.getLog().error("Saving banwave.yml", ex);
        }
    }

    /** Queues an automatic ban. Returns false if the player is already queued. */
    public boolean queue(UUID uuid, String name, String reason, String check, long durationMs) {
        if (queue.containsKey(uuid)) return false;
        queue.put(uuid, new Entry(uuid, name, reason, check, durationMs, System.currentTimeMillis()));
        if (nextWave <= 0) nextWave = System.currentTimeMillis() + intervalMs();
        save();
        dev.wasabi.player.PlayerData d = plugin.getPlayers().get(uuid);
        if (d != null && plugin.getConfiguration().bool("mitigation.combat.enabled", true)) {
            // until the wave, a queued cheater keeps playing but stays ineffective in fights
            d.mitigateLevel = plugin.getConfiguration().num("mitigation.combat.max-cancel", 0.6);
            d.mitigateUntil = Long.MAX_VALUE;
        }
        plugin.getLog().punishment("BAN-WAVE queued " + name + " (" + uuid + ") for " + check + "; wave at " + new java.util.Date(nextWave));
        plugin.getAlerts().staffMessage(Style.fmt(Style.prefix() + "{v}" + name + " {t}was added to the next ban wave {m}("
                + check + ", " + queue.size() + " queued, in " + dev.wasabi.util.TimeUtil.formatDuration(Math.max(0, nextWave - System.currentTimeMillis())) + ")"), false);
        return true;
    }

    public boolean remove(UUID uuid) {
        boolean r = queue.remove(uuid) != null;
        if (r) save();
        return r;
    }

    public boolean isQueued(UUID uuid) {
        return queue.containsKey(uuid);
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<Entry>(queue.values()));
    }

    public long nextWave() {
        return nextWave;
    }

    public int lastWaveSize() {
        return lastWaveSize;
    }

    public long lastWaveAt() {
        return lastWaveAt;
    }

    /** Once a second. */
    public void tick() {
        if (queue.isEmpty()) return;
        if (!enabled()) {
            run(); // disabled with players still queued: ban them now rather than forget them
            return;
        }
        if (nextWave > 0 && System.currentTimeMillis() >= nextWave) run();
    }

    /** Executes the wave now. Returns how many were banned. */
    public int run() {
        List<Entry> wave = new ArrayList<Entry>(queue.values());
        queue.clear();
        nextWave = 0;
        WasabiConfig c = plugin.getConfiguration();
        String staff = c.str("ban-message.staff", "Wasabi");
        int banned = 0;
        for (Entry e : wave) {
            if (plugin.getBans().ban(e.uuid, e.name, e.reason, e.durationMs, staff, true) == BanManager.Result.SUCCESS) banned++;
        }
        save();
        lastWaveSize = banned;
        lastWaveAt = System.currentTimeMillis();
        plugin.getLog().punishment("BAN-WAVE executed: " + banned + " of " + wave.size() + " banned");
        if (banned > 0 && c.bool("punishments.ban-wave.announce", true)) {
            String msg = c.str("punishments.ban-wave.announcement", "&2&lBAN WAVE &8» &f%count% &aplayers were removed from the game. &fPlay fair!")
                    .replace("%count%", String.valueOf(banned));
            for (org.bukkit.entity.Player p : plugin.getServer().getOnlinePlayers()) p.sendMessage(Text.color(msg));
            plugin.getServer().getConsoleSender().sendMessage(Text.color(msg));
        }
        return banned;
    }
}
