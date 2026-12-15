package dev.wasabi.storage;

import dev.wasabi.storage.Records.FlagRecord;
import dev.wasabi.storage.Records.PlayerProfile;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Records.StaffActionRecord;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Flat-file fallback storage (used when storage.type is "yaml" or when the SQLite driver is unavailable).
 * Bans, profiles, violations and freeze state live in YAML files; flags, punishments and staff actions are
 * appended to tab-separated files with a bounded in-memory index for recent lookups.
 */
public final class YamlStorage implements Storage {

    private final File dir;
    private YamlConfiguration bans;
    private YamlConfiguration profiles;
    private YamlConfiguration violations;
    private YamlConfiguration frozen;
    private final Map<UUID, List<FlagRecord>> recentFlags = new HashMap<UUID, List<FlagRecord>>();
    private final Map<UUID, List<PunishmentRecord>> recentPunishments = new HashMap<UUID, List<PunishmentRecord>>();
    private long nextBanId = 1;

    public YamlStorage(File dir) {
        this.dir = dir;
    }

    @Override
    public String getName() {
        return "YAML (" + dir.getName() + "/)";
    }

    @Override
    public void init() throws Exception {
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        bans = load("bans.yml");
        profiles = load("profiles.yml");
        violations = load("violations.yml");
        frozen = load("frozen.yml");
        nextBanId = bans.getLong("next-id", 1);
    }

    private YamlConfiguration load(String name) throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        File f = new File(dir, name);
        if (f.exists()) y.load(f);
        return y;
    }

    private void save(YamlConfiguration y, String name) throws IOException {
        File tmp = new File(dir, name + ".tmp");
        y.save(tmp);
        File target = new File(dir, name);
        if (target.exists() && !target.delete()) throw new IOException("Cannot replace " + target);
        if (!tmp.renameTo(target)) throw new IOException("Cannot move " + tmp + " to " + target);
    }

    private void append(String name, String line) throws IOException {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(dir, name), true), StandardCharsets.UTF_8)) {
            w.write(line);
            w.write('\n');
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    @Override
    public void close() {
        // files are written eagerly; nothing to release
    }

    @Override
    public long insertBan(BanRecord b) throws Exception {
        long id = nextBanId++;
        String p = "bans." + id;
        bans.set(p + ".uuid", b.getUuid().toString());
        bans.set(p + ".name", b.getName());
        bans.set(p + ".reason", b.getReason());
        bans.set(p + ".staff", b.getStaff());
        bans.set(p + ".created", b.getCreated());
        bans.set(p + ".expires", b.getExpires());
        bans.set(p + ".automatic", b.isAutomatic());
        bans.set(p + ".active", b.isActive());
        bans.set("next-id", nextBanId);
        save(bans, "bans.yml");
        return id;
    }

    @Override
    public void updateBanLifted(long id, String by, long at) throws Exception {
        String p = "bans." + id;
        if (!bans.contains(p)) return;
        bans.set(p + ".active", false);
        bans.set(p + ".removed-by", by);
        bans.set(p + ".removed-at", at);
        save(bans, "bans.yml");
    }

    private List<BanRecord> readBans(UUID filter, boolean activeOnly) {
        List<BanRecord> out = new ArrayList<BanRecord>();
        ConfigurationSection s = bans.getConfigurationSection("bans");
        if (s == null) return out;
        for (String key : s.getKeys(false)) {
            ConfigurationSection b = s.getConfigurationSection(key);
            if (b == null) continue;
            UUID uuid = UUID.fromString(b.getString("uuid"));
            if (filter != null && !filter.equals(uuid)) continue;
            boolean active = b.getBoolean("active");
            if (activeOnly && !active) continue;
            out.add(new BanRecord(Long.parseLong(key), uuid, b.getString("name"), b.getString("reason"), b.getString("staff"),
                    b.getLong("created"), b.getLong("expires"), b.getBoolean("automatic"), active,
                    b.getString("removed-by"), b.getLong("removed-at")));
        }
        return out;
    }

    @Override
    public List<BanRecord> loadActiveBans() {
        return readBans(null, true);
    }

    @Override
    public List<BanRecord> banHistory(UUID uuid) {
        return readBans(uuid, false);
    }

    @Override
    public void insertPunishment(PunishmentRecord r) throws Exception {
        append("punishments.tsv", r.time + "\t" + r.uuid + "\t" + clean(r.name) + "\t" + clean(r.type) + "\t"
                + clean(r.reason) + "\t" + clean(r.staff) + "\t" + r.automatic);
        List<PunishmentRecord> l = recentPunishments.get(r.uuid);
        if (l == null) recentPunishments.put(r.uuid, l = new ArrayList<PunishmentRecord>());
        l.add(0, r);
        if (l.size() > 50) l.remove(l.size() - 1);
    }

    @Override
    public List<PunishmentRecord> punishmentHistory(UUID uuid, int limit) {
        List<PunishmentRecord> l = recentPunishments.get(uuid);
        if (l == null) return new ArrayList<PunishmentRecord>();
        return new ArrayList<PunishmentRecord>(l.subList(0, Math.min(limit, l.size())));
    }

    @Override
    public void insertFlags(List<FlagRecord> flags) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (FlagRecord f : flags) {
            sb.append(f.time).append('\t').append(f.uuid).append('\t').append(clean(f.name)).append('\t').append(f.check)
                    .append('\t').append(f.vl).append('\t').append(f.ping).append('\t').append(f.tps).append('\t')
                    .append(clean(f.world)).append('\t').append(f.x).append('\t').append(f.y).append('\t').append(f.z)
                    .append('\t').append(clean(f.info)).append('\n');
            List<FlagRecord> l = recentFlags.get(f.uuid);
            if (l == null) recentFlags.put(f.uuid, l = new ArrayList<FlagRecord>());
            l.add(0, f);
            if (l.size() > 100) l.remove(l.size() - 1);
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
            append("flags.tsv", sb.toString());
        }
    }

    @Override
    public List<FlagRecord> recentFlags(UUID uuid, int limit) {
        List<FlagRecord> l = recentFlags.get(uuid);
        if (l == null) return new ArrayList<FlagRecord>();
        return new ArrayList<FlagRecord>(l.subList(0, Math.min(limit, l.size())));
    }

    @Override
    public void insertStaffAction(StaffActionRecord r) throws Exception {
        append("staff-actions.tsv", r.time + "\t" + clean(r.staff) + "\t" + clean(r.action) + "\t" + clean(r.target) + "\t" + clean(r.details));
    }

    @Override
    public void saveProfile(PlayerProfile p) throws Exception {
        String k = "profiles." + p.uuid;
        profiles.set(k + ".name", p.name);
        profiles.set(k + ".first-seen", p.firstSeen);
        profiles.set(k + ".last-seen", p.lastSeen);
        profiles.set(k + ".playtime", p.playtimeMs);
        profiles.set(k + ".sessions", p.sessions);
        profiles.set(k + ".clean-sessions", p.cleanSessions);
        profiles.set(k + ".total-flags", p.totalFlags);
        profiles.set(k + ".alerts", p.alerts);
        profiles.set(k + ".verbose", p.verbose);
        save(profiles, "profiles.yml");
    }

    @Override
    public PlayerProfile loadProfile(UUID uuid) {
        ConfigurationSection s = profiles.getConfigurationSection("profiles." + uuid);
        if (s == null) return null;
        PlayerProfile p = new PlayerProfile(uuid, s.getString("name"));
        p.firstSeen = s.getLong("first-seen");
        p.lastSeen = s.getLong("last-seen");
        p.playtimeMs = s.getLong("playtime");
        p.sessions = s.getInt("sessions");
        p.cleanSessions = s.getInt("clean-sessions");
        p.totalFlags = s.getLong("total-flags");
        p.alerts = s.getBoolean("alerts", true);
        p.verbose = s.getBoolean("verbose", false);
        return p;
    }

    @Override
    public UUID lookupUuid(String name) {
        ConfigurationSection s = profiles.getConfigurationSection("profiles");
        if (s == null) return null;
        String lower = name.toLowerCase(Locale.ROOT);
        UUID best = null;
        long bestSeen = -1;
        for (String key : s.getKeys(false)) {
            String n = s.getString(key + ".name");
            if (n != null && n.toLowerCase(Locale.ROOT).equals(lower)) {
                long seen = s.getLong(key + ".last-seen");
                if (seen > bestSeen) {
                    bestSeen = seen;
                    best = UUID.fromString(key);
                }
            }
        }
        return best;
    }

    @Override
    public void saveViolations(UUID uuid, Map<String, Double> vls, long time) throws Exception {
        violations.set(uuid.toString(), null);
        for (Map.Entry<String, Double> e : vls.entrySet()) {
            if (e.getValue() > 0) violations.set(uuid + ".vl." + e.getKey(), e.getValue());
        }
        violations.set(uuid + ".time", time);
        save(violations, "violations.yml");
    }

    @Override
    public Map<String, Double> loadViolations(UUID uuid) {
        Map<String, Double> out = new HashMap<String, Double>();
        ConfigurationSection s = violations.getConfigurationSection(uuid + ".vl");
        if (s != null) {
            for (String k : s.getKeys(false)) out.put(k, s.getDouble(k));
            out.put("__time", (double) violations.getLong(uuid + ".time"));
        }
        return out;
    }

    @Override
    public void setFrozen(UUID uuid, boolean value) throws Exception {
        List<String> l = new ArrayList<String>(frozen.getStringList("frozen"));
        l.remove(uuid.toString());
        if (value) l.add(uuid.toString());
        frozen.set("frozen", l);
        save(frozen, "frozen.yml");
    }

    @Override
    public Set<UUID> loadFrozen() {
        Set<UUID> out = new HashSet<UUID>();
        for (String s : frozen.getStringList("frozen")) out.add(UUID.fromString(s));
        return out;
    }
}
