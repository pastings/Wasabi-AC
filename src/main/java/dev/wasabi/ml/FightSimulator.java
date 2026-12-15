package dev.wasabi.ml;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Synthetic 1.8.9 fights for the learned combat model: legit play styles against blatant and humanised cheats, fed
 * through {@link CombatFeatures} exactly like live fights.
 * <p>
 * The world model: a target strafes around the player (direction changes, stops, jumps with vanilla jump physics),
 * the client renders it a third of the way per tick and one round trip late. Humans see it a reaction time later
 * still, turn by whole mouse counts of their sensitivity (float maths as in the client), over- and undershoot, pause
 * and flick, and click with irregular intervals. Each cheat profile is a rotation / clicking method of real clients.
 * <p>
 * This is how the model knows the cheat families before a server has labelled fights of its own; it is no substitute
 * for them. Real players are more varied than any simulation, which is why real labelled fights are weighted higher
 * when both are used, and why CombatModel ships experimental.
 */
public final class FightSimulator {

    /** Simulated play style. */
    public enum Profile {
        CASUAL(0, "casual player"), SKILLED(0, "skilled tracker"), FLICKER(0, "high-sensitivity flicker"),
        BUTTERFLY(0, "butterfly / jitter clicker"), LAGGY(0, "high-ping player"), LOW_SENS(0, "low-sensitivity player"),
        DRAG_CLICKER(0, "drag clicker"),
        SNAP_AURA(1, "snap KillAura"), LOCK_AURA(1, "lock KillAura"), SMOOTH_AIMBOT(1, "smooth aimbot"),
        SPEED_CAP(1, "speed-capped rotations"), TABLE_RANDOM(1, "randomiser-table rotations"), ROUNDED(1, "rounded rotations"),
        JITTER(1, "jitter rotations"), EASED(1, "eased rotations"), BEZIER(1, "bezier-curve rotations"),
        MULTIPOINT(1, "multipoint aim"), HUMANISED_AIMBOT(1, "humanised aimbot"),
        AIM_ASSIST(1, "aim assist"), AUTOCLICKER(1, "autoclicker only (human aim)");

        public final int label;
        public final String description;

        Profile(int label, String description) {
            this.label = label;
            this.description = description;
        }
    }

    private FightSimulator() {
    }

    /** {@code players} players of every profile, {@code windows} feature windows each. Player ids are "sim:profile:n". */
    public static List<ModelTrainer.Sample> generate(int players, int windows, int windowTicks, long seed) {
        return generate(players, players, windows, windowTicks, seed);
    }

    /**
     * {@code players} players of every cheat profile and {@code legitPlayers} of every legit one. More legit players
     * cover more of the legit population's tail (unusually good aim), which is where false positives come from.
     */
    public static List<ModelTrainer.Sample> generate(int players, int legitPlayers, int windows, int windowTicks, long seed) {
        List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>();
        for (Profile p : Profile.values()) {
            for (int i = 0; i < (p.label == 0 ? legitPlayers : players); i++) {
                fights(out, p, "sim:" + p.name().toLowerCase(java.util.Locale.ROOT) + ":" + i, windows, windowTicks,
                        new Random(mix(seed * 1000003L + p.ordinal() * 7919L + i)));
            }
        }
        return out;
    }

    /** Fresh legit players only (for threshold calibration), ids "cal:profile:n". */
    public static List<ModelTrainer.Sample> legitCrowd(int players, int windows, int windowTicks, long seed) {
        List<ModelTrainer.Sample> out = new ArrayList<ModelTrainer.Sample>();
        for (Profile p : Profile.values()) {
            if (p.label != 0) continue;
            for (int i = 0; i < players; i++) {
                fights(out, p, "cal:" + p.name().toLowerCase(java.util.Locale.ROOT) + ":" + i, windows, windowTicks,
                        new Random(mix(seed * 2000003L + p.ordinal() * 104729L + i)));
            }
        }
        return out;
    }

    /** Simulates one player until {@code windows} windows are made. */
    public static void fights(List<ModelTrainer.Sample> out, Profile prof, String id, int windows, int windowTicks, Random r) {
        CombatFeatures cf = new CombatFeatures(windowTicks);
        boolean human = prof.label == 0 || prof == Profile.AIM_ASSIST || prof == Profile.AUTOCLICKER;
        float sens;
        switch (prof) {
            case FLICKER: sens = 0.75F + r.nextFloat() * 0.25F; break;
            case LOW_SENS: sens = 0.05F + r.nextFloat() * 0.15F; break;
            default: sens = 0.15F + r.nextFloat() * 0.75F;
        }
        float f = sens * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        float step = f1 * 0.15F;
        int ping = prof == Profile.LAGGY ? 6 + r.nextInt(8) : r.nextInt(6);
        boolean skilled = prof == Profile.SKILLED;
        int reaction = skilled ? 1 + r.nextInt(2) : 2 + r.nextInt(5);
        double gain = skilled ? 0.6 + r.nextDouble() * 0.35 : 0.2 + r.nextDouble() * 0.45;
        double noise = skilled ? 0.5 : prof == Profile.FLICKER ? 2.5 : 1.5;
        double gainSpread = skilled ? 0.2 : 0.5;
        double flickRate = prof == Profile.FLICKER ? 0.06 : 0.02;
        boolean gridFix = r.nextBoolean();
        double share = 0.25 + r.nextDouble() * 0.4;
        double cap = 2.5 + r.nextDouble() * 3;
        double assist = 0.1 + r.nextDouble() * 0.2;
        // domain randomisation: every simulated player gets their own opponent behaviour and connection
        double distBase = 1.9 + r.nextDouble() * 1.1, strafeScale = 0.5 + r.nextDouble(), turnProb = 0.02 + r.nextDouble() * 0.05;
        double jumpProb = 0.02 + r.nextDouble() * 0.08, pingJitter = r.nextDouble() * 0.15;
        // many rotation modules leave pitch alone inside a deadzone
        double deadzone = prof.label == 1 && !human && r.nextBoolean() ? r.nextDouble() * 3 : 0;
        double bzProg = 1, bzTotal = 0, bzTotalP = 0, bzC1 = 0.3, bzC2 = 0.8;
        int bzDur = 5, mpTicks = 0;
        double mpY = 0, mpP = 0;
        double[] table = new double[4 + r.nextInt(5)];
        for (int i = 0; i < table.length; i++) table[i] = 1.5 + r.nextDouble() * 8;
        // clicking
        // most rotation cheats are used with the client's autoclicker, not all: the model must not rely on clicking alone
        boolean autoClick = prof.label == 1 && prof != Profile.AIM_ASSIST && prof != Profile.HUMANISED_AIMBOT
                && (prof == Profile.AUTOCLICKER || r.nextDouble() < 0.7);
        if (prof == Profile.HUMANISED_AIMBOT && r.nextBoolean()) autoClick = true;
        double cps = autoClick ? 9 + r.nextDouble() * 6 : prof == Profile.BUTTERFLY ? 13 + r.nextDouble() * 5 : 6 + r.nextDouble() * 5;
        int clickMode = r.nextInt(3); // autoclicker: 0 uniform, 1 tight gaussian, 2 gaussian with "humanised" spikes

        float yaw = (float) (r.nextDouble() * 720 - 360), pitch = 5;
        double tAngle = r.nextDouble() * 360, strafe = 0, tH = 0, tVy = 0;
        double vx = 0, vy = 0, vz = 0;
        int dir = 1, nextClick = 1, made = 0;
        double ease = 0;
        double[] bear = new double[64], bearP = new double[64];
        int t = 0;
        while (made < windows) {
            if (r.nextDouble() < turnProb) dir = -dir;
            double speed = r.nextDouble() < 0.1 ? 0 : (3 + r.nextDouble() * 4) * strafeScale;
            strafe = strafe * 0.6 + dir * speed * 0.4;
            tAngle += strafe;
            if (tH <= 0 && r.nextDouble() < jumpProb) tVy = 0.42;
            if (tH > 0 || tVy > 0) {
                tH += tVy;
                tVy = (tVy - 0.08) * 0.98;
                if (tH <= 0) {
                    tH = 0;
                    tVy = 0;
                }
            }
            double tDist = distBase + Math.sin(t * 0.05 + r.nextDouble() * 0.1) * 0.5;
            if (prof == Profile.SNAP_AURA || prof == Profile.LOCK_AURA) tDist += 0.5; // auras hit from further away
            double sx = -Math.sin(Math.toRadians(tAngle)) * tDist, sz = Math.cos(Math.toRadians(tAngle)) * tDist;
            if (t == 0) {
                vx = sx;
                vz = sz;
                vy = tH;
            } else {
                vx += (sx - vx) / 3;
                vz += (sz - vz) / 3;
                vy += (tH - vy) / 3;
            }
            double h = Math.sqrt(vx * vx + vz * vz);
            double b = Math.toDegrees(Math.atan2(-vx, vz));
            double bp = -Math.toDegrees(Math.atan2(vy + 0.9 - 1.62, h));
            bear[t & 63] = b;
            bearP[t & 63] = bp;
            int lag = Math.max(0, ping + (r.nextDouble() < pingJitter ? r.nextInt(3) - 1 : 0));
            double seenY = bear[(t - lag + 64) & 63], seenP = bearP[(t - lag + 64) & 63];
            double errY = wrap(seenY - yaw), errP = seenP - pitch;

            boolean swing = false;
            if (--nextClick <= 0) {
                swing = true;
                double mean = 20.0 / cps;
                if (autoClick) {
                    switch (clickMode) {
                        case 0: nextClick = 1 + r.nextInt((int) Math.max(1, Math.round(mean * 2 - 1))); break;
                        case 1: nextClick = (int) Math.max(1, Math.round(mean + r.nextGaussian() * 0.3)); break;
                        default: nextClick = (int) Math.max(1, Math.round(mean + r.nextGaussian() * 0.5 + (r.nextDouble() < 0.1 ? 2 : 0)));
                    }
                } else if (prof == Profile.DRAG_CLICKER) {
                    // drag clicking: bursts of near-every-tick clicks, then a pause to drag again
                    nextClick = r.nextDouble() < 0.08 ? 6 + r.nextInt(10) : r.nextDouble() < 0.75 ? 1 : 2 + r.nextInt(2);
                } else if (prof == Profile.BUTTERFLY) {
                    nextClick = r.nextDouble() < 0.35 ? 1 : (int) Math.max(1, Math.round(mean * 1.4 + r.nextGaussian() * mean * 0.6));
                } else {
                    nextClick = (int) Math.max(1, Math.round(mean + r.nextGaussian() * mean * 0.35 + (r.nextDouble() < 0.05 ? 4 : 0)));
                }
            }

            double dy, dp;
            boolean grid = true;
            switch (prof) {
                case SNAP_AURA:
                    if (swing) {
                        dy = errY + r.nextGaussian() * 1.5;
                        dp = errP + r.nextGaussian();
                    } else {
                        dy = r.nextGaussian() * 0.3;
                        dp = 0;
                    }
                    grid = gridFix;
                    break;
                case LOCK_AURA:
                    dy = wrap(b - yaw) + r.nextGaussian() * 0.1;
                    dp = bp - pitch;
                    grid = gridFix;
                    break;
                case SMOOTH_AIMBOT:
                    dy = errY * share;
                    dp = errP * share;
                    grid = gridFix;
                    break;
                case SPEED_CAP:
                    dy = Math.abs(errY) > cap ? Math.signum(errY) * cap : errY;
                    dp = Math.abs(errP) > cap ? Math.signum(errP) * cap : errP;
                    grid = gridFix;
                    break;
                case TABLE_RANDOM:
                    dy = Math.abs(errY) < 2 ? 0 : Math.signum(errY) * table[r.nextInt(table.length)];
                    dp = Math.abs(errP) > 1 ? Math.signum(errP) * table[0] * 0.3 : 0;
                    grid = gridFix;
                    break;
                case ROUNDED:
                    dy = Math.round(errY * share * 10) / 10.0;
                    dp = Math.round(errP * share * 10) / 10.0;
                    grid = false;
                    break;
                case JITTER:
                    dy = errY * share + (t % 2 == 0 ? 1 : -1) * (2 + r.nextDouble() * 4);
                    dp = errP * share + r.nextGaussian();
                    grid = gridFix;
                    break;
                case EASED:
                    ease = Math.abs(errY) < 3 ? 0 : Math.min(Math.abs(errY), ease + 0.6 + share);
                    dy = Math.signum(errY) * ease;
                    dp = errP * share;
                    grid = gridFix;
                    break;
                case BEZIER: {
                    // rotation along a cubic Bezier ease from the current view to the target, re-planned per curve
                    if (bzProg >= 1 && Math.abs(errY) > 1.5) {
                        bzProg = 0;
                        bzTotal = errY;
                        bzTotalP = errP;
                        bzDur = 3 + r.nextInt(6);
                        bzC1 = 0.05 + r.nextDouble() * 0.45;
                        bzC2 = 0.55 + r.nextDouble() * 0.45;
                    }
                    if (bzProg < 1) {
                        double t1 = Math.min(1, bzProg + 1.0 / bzDur);
                        double step1 = bezier(t1, bzC1, bzC2) - bezier(bzProg, bzC1, bzC2);
                        dy = bzTotal * step1 + r.nextGaussian() * 0.15;
                        dp = bzTotalP * step1 + r.nextGaussian() * 0.1;
                        bzProg = t1;
                    } else {
                        dy = errY * 0.3;
                        dp = errP * 0.3;
                    }
                    grid = gridFix;
                    break;
                }
                case MULTIPOINT: {
                    // aims at a random point of the hitbox, re-picked every few ticks
                    if (--mpTicks <= 0) {
                        double hw = Math.toDegrees(Math.atan2(0.3, Math.max(0.5, h)));
                        mpY = (r.nextDouble() * 2 - 1) * hw;
                        mpP = (r.nextDouble() * 2 - 1) * hw * 2;
                        mpTicks = 2 + r.nextInt(4);
                    }
                    dy = (errY + mpY) * share;
                    dp = (errP + mpP) * share;
                    grid = gridFix;
                    break;
                }
                case HUMANISED_AIMBOT: {
                    double e = wrap(bear[(t - ping - 1 - r.nextInt(2) + 128) & 63] - yaw);
                    double g = share * Math.exp(r.nextGaussian() * 0.45);
                    dy = r.nextDouble() < 0.08 ? 0 : e * g + r.nextGaussian() * 0.8 + errY * 0.08;
                    dp = r.nextDouble() < 0.35 ? 0 : errP * g * 0.5 + r.nextGaussian() * 0.5;
                    grid = true;
                    break;
                }
                default: { // humans, aim assist, autoclicker-only
                    double e = wrap(bear[(t - ping - reaction + 128) & 63] - yaw);
                    double g = gain * Math.exp(r.nextGaussian() * gainSpread);
                    if (r.nextDouble() < (skilled ? 0.03 : 0.1)) dy = 0;
                    else if (r.nextDouble() < flickRate) dy = r.nextGaussian() * 25;
                    else dy = e * g + r.nextGaussian() * noise;
                    dp = r.nextDouble() < 0.4 ? 0
                            : (bearP[(t - ping - reaction + 128) & 63] - pitch) * g * 0.5 + r.nextGaussian() * 0.5;
                    if (prof == Profile.AIM_ASSIST) {
                        dy += errY * assist;
                        dp += errP * assist * 0.5;
                    }
                    grid = human || gridFix;
                }
            }
            if (deadzone > 0 && Math.abs(errP) < deadzone) dp = 0;
            float ny, np;
            if (grid) {
                int cx = (int) Math.round(dy / step), cy = (int) Math.round(dp / step);
                ny = (float) ((double) yaw + (double) (cx * f1) * 0.15D);
                np = (float) ((double) pitch + (double) (cy * f1) * 0.15D);
            } else {
                ny = (float) (yaw + dy);
                np = (float) (pitch + dp);
            }
            np = Math.max(-90, Math.min(90, np));
            double ddy = ny - yaw, ddp = np - pitch;
            yaw = ny;
            pitch = np;
            double after = Math.abs(wrap(b - yaw));
            double halfWidth = Math.toDegrees(Math.atan2(0.4, Math.max(0.5, h)));
            boolean attack = swing && after < halfWidth + 1 && h < 3.4;
            if (t > 40 && cf.add(ddy, ddp, yaw, pitch, step, b, bp, h, attack, swing, ping)) {
                out.add(new ModelTrainer.Sample(id, cf.compute(), prof.label));
                made++;
            }
            t++;
        }
    }

    /**
     * SplitMix64 finaliser. java.util.Random gives strongly correlated first draws for neighbouring seeds; mixing the
     * seed first makes every simulated player independent.
     */
    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /** 1-D cubic Bezier from 0 to 1 with control values c1, c2. */
    private static double bezier(double t, double c1, double c2) {
        double u = 1 - t;
        return 3 * u * u * t * c1 + 3 * u * t * t * c2 + t * t * t;
    }

    private static double wrap(double d) {
        d %= 360;
        if (d >= 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }
}
