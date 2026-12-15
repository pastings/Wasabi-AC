package dev.wasabi.checks.combat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.player.PlayerData;

/**
 * KillAura bot test (in the spirit of AntiHaxerMan). When a player is suspected of combat cheats, or when staff run
 * {@code /wasabi bot <player>}, a fake player that only the suspect can see orbits behind them for a few seconds.
 * A legitimate player cannot hit it: it stays outside their field of view, so their crosshair is never on it. Most
 * KillAura modules attack every player in range, including ones behind them, so hitting the bot repeatedly while
 * it is outside the field of view (with the lag-compensated position the client could have seen) is conclusive.
 * <p>
 * The bot is spawned and moved by {@link dev.wasabi.moderation.BotManager}; this class only decides and flags.
 * Limitations: auras that filter invisible, unnamed or tab-less players, or that only attack the entity the server
 * reports as attacking them, will not take the bait. A clean bot test is therefore never evidence of innocence.
 */
public final class AuraBotCheck extends Check {

    public AuraBotCheck() {
        super("AuraBot", CheckCategory.COMBAT, "Hitting a hidden test bot behind the player", true);
    }

    public int minBlindHits() {
        return optInt("min-blind-hits", 3);
    }

    public double fov() {
        return opt("fov-degrees", 90);
    }

    public int durationTicks() {
        return optInt("duration-ticks", 100);
    }

    public double distance() {
        return opt("distance", 2.3);
    }

    public boolean autoSpawn() {
        return optBool("auto-spawn", true);
    }

    public double autoSpawnVl() {
        return opt("auto-spawn-vl", 4.0);
    }

    public int cooldownSeconds() {
        return optInt("cooldown-seconds", 90);
    }

    public boolean invisible() {
        return optBool("invisible", false);
    }

    public boolean usable() {
        return getSettings().enabled;
    }

    /** Called by the bot manager when a test run ends. */
    public void report(PlayerData d, int hits, int blindHits, int ticks, double closestAngle) {
        if (blindHits >= minBlindHits()) {
            flag(d, Math.min(3.0, blindHits / (double) minBlindHits()), "hit the hidden bot " + blindHits + "x outside the field of view ("
                    + hits + " hits in " + (ticks / 20.0) + "s, nearest angle " + Math.round(closestAngle) + "°)");
        } else if (hits > 0) {
            debug(d, "bot test: " + hits + " hits, " + blindHits + " blind (below " + minBlindHits() + ")");
        }
    }
}
