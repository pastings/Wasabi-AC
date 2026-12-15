package dev.wasabi.prediction;

import org.bukkit.ChunkSnapshot;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Offline harness: compares the movement simulator with well-known vanilla 1.8.9 values on flat ground. */
public class SimTest {
    static int failures;

    static ChunkSnapshot flat(final int topY, final int id) {
        return (ChunkSnapshot) Proxy.newProxyInstance(SimTest.class.getClassLoader(), new Class[]{ChunkSnapshot.class},
                new InvocationHandler() {
                    public Object invoke(Object p, Method m, Object[] a) {
                        if (m.getName().equals("getBlockTypeId")) return ((Integer) a[1]) < topY ? id : 0;
                        if (m.getName().equals("getBlockData")) return 0;
                        if (m.getReturnType() == int.class) return 0;
                        if (m.getReturnType() == boolean.class) return false;
                        return null;
                    }
                });
    }

    static void check(String what, double actual, double expected, double eps) {
        boolean ok = Math.abs(actual - expected) <= eps;
        if (!ok) failures++;
        System.out.printf("%-48s actual=%.6f expected=%.6f %s%n", what, actual, expected, ok ? "OK" : "FAIL");
    }

    static CollisionWorld world(int groundId) {
        WorldTracker.WorldCache cache = new WorldTracker.WorldCache();
        for (int cx = -3; cx <= 3; cx++)
            for (int cz = -3; cz <= 3; cz++)
                cache.chunks.put(WorldTracker.chunkKey(cx, cz), flat(64, groundId));
        CollisionWorld cw = new CollisionWorld();
        cw.reset(new WorldTracker.WorldView(cache), 150);
        return cw;
    }

    static MovementSimulator.Context ctx() {
        MovementSimulator.Context c = new MovementSimulator.Context();
        c.x = 0.5; c.y = 64; c.z = 0.5; c.yaw = 0; c.onGround = true;
        c.moveSpeed = PredictionEngine.attributeSpeed(0.2F, -1, -1, false);
        c.moveSpeedSprint = PredictionEngine.attributeSpeed(0.2F, -1, -1, true);
        return c;
    }

    /** Runs n ticks; returns {last dx, last dz, y, maxY}. */
    static double[] run(CollisionWorld cw, MovementSimulator.Context c, MovementSimulator.Input in, int n, double[] ys) {
        MovementSimulator.Result r = new MovementSimulator.Result();
        double mx = 0, my = 0, mz = 0, ldx = 0, ldz = 0, maxY = c.y;
        for (int i = 0; i < n; i++) {
            MovementSimulator.simulate(c, in, mx, my, mz, cw, r);
            ldx = r.x - c.x; ldz = r.z - c.z;
            c.x = r.x; c.y = r.y; c.z = r.z; c.onGround = r.onGround;
            mx = r.mx; my = r.my; mz = r.mz;
            maxY = Math.max(maxY, c.y);
            if (ys != null && i < ys.length) ys[i] = c.y;
        }
        return new double[]{ldx, ldz, c.y, maxY};
    }

    public static void main(String[] args) {
        CollisionWorld cw = world(2);
        MovementSimulator.Input in = new MovementSimulator.Input();

        MovementSimulator.Context c = ctx();
        in.jump = true;
        double[] ys = new double[7];
        MovementSimulator.Input once = new MovementSimulator.Input();
        once.jump = true;
        MovementSimulator.Result r = new MovementSimulator.Result();
        MovementSimulator.simulate(c, once, 0, 0, 0, cw, r);
        c.x = r.x; c.y = r.y; c.z = r.z; c.onGround = r.onGround;
        double my = r.my;
        ys[0] = c.y;
        MovementSimulator.Input none = new MovementSimulator.Input();
        for (int i = 1; i < 7; i++) {
            MovementSimulator.simulate(c, none, r.mx, my, r.mz, cw, r);
            c.x = r.x; c.y = r.y; c.z = r.z; c.onGround = r.onGround; my = r.my;
            ys[i] = c.y;
        }
        // 1.8 zeroes |motionY| < 0.005, so the apex tick repeats (known 1.8 sequence)
        double[] expected = {64.42, 64.7532, 65.001336, 65.16610928, 65.24918707, 65.24918707, 65.170788};
        for (int i = 0; i < expected.length; i++) check("jump y tick " + (i + 1), ys[i], expected[i], 1e-5);

        // walking forward, steady state
        c = ctx();
        MovementSimulator.Input walk = new MovementSimulator.Input();
        walk.forward = 1;
        double[] w = run(cw, c, walk, 60, null);
        check("walk speed (blocks/tick)", Math.hypot(w[0], w[1]), 0.215859, 2e-5);
        check("walk stays on ground (y)", w[2], 64.0, 1e-9);

        // sprinting forward, steady state
        c = ctx();
        MovementSimulator.Input sprint = new MovementSimulator.Input();
        sprint.forward = 1;
        sprint.sprint = true;
        double[] s = run(cw, c, sprint, 60, null);
        check("sprint speed (blocks/tick)", Math.hypot(s[0], s[1]), 0.280617, 2e-5);

        c = ctx();
        c.sneaking = true;
        MovementSimulator.Input sneak = new MovementSimulator.Input();
        sneak.forward = 1;
        double[] k = run(cw, c, sneak, 60, null);
        check("sneak speed (blocks/tick)", Math.hypot(k[0], k[1]), 0.064758, 2e-5);

        // yaw 0 walks towards +Z in Minecraft
        check("walk direction +Z (dx)", w[0], 0.0, 1e-9);

        // ice: friction 0.98*0.91, accel 0.1*0.16277/((0.98*0.91)^3)
        CollisionWorld ice = world(79);
        c = ctx();
        double[] iw = run(ice, c, walk, 150, null);
        double f = 0.98F * 0.91F;
        double accel = 0.098 * (0.16277136F / (f * f * f));
        check("ice walk speed (blocks/tick)", Math.hypot(iw[0], iw[1]), accel / (1 - f), 1e-4);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }
}
