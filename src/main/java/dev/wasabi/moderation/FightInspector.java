package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.player.MovementLog;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.EntityTracker;
import dev.wasabi.util.ActionBar;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Live Fight Inspector: staff watch a suspect's fight with what the server knows drawn into the world, visible only
 * to them.
 * <ul>
 *   <li>The suspect's line of sight as a particle ray (green where it meets the opponent's hitbox).</li>
 *   <li>The opponent's hitbox where the server has it (green) and, as a yellow ghost, where the suspect's client
 *   was most likely rendering it (one round trip earlier): the gap is what lag compensation forgives.</li>
 *   <li>An action-bar strip: aim error with a sparkline of the last two seconds, CPS, the lag-compensated reach and
 *   angle of the latest hit, and the combat model's latest score.</li>
 * </ul>
 * Main thread only; the task runs only while someone is inspecting.
 */
public final class FightInspector {

    private static final class Session {
        final UUID target;
        final double[] aim = new double[40];
        int n;

        Session(UUID target) {
            this.target = target;
        }
    }

    private static final String SPARK = "▁▂▃▄▅▆▇█";
    private final Wasabi plugin;
    private final Map<UUID, Session> sessions = new HashMap<UUID, Session>();
    private BukkitRunnable task;
    private long ticks;

    public FightInspector(Wasabi plugin) {
        this.plugin = plugin;
    }

    public boolean isInspecting(Player staff) {
        return sessions.containsKey(staff.getUniqueId());
    }

    /** Starts inspecting {@code target}; returns false when the target is unknown. */
    public boolean start(Player staff, Player target) {
        if (plugin.getPlayers().get(target) == null) return false;
        sessions.put(staff.getUniqueId(), new Session(target.getUniqueId()));
        if (plugin.getConfiguration().bool("inspector.auto-vanish", true) && plugin.getVanish() != null && !plugin.getVanish().isVanished(staff)) {
            plugin.getVanish().vanish(staff, false, true);
        }
        if (task == null) {
            task = new BukkitRunnable() {
                @Override
                public void run() {
                    tick();
                }
            };
            task.runTaskTimer(plugin, 1L, 1L);
        }
        return true;
    }

    public boolean stop(Player staff) {
        boolean had = sessions.remove(staff.getUniqueId()) != null;
        if (had) ActionBar.send(staff, "");
        if (sessions.isEmpty() && task != null) {
            task.cancel();
            task = null;
        }
        return had;
    }

    public void stopAll() {
        for (UUID id : new java.util.ArrayList<UUID>(sessions.keySet())) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) stop(p);
        }
        sessions.clear();
        if (task != null) task.cancel();
        task = null;
    }

    private void tick() {
        ticks++;
        double range = plugin.getConfiguration().num("inspector.max-distance", 48);
        for (Iterator<Map.Entry<UUID, Session>> it = sessions.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Session> e = it.next();
            Player staff = plugin.getServer().getPlayer(e.getKey());
            Player target = plugin.getServer().getPlayer(e.getValue().target);
            PlayerData d = target == null ? null : plugin.getPlayers().get(target);
            if (staff == null) {
                it.remove();
                continue;
            }
            if (d == null || !staff.getWorld().equals(target.getWorld()) || staff.getLocation().distanceSquared(target.getLocation()) > range * range) {
                it.remove();
                ActionBar.send(staff, "");
                staff.sendMessage(Style.info("Stopped inspecting: " + (d == null ? "the player left." : "out of range (" + (int) range + " blocks).")));
                continue;
            }
            try {
                draw(staff, target, d, e.getValue());
            } catch (RuntimeException ex) {
                it.remove();
                plugin.getLog().error("Fight inspector for " + staff.getName(), ex);
                staff.sendMessage(Style.error("The inspector stopped because of an error (see the console)."));
            }
        }
        if (sessions.isEmpty() && task != null) {
            task.cancel();
            task = null;
        }
    }

    private void draw(Player staff, Player target, PlayerData d, Session s) {
        double x, y, z, eye;
        float yaw, pitch;
        int attacked, ping;
        long lastAttack;
        List<double[]> recent;
        long now = System.currentTimeMillis();
        synchronized (d) {
            x = d.x;
            y = d.y;
            z = d.z;
            eye = d.eyeHeight();
            yaw = d.yaw;
            pitch = d.pitch;
            attacked = d.lastAttackedEntity;
            lastAttack = d.lastAttackTime;
            ping = d.ping();
            recent = d.movementLog.snapshot(now - 1000);
        }
        int cps = 0;
        for (double[] r : recent) if ((((int) r[6]) & MovementLog.SWING) != 0) cps++;
        World w = target.getWorld();
        double ex = x, ey = y + eye, ez = z;
        double ry = Math.toRadians(yaw), rp = Math.toRadians(pitch);
        double lx = -Math.sin(ry) * Math.cos(rp), ly = -Math.sin(rp), lz = Math.cos(ry) * Math.cos(rp);

        // opponent: the entity attacked in the last 3 s, as the server tracks it
        double[] opp = null, ghost = null;
        float hw = 0.3F, h = 1.8F;
        if (now - lastAttack < 3000) {
            EntityTracker.Tracked t = plugin.getEntityTracker().get(attacked);
            if (t != null && w.getName().equals(t.world)) {
                opp = t.latest();
                if (t.width > 0) hw = t.width / 2;
                if (t.height > 0) h = t.height;
                List<double[]> past = t.window(now - ping - 50, now - ping - 50);
                if (!past.isEmpty()) ghost = past.get(past.size() - 1);
            }
        }
        double hitDist = -1;
        if (opp != null) hitDist = rayBox(ex, ey, ez, lx, ly, lz, opp[0], opp[1], opp[2], hw, h, 6);
        double len = hitDist >= 0 ? hitDist : 5;
        for (double k = 0.6; k <= len; k += 0.3) {
            dust(staff, w, ex + lx * k, ey + ly * k, ez + lz * k, hitDist >= 0 ? 0.45F : 1F, hitDist >= 0 ? 1F : 1F, hitDist >= 0 ? 0.2F : 1F);
        }
        if (opp != null && ticks % 2 == 0) {
            box(staff, w, opp[0], opp[1], opp[2], hw, h, 0.4F, 1F, 0.25F);
            if (ghost != null && dist(ghost, opp) > 0.15) box(staff, w, ghost[0], ghost[1], ghost[2], hw, h, 1F, 0.85F, 0.1F);
        }
        // aim error to the opponent's centre
        double aimErr = Double.NaN;
        if (opp != null) {
            double dx = opp[0] - ex, dy = opp[1] + h / 2 - ey, dz = opp[2] - ez, l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (l > 1.0E-3) aimErr = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (lx * dx + ly * dy + lz * dz) / l))));
            s.aim[s.n++ % s.aim.length] = aimErr;
        }
        StringBuilder bar = new StringBuilder("{a}◉ {v}").append(target.getName()).append(" {m}│ ");
        if (Double.isNaN(aimErr)) bar.append("{m}no fight");
        else bar.append("{t}aim ").append(aimErr > 15 ? "{b}" : "{v}").append(Text.fmt(aimErr)).append("° {a}").append(spark(s));
        bar.append(" {m}│ {v}").append(cps).append("{t} cps");
        if (now - d.lastHitTime < 1500 && d.lastHitReach >= 0) {
            bar.append(" {m}│ {t}hit ").append(d.lastHitReach > 3.0 ? "{b}" : "{v}").append(Text.fmt3(d.lastHitReach)).append("{t}b ")
                    .append(d.lastHitRay ? "{g}on box" : "{b}" + Text.fmt(d.lastHitAngle) + "° off");
        }
        if (!Double.isNaN(d.lastModelScore)) bar.append(" {m}│ {t}model ").append(d.lastModelScore > 0.8 ? "{b}" : "{v}")
                .append(Math.round(d.lastModelScore * 100)).append('%');
        bar.append(" {m}│ {t}").append(ping).append("ms");
        ActionBar.send(staff, Style.fmt(bar.toString()));
    }

    private static String spark(Session s) {
        int count = Math.min(s.n, 20);
        if (count == 0) return "";
        StringBuilder b = new StringBuilder();
        for (int i = s.n - count; i < s.n; i++) {
            double v = s.aim[i % s.aim.length];
            int level = Double.isNaN(v) ? 0 : (int) Math.min(7, Math.round(Math.sqrt(Math.min(v, 30) / 30) * 7));
            b.append(SPARK.charAt(level));
        }
        return b.toString();
    }

    private static double dist(double[] a, double[] b) {
        double dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Distance along the ray to a box (feet at x,y,z), or -1. */
    static double rayBox(double ox, double oy, double oz, double dx, double dy, double dz, double x, double y, double z, double hw, double h, double max) {
        double[] o = {ox, oy, oz}, d = {dx, dy, dz}, lo = {x - hw, y, z - hw}, hi = {x + hw, y + h, z + hw};
        double tmin = 0, tmax = max;
        for (int k = 0; k < 3; k++) {
            if (Math.abs(d[k]) < 1.0E-9) {
                if (o[k] < lo[k] || o[k] > hi[k]) return -1;
                continue;
            }
            double a = (lo[k] - o[k]) / d[k], b = (hi[k] - o[k]) / d[k];
            if (a > b) {
                double t = a;
                a = b;
                b = t;
            }
            tmin = Math.max(tmin, a);
            tmax = Math.min(tmax, b);
            if (tmin > tmax) return -1;
        }
        return tmin;
    }

    private static void box(Player p, World w, double x, double y, double z, double hw, double h, float r, float g, float b) {
        double[][] c = {{-hw, -hw}, {hw, -hw}, {hw, hw}, {-hw, hw}};
        for (int i = 0; i < 4; i++) {
            double[] a = c[i], n = c[(i + 1) % 4];
            for (double k = 0; k < 1; k += 0.34) {
                double px = x + a[0] + (n[0] - a[0]) * k, pz = z + a[1] + (n[1] - a[1]) * k;
                dust(p, w, px, y, pz, r, g, b);
                dust(p, w, px, y + h, pz, r, g, b);
            }
            for (double k = 0; k <= h; k += 0.45) dust(p, w, x + a[0], y + k, z + a[1], r, g, b);
        }
    }

    /** One coloured dust particle sent to one player only. */
    private static void dust(Player p, World w, double x, double y, double z, float r, float g, float b) {
        p.spigot().playEffect(new Location(w, x, y, z), Effect.COLOURED_DUST, 0, 0, Math.max(0.001F, r), g, b, 1F, 0, 64);
    }
}
