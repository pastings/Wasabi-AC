package dev.wasabi.prediction;

import dev.wasabi.checks.combat.CriticalsCheck;
import dev.wasabi.checks.combat.KillAuraCheck;
import dev.wasabi.checks.movement.GroundSpoofCheck;
import dev.wasabi.checks.movement.NoSlowCheck;
import dev.wasabi.checks.movement.SprintCheck;
import dev.wasabi.checks.packet.BadPacketsCheck;
import dev.wasabi.checks.packet.DisablerCheck;
import dev.wasabi.checks.world.ScaffoldCheck;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Offline cheat-versus-honest tests for the lettered detection types. Every cheat pattern here is the packet or
 * movement behaviour of a module family found across public 1.8.9 cheat clients (packet autoblock, NCP NoSlow,
 * SuperKnockback, disablers, packet / mini-jump criticals, NoGround, made-up scaffold hit vectors). The honest side is
 * a randomised vanilla 1.8.9 client that follows the client's real per-tick packet order, run for thousands of ticks
 * with every packet of a tick arriving in the same millisecond (the worst case for the timing windows).
 */
public class CheatTest {

    private static int failures;
    private static final List<String> flags = new ArrayList<String>();

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        Check.setOfflineSink(new Check.Sink() {
            @Override
            public void flag(Check check, PlayerData d, String info) {
                String type = info.startsWith("[") && info.indexOf(']') == 2 ? " (" + info.charAt(1) + ")" : "";
                flags.add(check.getName() + type);
            }
        });
        packetOrder();
        disabler();
        criticals();
        groundSpoof();
        noSlowSpeed();
        scaffoldCursor();
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    static PlayerData player() {
        Map<String, Object> pa = new HashMap<String, Object>();
        pa.put("getUniqueId", UUID.randomUUID());
        pa.put("getName", "Tester");
        Map<String, Object> wa = new HashMap<String, Object>();
        wa.put("getName", "world");
        pa.put("getWorld", EngineTest.proxy(org.bukkit.World.class, wa));
        PlayerData d = new PlayerData((Player) EngineTest.proxy(Player.class, pa));
        d.ticksSinceJoin = 1000;
        d.ticksSinceRespawn = 1000;
        d.foodLevel = 20;
        d.positionInitialized = true;
        return d;
    }

    private static final class Session {
        final PlayerData d = player();
        final List<PacketCheck> checks = new ArrayList<PacketCheck>();
        final WrappedPacket w = new WrappedPacket();
        long time = 1000000;

        Session(PacketCheck... cs) {
            int slot = 0;
            for (PacketCheck c : cs) {
                ((Check) c).bindOffline(slot++);
                checks.add(c);
            }
        }

        WrappedPacket packet(PacketType t) {
            w.reset(t, null, time);
            return w;
        }

        /** Dispatches like PacketProcessor: checks first, then the state update the checks rely on. */
        void send() {
            for (PacketCheck c : checks) c.onPacket(d, w);
            switch (w.type) {
                case FLYING:
                    d.flyingCount++;
                    d.lastFlying = time;
                    break;
                case ENTITY_ACTION:
                    if ("START_SPRINTING".equals(w.action)) d.sprinting = true;
                    else if ("STOP_SPRINTING".equals(w.action)) d.sprinting = false;
                    else if ("START_SNEAKING".equals(w.action)) d.sneaking = true;
                    else if ("STOP_SNEAKING".equals(w.action)) d.sneaking = false;
                    break;
                case BLOCK_DIG:
                    if ("RELEASE_USE_ITEM".equals(w.action)) d.usingItem = false;
                    break;
                case BLOCK_PLACE:
                    if (w.face == 255 && w.hasItem) {
                        if (!d.usingItem) d.usingSinceFlying = d.flyingCount;
                        d.usingItem = true;
                        d.usingItemId = w.itemId;
                    }
                    break;
                case HELD_ITEM_SLOT:
                    d.heldSlot = w.slot;
                    d.usingItem = false;
                    break;
                case USE_ENTITY:
                    d.lastAttackTime = time;
                    break;
                default:
                    break;
            }
        }

        void flying() {
            packet(PacketType.FLYING).hasPos = true;
            send();
        }

        void action(String a) {
            packet(PacketType.ENTITY_ACTION).action = a;
            send();
        }

        void attack() {
            packet(PacketType.ARM_ANIMATION);
            send();
            WrappedPacket p = packet(PacketType.USE_ENTITY);
            p.action = "ATTACK";
            p.entityId = 7;
            send();
        }

        void block() {
            WrappedPacket p = packet(PacketType.BLOCK_PLACE);
            p.face = 255;
            p.hasItem = true;
            p.itemId = 276; // diamond sword
            send();
        }

        void release() {
            packet(PacketType.BLOCK_DIG).action = "RELEASE_USE_ITEM";
            send();
        }

        void nextTick() {
            time += 50;
        }
    }

    private static int count(String name) {
        int n = 0;
        for (String f : flags) if (f.equals(name)) n++;
        return n;
    }

    /**
     * A randomised vanilla client: input first (release or attack/use, never both kinds while using), then at most
     * one sprint and one sneak update, then the movement packet. Keep-alives are answered at random points.
     */
    static void vanillaTicks(Session s, Random r, int ticks) {
        for (int t = 0; t < ticks; t++) {
            if (r.nextInt(10) == 0) {
                WrappedPacket k = s.packet(PacketType.KEEP_ALIVE);
                k.intValue = r.nextInt();
                s.send();
            }
            if (r.nextInt(15) == 0) {
                WrappedPacket h = s.packet(PacketType.HELD_ITEM_SLOT);
                h.slot = (s.d.heldSlot + 1 + r.nextInt(8)) % 9;
                s.send();
            }
            if (s.d.usingItem) {
                if (r.nextInt(4) == 0) s.release(); // the "using" branch: release, attacks are drained
            } else {
                if (r.nextInt(3) == 0) s.attack();
                if (r.nextInt(5) == 0) s.block();  // attack and use can both happen in the other branch
            }
            if (r.nextInt(6) == 0) s.action(s.d.sprinting ? "STOP_SPRINTING" : "START_SPRINTING");
            if (r.nextInt(8) == 0) s.action(s.d.sneaking ? "STOP_SNEAKING" : "START_SNEAKING");
            if (r.nextInt(10) == 0) {
                WrappedPacket k = s.packet(PacketType.KEEP_ALIVE);
                k.intValue = r.nextInt();
                s.send();
            }
            s.flying();
            s.nextTick();
        }
    }

    static void packetOrder() {
        System.out.println("Packet order (autoblock, NoSlow, sprint reset, post-update packets)");
        flags.clear();
        Session honest = new Session(new KillAuraCheck(), new NoSlowCheck(), new SprintCheck(), new BadPacketsCheck());
        vanillaTicks(honest, new Random(7), 20000);
        int bad = count("KillAura (G)") + count("KillAura (F)") + count("NoSlow (A)") + count("Sprint (D)") + count("BadPackets (H)");
        check(bad == 0, "20000 vanilla ticks: " + bad + " flags (KillAura F/G, NoSlow A, Sprint D, BadPackets H)");

        // packet autoblock: unblock, hit, re-block, every attack tick
        flags.clear();
        Session ab = new Session(new KillAuraCheck());
        ab.block();
        ab.flying();
        ab.nextTick();
        for (int t = 0; t < 10; t++) {
            ab.release();
            ab.attack();
            ab.block();
            ab.flying();
            ab.nextTick();
        }
        check(count("KillAura (G)") >= 9, "packet autoblock (release, hit, block in one tick): KillAura (G) x" + count("KillAura (G)"));

        // "fake" autoblock that keeps the block up: hits while the sword block is still active
        flags.clear();
        Session fb = new Session(new KillAuraCheck());
        fb.d.serverBlocking = true;
        fb.d.serverBlockingChange = 0;
        fb.block();
        for (int t = 0; t < 12; t++) {
            if (t > 2) fb.attack();
            fb.flying();
            fb.nextTick();
        }
        check(count("KillAura (F)") >= 8, "hitting while the block stays up: KillAura (F) x" + count("KillAura (F)"));

        // NCP / Hypixel NoSlow: release before the movement packet, block again after it
        flags.clear();
        Session ns = new Session(new NoSlowCheck(), new KillAuraCheck());
        ns.block();
        for (int t = 0; t < 20; t++) {
            ns.release();
            ns.flying();
            ns.block();
            ns.nextTick();
        }
        check(count("NoSlow (A)") >= 15, "NCP NoSlow (release/re-block around every movement packet): NoSlow (A) x" + count("NoSlow (A)"));
        check(count("KillAura (G)") == 0, "NoSlow without hits is not counted as autoblock");

        // SuperKnockback / sprint reset: stop + start sprinting right before the hit
        flags.clear();
        Session kb = new Session(new SprintCheck(), new BadPacketsCheck());
        kb.action("START_SPRINTING");
        kb.flying();
        kb.nextTick();
        for (int t = 0; t < 10; t++) {
            kb.action("STOP_SPRINTING");
            kb.action("START_SPRINTING");
            kb.attack();
            kb.flying();
            kb.nextTick();
        }
        check(count("Sprint (D)") >= 9, "SuperKnockback (two sprint toggles per hit tick): Sprint (D) x" + count("Sprint (D)"));
        check(count("BadPackets (H)") >= 7, "hit sent after the sprint update: BadPackets (H) x" + count("BadPackets (H)"));

        // sneak disabler / sneak NoSlow: sneak toggled on and off within each tick
        flags.clear();
        Session sn = new Session(new BadPacketsCheck());
        for (int t = 0; t < 10; t++) {
            sn.action("START_SNEAKING");
            sn.action("STOP_SNEAKING");
            sn.flying();
            sn.nextTick();
        }
        check(count("BadPackets (H)") >= 7, "sneak toggled twice per tick: BadPackets (H) x" + count("BadPackets (H)"));

        // 1.9+ clients through ViaVersion are not judged by the 1.8 order rules
        flags.clear();
        Session via = new Session(new KillAuraCheck(), new SprintCheck(), new BadPacketsCheck());
        via.d.protocol = 107;
        for (int t = 0; t < 10; t++) {
            via.release();
            via.action("STOP_SPRINTING");
            via.action("START_SPRINTING");
            via.attack();
            via.flying();
            via.nextTick();
        }
        int order = count("KillAura (G)") + count("Sprint (D)") + count("BadPackets (H)");
        check(order == 0, "1.9+ client (protocol 107): no order flags (" + order + ")");
    }

    static void disabler() {
        System.out.println("Disabler packets");
        flags.clear();
        Session s = new Session(new DisablerCheck());
        // vanilla: abilities only while allowed to fly, accepted transactions, real faces
        s.d.allowFlight = true;
        WrappedPacket a = s.packet(PacketType.ABILITIES);
        a.abilityFlying = true;
        s.send();
        s.d.allowFlight = false;
        for (int i = 0; i < 200; i++) {
            WrappedPacket t = s.packet(PacketType.TRANSACTION);
            t.accepted = true;
            t.actionNumber = (short) -i;
            s.send();
            WrappedPacket p = s.packet(PacketType.BLOCK_PLACE);
            p.face = i % 7 == 6 ? 255 : i % 6;
            p.hasBlock = true;
            p.blockY = i % 7 == 6 ? -1 : 64;
            s.send();
        }
        check(flags.isEmpty(), "vanilla abilities / transactions / placements: " + flags.size() + " flags");

        flags.clear();
        s.packet(PacketType.ABILITIES).abilityFlying = false;
        s.send();
        s.packet(PacketType.STEER_VEHICLE);
        s.send();
        s.packet(PacketType.SPECTATE);
        s.send();
        WrappedPacket t = s.packet(PacketType.TRANSACTION);
        t.accepted = false;
        t.windowId = Integer.MAX_VALUE;
        s.send();
        WrappedPacket p = s.packet(PacketType.BLOCK_PLACE);
        p.face = 256;
        s.send();
        WrappedPacket v = s.packet(PacketType.BLOCK_PLACE);
        v.face = 1;
        v.hasBlock = true;
        v.blockY = 64 - 1280;
        s.send();
        check(count("Disabler (A)") == 1 && count("Disabler (B)") == 1 && count("Disabler (C)") == 1
                && count("Disabler (D)") == 1 && count("Disabler (E)") == 2, "Verus / Ghostly / BlocksMC disabler packets: " + flags);
    }

    private static MoveResult move(double fromY, double toY, boolean ground) {
        MoveResult r = new MoveResult();
        r.reset();
        r.hasPos = true;
        r.fromY = fromY;
        r.toY = toY;
        r.dy = toY - fromY;
        r.clientGround = ground;
        r.ticksSinceTeleport = 100;
        r.ticksSinceVelocity = 100;
        r.tolerance = 0;
        return r;
    }

    static void criticals() {
        System.out.println("Criticals");
        CriticalsCheck c = new CriticalsCheck();
        c.bindOffline(0);
        PlayerData d = player();
        flags.clear();
        Random rnd = new Random(3);
        // honest: real jumps (0.42 take-off, gravity, landing on the ground) with hits in the air,
        // head-hitter jumps (ceiling clamps the take-off to 0.2) and ledge drops
        for (int jump = 0; jump < 300; jump++) {
            double y = 64, my;
            c.onMove(d, move(64, 64, true));
            int kind = jump % 3;
            my = kind == 1 ? 0.2 : kind == 2 ? -0.0784 : 0.42;
            boolean first = true;
            for (int t = 0; t < 30; t++) {
                double ny = y + my;
                boolean landed = kind != 2 && ny <= 64 && !first;
                if (landed) ny = 64;
                if (kind == 2 && ny < 60) ny = 60;
                MoveResult r = move(y, ny, landed || (kind == 2 && ny == 60));
                r.lastPredictedGround = first;
                r.predictedGround = r.clientGround;
                r.collidedV = kind == 1 && first;
                r.offsetV = 0.001;
                if (rnd.nextBoolean()) d.lastAttackTime = System.currentTimeMillis();
                if (kind == 1 && first) my = 0; // the ceiling stopped the jump
                c.onMove(d, r);
                if (r.clientGround) break;
                y = ny;
                my = (my - 0.08) * 0.98;
                first = false;
            }
        }
        check(count("Criticals (A)") + count("Criticals (B)") == 0, "300 honest jumps / head-hitters / drops with hits: "
                + (count("Criticals (A)") + count("Criticals (B)")) + " flags");

        // packet criticals: y + 0.0625 then y again, both claiming air, then the hit
        flags.clear();
        for (int i = 0; i < 6; i++) {
            c.onMove(d, move(64, 64, true));
            MoveResult up = move(64, 64.0625, false);
            up.lastPredictedGround = true;
            up.offsetV = 0.06;
            c.onMove(d, up);
            c.onMove(d, move(64.0625, 64, false));
            d.lastAttackTime = System.currentTimeMillis();
            c.onMove(d, move(64, 64, true));
        }
        check(count("Criticals (A)") >= 5, "packet criticals (+0.0625, back down in the air, hit): Criticals (A) x" + count("Criticals (A)"));

        // NCP packet criticals: +0.11, +0.1100013579, +1.3579E-6
        flags.clear();
        for (int i = 0; i < 6; i++) {
            c.onMove(d, move(64, 64, true));
            c.onMove(d, move(64, 64.11, false));
            c.onMove(d, move(64.11, 64.1100013579, false));
            c.onMove(d, move(64.1100013579, 64.0000013579, false));
            d.lastAttackTime = System.currentTimeMillis();
            c.onMove(d, move(64.0000013579, 64, true));
        }
        check(count("Criticals (A)") >= 5, "NCP offset criticals: Criticals (A) x" + count("Criticals (A)"));

        // mini-jump criticals: motionY = 0.11 hops with a hit in each
        flags.clear();
        for (int i = 0; i < 6; i++) {
            c.onMove(d, move(64, 64, true));
            MoveResult up = move(64, 64.11, false);
            up.lastPredictedGround = true;
            up.offsetV = 0.11;
            c.onMove(d, up);
            d.lastAttackTime = System.currentTimeMillis() + 1;
            c.onMove(d, move(64.11, 64.137, false));
            c.onMove(d, move(64.137, 64.08, false));
            c.onMove(d, move(64.08, 64, true));
        }
        check(count("Criticals (B)") >= 3, "mini-jump criticals (0.11 hops): Criticals (B) x" + count("Criticals (B)"));
    }

    static void groundSpoof() {
        System.out.println("GroundSpoof (B) NoGround");
        GroundSpoofCheck g = new GroundSpoofCheck();
        g.bindOffline(0);
        PlayerData d = player();
        flags.clear();
        for (int t = 0; t < 2000; t++) {
            MoveResult r = move(64, 64, true);
            r.predictedGround = r.lastPredictedGround = true;
            r.distH = 0.28;
            g.onMove(d, r);
            if (t % 50 == 0) { // a jump: in the air, rising and falling
                MoveResult j = move(64, 64.42, false);
                j.lastPredictedGround = true;
                j.distH = 0.3;
                g.onMove(d, j);
            }
        }
        check(count("GroundSpoof (B)") == 0, "2000 honest ground moves with jumps: " + count("GroundSpoof (B)") + " flags");
        flags.clear();
        for (int t = 0; t < 40; t++) {
            MoveResult r = move(64, 64, false);
            r.predictedGround = r.lastPredictedGround = true;
            r.distH = 0.28;
            g.onMove(d, r);
        }
        check(count("GroundSpoof (B)") >= 3, "walking with onGround=false (NoGround): GroundSpoof (B) x" + count("GroundSpoof (B)"));
    }

    static void noSlowSpeed() {
        System.out.println("NoSlow (B)");
        NoSlowCheck n = new NoSlowCheck();
        n.bindOffline(0);
        PlayerData d = player();
        d.usingItem = true;
        d.usingItemId = 297; // bread
        d.usingChanged = 0;
        d.usingSinceFlying = 0;
        d.flyingCount = 100;
        d.heldSlot = 2;
        d.hotbarIds = new int[]{0, 0, 297, 0, 0, 0, 0, 0, 0};
        flags.clear();
        for (int t = 0; t < 200; t++) {
            MoveResult r = move(64, 64, true);
            r.distH = 0.06;            // eating: slowed to 20%
            r.bestUsing = 0.001;
            r.bestNotUsing = 0.17;
            n.onMove(d, r);
        }
        check(count("NoSlow (B)") == 0, "200 slowed moves while eating: " + count("NoSlow (B)") + " flags");
        for (int t = 0; t < 20; t++) {
            MoveResult r = move(64, 64, true);
            r.distH = 0.28;            // full sprint speed while eating
            r.bestUsing = 0.22;
            r.bestNotUsing = 0.002;
            n.onMove(d, r);
        }
        check(count("NoSlow (B)") >= 10, "full speed while eating: NoSlow (B) x" + count("NoSlow (B)"));
    }

    /** The vanilla click position: where the ray enters the face, relative to the block, sent in 1/16 bytes. */
    private static float quantize(double rel) {
        return (float) ((int) ((float) rel * 16.0F) & 255) / 16.0F;
    }

    static void scaffoldCursor() {
        System.out.println("Scaffold (B) click positions");
        Random r = new Random(11);
        int honestBad = 0, honest = 0;
        int bx = 1234567, by = 70, bz = -7654321; // far from the origin: the worst case for rounding
        AABB box = new AABB(bx, by, bz, bx + 1, by + 1, bz + 1);
        for (int i = 0; i < 20000; i++) {
            double ex = bx + 0.5 + (r.nextDouble() - 0.5) * 8, ey = by + 0.5 + (r.nextDouble() - 0.5) * 6, ez = bz + 0.5 + (r.nextDouble() - 0.5) * 8;
            double tx = bx + r.nextDouble(), ty = by + r.nextDouble(), tz = bz + r.nextDouble();
            double dx = tx - ex, dy = ty - ey, dz = tz - ez, len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (box.contains(ex, ey, ez)) continue;
            dx /= len;
            dy /= len;
            dz /= len;
            double t = box.rayTrace(ex, ey, ez, dx, dy, dz, 20);
            if (t < 0) continue;
            double hx = ex + dx * t, hy = ey + dy * t, hz = ez + dz * t;
            int face = faceOf(box, hx, hy, hz);
            // vanilla snaps the hit onto the face plane (Vec3.getIntermediateWith...), so the across value is exact
            if (face == 0) hy = by; else if (face == 1) hy = by + 1; else if (face == 2) hz = bz; else if (face == 3) hz = bz + 1;
            else if (face == 4) hx = bx; else hx = bx + 1;
            honest++;
            if (!ScaffoldCheck.cursorOnFace(face, quantize(hx - bx), quantize(hy - by), quantize(hz - bz))) honestBad++;
        }
        check(honest > 10000 && honestBad == 0, honest + " vanilla clicks on random faces: " + honestBad + " rejected");
        int centre = 0, zeroMax = 0, random = 0;
        for (int face = 0; face < 6; face++) {
            if (!ScaffoldCheck.cursorOnFace(face, 0.5F, 0.5F, 0.5F)) centre++;
            // (0,0,0) is a real corner of the down / north / west faces, but never on the up / south / east faces
            if (face % 2 == 1 && !ScaffoldCheck.cursorOnFace(face, 0, 0, 0)) zeroMax++;
            if (!ScaffoldCheck.cursorOnFace(face, quantize(r.nextDouble()), quantize(r.nextDouble()), quantize(r.nextDouble()))) random++;
        }
        check(centre == 6 && zeroMax == 3 && random == 6, "made-up hit vectors: block centre " + centre + "/6, zero on far faces "
                + zeroMax + "/3, random " + random + "/6");
    }

    private static int faceOf(AABB b, double x, double y, double z) {
        double[] dist = {Math.abs(y - b.minY), Math.abs(y - b.maxY), Math.abs(z - b.minZ), Math.abs(z - b.maxZ),
                Math.abs(x - b.minX), Math.abs(x - b.maxX)};
        int face = 0;
        for (int i = 1; i < 6; i++) if (dist[i] < dist[face]) face = i;
        return face;
    }
}
