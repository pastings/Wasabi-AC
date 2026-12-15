package dev.wasabi.storage;

import dev.wasabi.storage.Records.FlagRecord;
import dev.wasabi.storage.Records.PlayerProfile;
import dev.wasabi.storage.Records.PunishmentRecord;
import dev.wasabi.storage.Records.StaffActionRecord;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistence back-end. All methods are blocking and are only ever called from the
 * {@link StorageManager} worker thread (or synchronously during startup / shutdown).
 */
public interface Storage {

    String getName();

    void init() throws Exception;

    void close();

    long insertBan(BanRecord ban) throws Exception;

    void updateBanLifted(long id, String by, long at) throws Exception;

    List<BanRecord> loadActiveBans() throws Exception;

    List<BanRecord> banHistory(UUID uuid) throws Exception;

    void insertPunishment(PunishmentRecord r) throws Exception;

    List<PunishmentRecord> punishmentHistory(UUID uuid, int limit) throws Exception;

    void insertFlags(List<FlagRecord> flags) throws Exception;

    List<FlagRecord> recentFlags(UUID uuid, int limit) throws Exception;

    void insertStaffAction(StaffActionRecord r) throws Exception;

    void saveProfile(PlayerProfile p) throws Exception;

    PlayerProfile loadProfile(UUID uuid) throws Exception;

    /** Case-insensitive name lookup of the last known UUID. */
    UUID lookupUuid(String name) throws Exception;

    void saveViolations(UUID uuid, Map<String, Double> vls, long time) throws Exception;

    /** @return map of check -> vl, plus the key "__time" holding the save time in ms. */
    Map<String, Double> loadViolations(UUID uuid) throws Exception;

    void setFrozen(UUID uuid, boolean frozen) throws Exception;

    Set<UUID> loadFrozen() throws Exception;
}
