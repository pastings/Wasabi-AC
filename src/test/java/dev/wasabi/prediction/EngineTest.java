package dev.wasabi.prediction;

import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Feeds the PredictionEngine with packets produced by a simulated honest 1.8 client (including the 0.03 position
 * omission rule) and by a speed-hacked client, and reports the offsets the checks would see.
 */
public class EngineTest {

    static Object proxy(Class<?> type, final Map<String, Object> answers) {
        return Proxy.newProxyInstance(EngineTest.class.getClassLoader(), new Class[]{type}, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                if (answers.containsKey(m.getName())) return answers.get(m.getName());
                if (m.getReturnType() == int.class) return 0;
                if (m.getReturnType() == boolean.class) return false;
                if (m.getReturnType() == double.class) return 0.0;
                return null;
            }
        });
    }

    static double[] run(boolean cheat, double cheatFactor, long seed, int ticks) throws Exception {
        WorldTracker wt = new WorldTracker();
        WorldTracker.WorldCache cache = new WorldTracker.WorldCache();
        for (int cx = -6; cx <= 6; cx++)
            for (int cz = -6; cz <= 6; cz++)
                cache.chunks.put(WorldTracker.chunkKey(cx, cz), SimTest.flat(64, 2));
        Field f = WorldTracker.class.getDeclaredField("worlds");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, WorldTracker.WorldCache> worlds = (Map<String, WorldTracker.WorldCache>) f.get(wt);
        worlds.put("world", cache);
        PredictionEngine engine = new PredictionEngine(wt, new EntityTracker());
        engine.configure(0, 150, 0.1, 0.08);

        java.util.HashMap<String, Object> wa = new java.util.HashMap<String, Object>();
        wa.put("getName", "world");
        World world = (World) proxy(World.class, wa);
        java.util.HashMap<String, Object> pa = new java.util.HashMap<String, Object>();
        pa.put("getUniqueId", UUID.randomUUID());
        pa.put("getName", "tester");
        pa.put("getEntityId", 1);
        pa.put("getWorld", world);
        PlayerData d = new PlayerData((Player) proxy(Player.class, pa));
        d.ticksSinceJoin = 1000;
        d.ticksSinceRespawn = 1000;

        Random rnd = new Random(seed);
        CollisionWorld cw = new CollisionWorld();
        cw.reset(new WorldTracker.WorldView(cache), 150);
        MovementSimulator.Context c = SimTest.ctx();
        MovementSimulator.Input in = new MovementSimulator.Input();
        MovementSimulator.Result res = new MovementSimulator.Result();
        double mx = 0, my = -0.0784000015258789, mz = 0;
        double lastSentX = c.x, lastSentY = c.y, lastSentZ = c.z;
        int sincePos = 0;
        WrappedPacket p = new WrappedPacket();
        MoveResult r = new MoveResult();
        long now = 1_000_000;
        p.reset(PacketType.FLYING, null, now);
        p.hasPos = true; p.hasLook = true; p.x = c.x; p.y = c.y; p.z = c.z; p.onGround = true;
        engine.process(d, p, r, now);
        double maxOffset = 0, sum = 0;
        int predictable = 0, uncertain = 0, flagged = 0;
        float yaw = 0;
        for (int t = 0; t < ticks; t++) {
            now += 50;
            if (t % 15 == 0) {
                in.forward = rnd.nextInt(3) - 1;
                in.strafe = rnd.nextInt(3) - 1;
                in.sprint = in.forward == 1 && rnd.nextBoolean();
            }
            in.jump = rnd.nextInt(8) == 0;
            yaw += (float) (rnd.nextGaussian() * 5);
            c.yaw = yaw;
            d.sprinting = in.sprint;
            MovementSimulator.simulate(c, in, mx, my, mz, cw, res);
            double nx = res.x, nz = res.z;
            if (cheat && c.onGround) {
                nx = c.x + (res.x - c.x) * cheatFactor;
                nz = c.z + (res.z - c.z) * cheatFactor;
            }
            c.x = nx; c.y = res.y; c.z = nz; c.onGround = res.onGround;
            mx = res.mx; my = res.my; mz = res.mz;
            if (cheat) { mx = (nx - (c.x)) ; }
            if (cheat) { mx = res.mx * 1; }
            // 1.8 client: position only if moved more than 0.03 or every 20 ticks
            double dx = c.x - lastSentX, dy = c.y - lastSentY, dz = c.z - lastSentZ;
            boolean sendPos = dx * dx + dy * dy + dz * dz > 9.0E-4 || ++sincePos >= 20;
            p.reset(PacketType.FLYING, null, now);
            p.hasLook = true; p.yaw = yaw; p.pitch = 0; p.onGround = c.onGround;
            p.hasPos = sendPos;
            if (sendPos) {
                p.x = c.x; p.y = c.y; p.z = c.z;
                lastSentX = c.x; lastSentY = c.y; lastSentZ = c.z;
                sincePos = 0;
            }
            double emx = d.motionX, emz = d.motionZ;
            engine.process(d, p, r, now);
            String tr = System.getProperty("trace");
            if (tr != null && !cheat && Math.abs(t - Integer.parseInt(tr)) <= 6 && seed == 1)
                System.out.printf("   T t=%d pos=%b in(f=%.0f s=%.0f j=%b spr=%b) clientM=(%.4f,%.4f) engineStartM=(%.4f,%.4f) pred=%b unc=%b exempt=%s offH=%.4f ground=%b unk=%d%n",
                    t, sendPos, in.forward, in.strafe, in.jump, in.sprint, res.mx, res.mz, emx, emz, r.isPredictable(), r.uncertain, r.exemptReason, r.offsetH, c.onGround, r.unknownTicks);
            if (r.isPredictable()) {
                predictable++;
                maxOffset = Math.max(maxOffset, r.offset);
                sum += r.offset;
                if (!cheat && System.getProperty("big") != null && r.offset > 0.01) System.out.printf("  big t=%d off=%.4f offH=%.4f offV=%.4f tol=%.3f unkPrev? ground=%b lpg=%b jumped=%b%n", t, r.offset, r.offsetH, r.offsetV, r.tolerance, r.clientGround, r.lastPredictedGround, r.jumped);
                if (r.offsetH > 0.03) {
                    flagged++;
                    if (System.getProperty("dbg") != null && !cheat) System.out.printf("  t=%d off=%.4f offH=%.4f offV=%.4f dy=%.4f predDy=%.4f in(f=%.0f s=%.0f j=%b spr=%b) best(f=%.0f s=%.0f j=%b) cg=%b lcg=%b pg=%b lpg=%b unk=%d dist=%.4f pred=%.4f start=(%.4f,%.4f,%.4f)%n",
                        t, r.offset, r.offsetH, r.offsetV, r.dy, r.predDy, in.forward, in.strafe, in.jump, in.sprint, r.forward, r.strafe, r.jumped, r.clientGround, r.lastClientGround, r.predictedGround, r.lastPredictedGround, r.unknownTicks, r.distH, Math.hypot(r.predDx, r.predDz), r.startMotionX, r.startMotionY, r.startMotionZ);
                }
            } else if (r.uncertain) {
                uncertain++;
            }
        }
        return new double[]{maxOffset, predictable == 0 ? 0 : sum / predictable, predictable, uncertain, flagged};
    }

    public static void main(String[] args) throws Exception {
        int fails = 0;
        for (long seed = 1; seed <= 5; seed++) {
            double[] h = run(false, 1, seed, 2000);
            boolean ok = h[4] == 0;
            if (!ok) fails++;
            System.out.printf("honest seed %d: max offset %.2e, mean %.2e, predictable %d, uncertain %d, over 0.03: %d %s%n",
                    seed, h[0], h[1], (int) h[2], (int) h[3], (int) h[4], ok ? "OK" : "FAIL");
        }
        for (double factor : new double[]{1.2, 1.5}) {
            double[] c = run(true, factor, 7, 2000);
            boolean ok = c[4] > 50;
            if (!ok) fails++;
            System.out.printf("speed x%.1f: max offset %.3f, predictable %d, moves over 0.03: %d %s%n",
                    factor, c[0], (int) c[2], (int) c[4], ok ? "DETECTED" : "MISSED");
        }
        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILURE(S)");
        System.exit(fails == 0 ? 0 : 1);
    }
}
