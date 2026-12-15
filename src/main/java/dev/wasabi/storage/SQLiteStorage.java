package dev.wasabi.storage;

import dev.wasabi.storage.Records.FlagRecord;
import dev.wasabi.storage.Records.PlayerProfile;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Records.StaffActionRecord;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * SQLite storage using plain JDBC. The SQLite driver (org.sqlite.JDBC) ships inside every Spigot 1.8.8
 * server jar, so no extra dependency is required. A single connection is used by the single storage thread.
 */
public final class SQLiteStorage implements Storage {

    private final File file;
    private Connection connection;

    public SQLiteStorage(File file) {
        this.file = file;
    }

    @Override
    public String getName() {
        return "SQLite (" + file.getName() + ")";
    }

    @Override
    public void init() throws Exception {
        Class.forName("org.sqlite.JDBC");
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new SQLException("Cannot create " + parent);
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("PRAGMA journal_mode=WAL");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_bans (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL, name TEXT, reason TEXT, staff TEXT, created INTEGER, expires INTEGER, automatic INTEGER, active INTEGER, removed_by TEXT, removed_at INTEGER)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_bans_uuid ON wasabi_bans(uuid)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_punishments (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT, name TEXT, type TEXT, reason TEXT, staff TEXT, automatic INTEGER, time INTEGER)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_pun_uuid ON wasabi_punishments(uuid)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_flags (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT, name TEXT, check_name TEXT, vl REAL, info TEXT, ping INTEGER, tps REAL, world TEXT, x REAL, y REAL, z REAL, time INTEGER)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_flags_uuid ON wasabi_flags(uuid, time)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_staff_actions (id INTEGER PRIMARY KEY AUTOINCREMENT, staff TEXT, action TEXT, target TEXT, details TEXT, time INTEGER)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_profiles (uuid TEXT PRIMARY KEY, name TEXT, name_lower TEXT, first_seen INTEGER, last_seen INTEGER, playtime INTEGER, sessions INTEGER, clean_sessions INTEGER, total_flags INTEGER, alerts INTEGER, verbose INTEGER)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_profiles_name ON wasabi_profiles(name_lower)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_violations (uuid TEXT, check_name TEXT, vl REAL, time INTEGER, PRIMARY KEY(uuid, check_name))");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wasabi_frozen (uuid TEXT PRIMARY KEY)");
        }
    }

    @Override
    public void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                throw new IllegalStateException("Failed to close SQLite connection", e);
            }
            connection = null;
        }
    }

    @Override
    public long insertBan(BanRecord b) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO wasabi_bans (uuid,name,reason,staff,created,expires,automatic,active,removed_by,removed_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, b.getUuid().toString());
            ps.setString(2, b.getName());
            ps.setString(3, b.getReason());
            ps.setString(4, b.getStaff());
            ps.setLong(5, b.getCreated());
            ps.setLong(6, b.getExpires());
            ps.setInt(7, b.isAutomatic() ? 1 : 0);
            ps.setInt(8, b.isActive() ? 1 : 0);
            ps.setString(9, b.getRemovedBy());
            ps.setLong(10, b.getRemovedAt());
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
            }
        }
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT last_insert_rowid()")) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    @Override
    public void updateBanLifted(long id, String by, long at) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement("UPDATE wasabi_bans SET active=0, removed_by=?, removed_at=? WHERE id=?")) {
            ps.setString(1, by);
            ps.setLong(2, at);
            ps.setLong(3, id);
            ps.executeUpdate();
        }
    }

    @Override
    public List<BanRecord> loadActiveBans() throws Exception {
        List<BanRecord> out = new ArrayList<BanRecord>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM wasabi_bans WHERE active=1");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(readBan(rs));
        }
        return out;
    }

    @Override
    public List<BanRecord> banHistory(UUID uuid) throws Exception {
        List<BanRecord> out = new ArrayList<BanRecord>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM wasabi_bans WHERE uuid=? ORDER BY created DESC")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readBan(rs));
            }
        }
        return out;
    }

    private static BanRecord readBan(ResultSet rs) throws SQLException {
        return new BanRecord(rs.getLong("id"), UUID.fromString(rs.getString("uuid")), rs.getString("name"),
                rs.getString("reason"), rs.getString("staff"), rs.getLong("created"), rs.getLong("expires"),
                rs.getInt("automatic") == 1, rs.getInt("active") == 1, rs.getString("removed_by"), rs.getLong("removed_at"));
    }

    @Override
    public void insertPunishment(PunishmentRecord r) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO wasabi_punishments (uuid,name,type,reason,staff,automatic,time) VALUES (?,?,?,?,?,?,?)")) {
            ps.setString(1, r.uuid.toString());
            ps.setString(2, r.name);
            ps.setString(3, r.type);
            ps.setString(4, r.reason);
            ps.setString(5, r.staff);
            ps.setInt(6, r.automatic ? 1 : 0);
            ps.setLong(7, r.time);
            ps.executeUpdate();
        }
    }

    @Override
    public List<PunishmentRecord> punishmentHistory(UUID uuid, int limit) throws Exception {
        List<PunishmentRecord> out = new ArrayList<PunishmentRecord>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM wasabi_punishments WHERE uuid=? ORDER BY time DESC LIMIT ?")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new PunishmentRecord(uuid, rs.getString("name"), rs.getString("type"), rs.getString("reason"),
                            rs.getString("staff"), rs.getInt("automatic") == 1, rs.getLong("time")));
                }
            }
        }
        return out;
    }

    @Override
    public void insertFlags(List<FlagRecord> flags) throws Exception {
        if (flags.isEmpty()) return;
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO wasabi_flags (uuid,name,check_name,vl,info,ping,tps,world,x,y,z,time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (FlagRecord f : flags) {
                ps.setString(1, f.uuid.toString());
                ps.setString(2, f.name);
                ps.setString(3, f.check);
                ps.setDouble(4, f.vl);
                ps.setString(5, f.info);
                ps.setInt(6, f.ping);
                ps.setDouble(7, f.tps);
                ps.setString(8, f.world);
                ps.setDouble(9, f.x);
                ps.setDouble(10, f.y);
                ps.setDouble(11, f.z);
                ps.setLong(12, f.time);
                ps.addBatch();
            }
            ps.executeBatch();
            connection.commit();
        } catch (Exception e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    @Override
    public List<FlagRecord> recentFlags(UUID uuid, int limit) throws Exception {
        List<FlagRecord> out = new ArrayList<FlagRecord>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM wasabi_flags WHERE uuid=? ORDER BY time DESC LIMIT ?")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new FlagRecord(uuid, rs.getString("name"), rs.getString("check_name"), rs.getDouble("vl"),
                            rs.getString("info"), rs.getInt("ping"), rs.getDouble("tps"), rs.getString("world"),
                            rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"), rs.getLong("time")));
                }
            }
        }
        return out;
    }

    @Override
    public void insertStaffAction(StaffActionRecord r) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO wasabi_staff_actions (staff,action,target,details,time) VALUES (?,?,?,?,?)")) {
            ps.setString(1, r.staff);
            ps.setString(2, r.action);
            ps.setString(3, r.target);
            ps.setString(4, r.details);
            ps.setLong(5, r.time);
            ps.executeUpdate();
        }
    }

    @Override
    public void saveProfile(PlayerProfile p) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR REPLACE INTO wasabi_profiles (uuid,name,name_lower,first_seen,last_seen,playtime,sessions,clean_sessions,total_flags,alerts,verbose) VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, p.uuid.toString());
            ps.setString(2, p.name);
            ps.setString(3, p.name == null ? null : p.name.toLowerCase(Locale.ROOT));
            ps.setLong(4, p.firstSeen);
            ps.setLong(5, p.lastSeen);
            ps.setLong(6, p.playtimeMs);
            ps.setInt(7, p.sessions);
            ps.setInt(8, p.cleanSessions);
            ps.setLong(9, p.totalFlags);
            ps.setInt(10, p.alerts ? 1 : 0);
            ps.setInt(11, p.verbose ? 1 : 0);
            ps.executeUpdate();
        }
    }

    @Override
    public PlayerProfile loadProfile(UUID uuid) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM wasabi_profiles WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                PlayerProfile p = new PlayerProfile(uuid, rs.getString("name"));
                p.firstSeen = rs.getLong("first_seen");
                p.lastSeen = rs.getLong("last_seen");
                p.playtimeMs = rs.getLong("playtime");
                p.sessions = rs.getInt("sessions");
                p.cleanSessions = rs.getInt("clean_sessions");
                p.totalFlags = rs.getLong("total_flags");
                p.alerts = rs.getInt("alerts") == 1;
                p.verbose = rs.getInt("verbose") == 1;
                return p;
            }
        }
    }

    @Override
    public UUID lookupUuid(String name) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement("SELECT uuid FROM wasabi_profiles WHERE name_lower=? ORDER BY last_seen DESC LIMIT 1")) {
            ps.setString(1, name.toLowerCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString(1)) : null;
            }
        }
    }

    @Override
    public void saveViolations(UUID uuid, Map<String, Double> vls, long time) throws Exception {
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement del = connection.prepareStatement("DELETE FROM wasabi_violations WHERE uuid=?")) {
                del.setString(1, uuid.toString());
                del.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement("INSERT INTO wasabi_violations (uuid,check_name,vl,time) VALUES (?,?,?,?)")) {
                for (Map.Entry<String, Double> e : vls.entrySet()) {
                    if (e.getValue() <= 0) continue;
                    ps.setString(1, uuid.toString());
                    ps.setString(2, e.getKey());
                    ps.setDouble(3, e.getValue());
                    ps.setLong(4, time);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            connection.commit();
        } catch (Exception e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    @Override
    public Map<String, Double> loadViolations(UUID uuid) throws Exception {
        Map<String, Double> out = new HashMap<String, Double>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT check_name, vl, time FROM wasabi_violations WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getDouble(2));
                    out.put("__time", (double) rs.getLong(3));
                }
            }
        }
        return out;
    }

    @Override
    public void setFrozen(UUID uuid, boolean frozen) throws Exception {
        String sql = frozen ? "INSERT OR IGNORE INTO wasabi_frozen (uuid) VALUES (?)" : "DELETE FROM wasabi_frozen WHERE uuid=?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
    }

    @Override
    public Set<UUID> loadFrozen() throws Exception {
        Set<UUID> out = new HashSet<UUID>();
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT uuid FROM wasabi_frozen")) {
            while (rs.next()) out.add(UUID.fromString(rs.getString(1)));
        }
        return out;
    }
}
