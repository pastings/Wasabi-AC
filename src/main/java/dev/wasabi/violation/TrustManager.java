package dev.wasabi.violation;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.player.PlayerData;
import dev.wasabi.storage.Records.PlayerProfile;

/**
 * Optional player baseline. Players with a long, clean history receive a bounded reduction of the VL added by
 * heuristic checks. It never makes anyone immune:
 * <ul>
 *   <li>the reduction is capped by {@code trust.max-reduction} (default 25%, max 90%);</li>
 *   <li>checks marked as exploit checks (impossible packets, crash exploits) are never reduced;</li>
 *   <li>trust decays with the player's own flag rate, so continued cheating removes it quickly.</li>
 * </ul>
 */
public final class TrustManager {

    private final Wasabi plugin;

    public TrustManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    /** Trust score in [0, 1]. */
    public double score(PlayerData d) {
        WasabiConfig c = plugin.getConfiguration();
        if (!c.bool("trust.enabled", false)) return 0;
        PlayerProfile p = d.profile;
        if (p == null) return 0;
        double requiredSessions = Math.max(1, c.num("trust.required-clean-sessions", 10));
        double requiredHours = Math.max(0.1, c.num("trust.required-playtime-hours", 10));
        double sessions = Math.min(1, p.cleanSessions / requiredSessions);
        double hours = Math.min(1, (p.playtimeMs / 3_600_000.0) / requiredHours);
        double hoursPlayed = Math.max(1, p.playtimeMs / 3_600_000.0);
        double flagRate = (p.totalFlags + d.sessionFlags) / hoursPlayed;
        double flagPenalty = Math.min(1, flagRate / Math.max(1, c.num("trust.flags-per-hour-for-zero-trust", 20)));
        // current session behaviour weighs immediately
        double sessionPenalty = Math.min(1, d.sessionFlags / Math.max(1, c.num("trust.session-flags-for-zero-trust", 15)));
        return Math.max(0, sessions * hours * (1 - flagPenalty) * (1 - sessionPenalty));
    }

    /** Multiplier applied to heuristic VL additions, in [1 - max-reduction, 1]. */
    public double multiplier(PlayerData d) {
        double max = Math.max(0, Math.min(0.9, plugin.getConfiguration().num("trust.max-reduction", 0.25)));
        return 1.0 - score(d) * max;
    }
}
