package dev.wasabi.prediction;

import dev.wasabi.checks.combat.AimAnalyzer;

import java.util.Random;

/**
 * Offline test of the Aim suite ({@link AimAnalyzer}). Simulated fights against a strafing target that the client sees
 * interpolated (a third of the way per tick) and one round trip late. Humans turn by whole mouse counts of their
 * sensitivity (float maths like the client), react a few ticks late, over- and undershoot, pause, flick and track
 * with varying skill. Every aimbot is built to break exactly one type and must be caught by it; no human may be
 * flagged by any type.
 */
public class AimTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    static final AimAnalyzer.Options DEFAULTS = new AimAnalyzer.Options() {
        @Override
        public double get(String key, double def) {
            return def;
        }
    };

    /** Flag counts per type of one simulated player. */
    static int[] run(int kind, long seed, int ticks) {
        final int[] flags = new int[10];
        Random r = new Random(seed);
        AimAnalyzer a = new AimAnalyzer();
        AimAnalyzer.Sink sink = new AimAnalyzer.Sink() {
            @Override
            public void flag(char type, double weight, String info) {
                flags[type - 'A']++;
                if (VERBOSE) System.out.println("          " + type + ": " + info);
            }
        };
        float sens = 0.15F + r.nextFloat() * 0.75F;
        float f = sens * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        float step = f1 * 0.15F;
        int ping = r.nextInt(6);         // ticks
        boolean skilled = kind == -2;       // top PvP player: fast reaction, high and steady tracking gain
        int reaction = skilled ? 1 + r.nextInt(2) : 2 + r.nextInt(5);
        double gain = skilled ? 0.6 + r.nextDouble() * 0.35 : 0.2 + r.nextDouble() * 0.45;
        double noise = skilled ? 0.5 : 1.5, gainSpread = skilled ? 0.2 : 0.5;
        float yaw = (float) (r.nextDouble() * 720 - 360), pitch = 5;
        double tAngle = r.nextDouble() * 360, tDist = 3, tH = 0, tVy = 0, vy = 0;
        double vx = 0, vz = 0;
        double[] bearHist = new double[64], bearPHist = new double[64];
        double strafe = 0, lockHold = 0;
        int dir = 1;
        int linearDir = 1;
        double ease = 0;
        AimAnalyzer.Tick k = new AimAnalyzer.Tick();
        for (int t = 0; t < ticks; t++) {
            // server-side target: strafes around the player, changes direction, sometimes stops
            if (r.nextDouble() < 0.04) dir = -dir;
            double speed = (kind == 6 && (t / 20) % 2 == 1) ? 0 : 4 + r.nextDouble() * 3;
            if (kind != 6 && r.nextDouble() < 0.1) speed = 0;
            strafe = speed == 0 && kind == 6 ? 0 : strafe * 0.6 + dir * speed * 0.4;
            // the target jumps now and then (0.42 take-off, 0.08 gravity, 0.98 drag)
            if (tH <= 0 && kind != 6 && r.nextDouble() < 0.06) tVy = 0.42;
            if (tH > 0 || tVy > 0) {
                tH += tVy;
                tVy = (tVy - 0.08) * 0.98;
                if (tH <= 0) {
                    tH = 0;
                    tVy = 0;
                }
            }
            tAngle += strafe;
            if (kind == 6 && t % 40 == 20) tAngle += 50 + r.nextDouble() * 60; // lock aura: switches to a new target
            tDist = 2.6 + Math.sin(t * 0.05) * 0.4;
            double sx = -Math.sin(Math.toRadians(tAngle)) * tDist, sz = Math.cos(Math.toRadians(tAngle)) * tDist;
            if (t == 0 || kind == 6 && t % 40 == 20) {
                vx = sx;
                vz = sz;
                vy = tH;
            } else {
                vx += (sx - vx) / 3;
                vz += (sz - vz) / 3;
                vy += (tH - vy) / 3;
            }
            double bear = Math.toDegrees(Math.atan2(-vx, vz));
            double bearP = -Math.toDegrees(Math.atan2(vy + 0.9 - 1.62, Math.sqrt(vx * vx + vz * vz)));
            bearHist[t & 63] = bear;
            bearPHist[t & 63] = bearP;
            double seenYaw = bearHist[(t - ping + 64) & 63], seenPitch = bearPHist[(t - ping + 64) & 63];
            double errY = wrap(seenYaw - yaw), errP = seenPitch - pitch;
            double dy, dp;
            boolean grid = true;
            switch (kind) {
                case 0: { // A: smooth aimbot without a sensitivity fix
                    dy = errY * 0.35;
                    dp = errP * 0.35;
                    grid = false;
                    break;
                }
                case 1: { // B: fixed-speed turning (linear interpolation), grid fixed
                    double cap = 4; // rotation speed setting below the target's angular speed
                    if (Math.abs(errY) > 20) linearDir = errY > 0 ? 1 : -1;
                    dy = Math.abs(errY) > cap ? Math.signum(errY) * cap : errY;
                    dp = errP * 0.3;
                    break;
                }
                case 2: { // C: randomised smoothing, same share on both axes, grid fixed
                    double share = 0.2 + r.nextDouble() * 0.5;
                    dy = errY * share;
                    dp = errP * share;
                    break;
                }
                case 3: { // D: randomiser drawing from a small table
                    double[] table = {2.4, 3.1, 4.7, 5.5, 6.8, 8.2};
                    dy = Math.signum(errY) * table[r.nextInt(table.length)];
                    if (Math.abs(errY) < 2) dy = 0;
                    dp = Math.abs(errP) > 1 ? Math.signum(errP) * 0.9 : 0;
                    grid = false;
                    break;
                }
                case 4: { // E: computed rotations rounded to 0.1 degrees
                    dy = Math.round(errY * 0.45 * 10) / 10.0;
                    dp = Math.round(errP * 0.45 * 10) / 10.0;
                    grid = false;
                    break;
                }
                case 5: { // F: aim lock on the rendered target with a constant offset
                    dy = wrap(bear + 1.5 - yaw) + r.nextGaussian() * 0.05;
                    dp = bearP - pitch;
                    break;
                }
                case 6: { // G: lock aura: instant snap onto the new target, then holds still while it stands
                    dy = Math.abs(wrap(bear - yaw)) > 0.4 ? wrap(bear - yaw) : 0;
                    dp = Math.abs(bearP - pitch) > 0.4 ? bearP - pitch : 0;
                    grid = false;
                    break;
                }
                case 8: { // I: aim + per-tick random direction noise
                    dy = errY * 0.3 + (t % 2 == 0 ? 1 : -1) * (4 + r.nextDouble() * 3);
                    dp = errP * 0.4;
                    break;
                }
                case 9: { // J: eased rotation, constant acceleration toward the target
                    if (Math.abs(errY) < 3) ease = 0;
                    else ease = Math.min(Math.abs(errY), ease + 0.8);
                    dy = Math.signum(errY) * ease;
                    dp = errP * 0.3;
                    grid = false;
                    break;
                }
                default: { // human (and H, which only changes how yaw is written)
                    double e = wrap(bearHist[(t - ping - reaction + 128) & 63] - yaw);
                    double g = gain * Math.exp(r.nextGaussian() * gainSpread);
                    if (r.nextDouble() < (skilled ? 0.03 : 0.1)) dy = 0;
                    else if (r.nextDouble() < 0.02) dy = r.nextGaussian() * 25; // flick / look around
                    else dy = e * g + r.nextGaussian() * noise;
                    dp = r.nextDouble() < 0.4 ? 0 : (bearPHist[(t - ping - reaction + 128) & 63] - pitch) * g * 0.5 + r.nextGaussian() * 0.5;
                }
            }
            float newYaw, newPitch;
            if (grid) {
                int cx = (int) Math.round(dy / step), cy = (int) Math.round(dp / step);
                newYaw = (float) ((double) yaw + (double) (cx * f1) * 0.15D);
                newPitch = (float) ((double) pitch + (double) (cy * f1) * 0.15D);
            } else {
                newYaw = (float) (yaw + dy);
                newPitch = (float) (pitch + dp);
            }
            newPitch = Math.max(-90, Math.min(90, newPitch));
            if (kind == 7) newYaw = (float) wrap(newYaw); // H: aimbot writes wrapped yaw
            k.dyaw = newYaw - yaw;
            k.dpitch = newPitch - pitch;
            yaw = newYaw;
            pitch = newPitch;
            k.yaw = yaw;
            k.pitch = pitch;
            k.step = step;
            k.combat = true;
            k.pingTicks = ping;
            k.targetYaw = bear;
            k.targetPitch = bearP;
            a.tick(k, DEFAULTS, sink);
        }
        return flags;
    }

    static boolean VERBOSE = false;

    public static void main(String[] args) {
        VERBOSE = args.length > 0;
        System.out.println("Aim suite (simulated fights)");
        int humans = 300, ticks = 6000;
        int[] total = new int[10];
        int flagged = 0;
        for (int i = 0; i < humans; i++) {
            int[] f = run(-1, 1000 + i, ticks);
            int sum = 0;
            for (int j = 0; j < 10; j++) {
                total[j] += f[j];
                sum += f[j];
            }
            if (sum > 0) flagged++;
        }
        StringBuilder sb = new StringBuilder();
        for (int j = 0; j < 10; j++) if (total[j] > 0) sb.append(' ').append((char) ('A' + j)).append('x').append(total[j]);
        check(flagged == 0, humans + " humans x " + ticks + " fight ticks (" + humans * ticks / 20 / 3600 + " h): "
                + flagged + " flagged" + (sb.length() > 0 ? " (" + sb.toString().trim() + ")" : ""));
        int skilledFlagged = 0;
        int[] skilledTotal = new int[10];
        for (int i = 0; i < 100; i++) {
            int[] f = run(-2, 9000 + i, ticks);
            int sum = 0;
            for (int j = 0; j < 10; j++) {
                skilledTotal[j] += f[j];
                sum += f[j];
            }
            if (sum > 0) skilledFlagged++;
        }
        sb.setLength(0);
        for (int j = 0; j < 10; j++) if (skilledTotal[j] > 0) sb.append(' ').append((char) ('A' + j)).append('x').append(skilledTotal[j]);
        check(skilledFlagged == 0, "100 skilled trackers x " + ticks + " fight ticks: " + skilledFlagged + " flagged"
                + (sb.length() > 0 ? " (" + sb.toString().trim() + ")" : ""));
        String[] names = {"smooth aimbot, no sensitivity fix", "fixed-speed turning", "randomised 2-D smoothing",
                "randomiser table", "rounded rotations", "aim lock", "lock aura", "wrapped yaw", "rotation jitter", "eased rotations"};
        for (int kind = 0; kind < 10; kind++) {
            int caught = 0, own = 0;
            for (int i = 0; i < 20; i++) {
                int[] f = run(kind, 50000 + kind * 100 + i, 1200);
                own += f[kind];
                if (f[kind] > 0) caught++;
            }
            check(caught >= 18, (char) ('A' + kind) + " " + names[kind] + ": " + caught + "/20 caught within 60 s (" + own + " flags)");
        }
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    private static double wrap(double d) {
        d %= 360;
        if (d >= 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }
}
