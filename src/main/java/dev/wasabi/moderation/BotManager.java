package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.checks.combat.AuraBotCheck;
import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.packet.Npc;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Style;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Runs KillAura bot tests (see {@link AuraBotCheck}). Main thread only; the packet thread counts hits on the bot
 * through the fields on {@link PlayerData} under its lock.
 */
public final class BotManager {

    private static final String[] FIRST = {"Ender", "Swift", "Dark", "Frost", "Pixel", "Shadow", "Lucky", "Silent", "Crimson",
            "Echo", "Nova", "Storm", "Blaze", "Iron", "Mystic", "Toxic", "Lunar", "Rapid", "Wild", "Neon"};
    private static final String[] SECOND = {"Wolf", "Fox", "Hawk", "Knight", "Ninja", "Gamer", "Bear", "Viper", "Ghost", "Rider",
            "Sniper", "Tiger", "Pvp", "Miner", "Archer", "Bolt", "Crafter", "Raven", "Lynx", "Drake"};

    private static final class Run {
        final UUID target;
        final Npc npc;
        final UUID requester;
        final double phase;
        int age;

        Run(UUID target, Npc npc, UUID requester, double phase) {
            this.target = target;
            this.npc = npc;
            this.requester = requester;
            this.phase = phase;
        }
    }

    private final Wasabi plugin;
    private final Random random = new Random();
    private final Map<UUID, Run> runs = new HashMap<UUID, Run>();
    private final Map<UUID, Long> lastRun = new HashMap<UUID, Long>();
    private int started, caught;

    public int getStarted() {
        return started;
    }

    public int getCaught() {
        return caught;
    }

    public BotManager(Wasabi plugin) {
        this.plugin = plugin;
    }

    private AuraBotCheck check() {
        Check c = plugin.getDetection().getCheck("AuraBot");
        return c instanceof AuraBotCheck ? (AuraBotCheck) c : null;
    }

    public boolean isRunning(UUID id) {
        return runs.containsKey(id);
    }

    /** A combat flag was processed: start an automatic bot test when configured. */
    public void onFlag(PlayerData d, Check source, double vl) {
        if (source.getCategory() != CheckCategory.COMBAT || source.getName().equals("AuraBot")) return;
        AuraBotCheck c = check();
        if (c == null || !c.usable() || !c.autoSpawn() || vl < c.autoSpawnVl() || runs.containsKey(d.getUuid())) return;
        Long last = lastRun.get(d.getUuid());
        if (last != null && System.currentTimeMillis() - last < c.cooldownSeconds() * 1000L) return;
        Player p = plugin.getServer().getPlayer(d.getUuid());
        if (p != null) start(p, null);
    }

    /**
     * Starts a bot test on a player.
     *
     * @return null when started, otherwise why not
     */
    public String start(Player target, Player requester) {
        AuraBotCheck c = check();
        if (c == null || !c.usable()) return "The AuraBot check is disabled.";
        if (runs.containsKey(target.getUniqueId())) return "A bot test is already running on " + target.getName() + ".";
        if (target.getGameMode() == GameMode.CREATIVE || target.getGameMode() == GameMode.SPECTATOR || target.isDead()) {
            return target.getName() + " is in creative / spectator mode or dead.";
        }
        PlayerData d = plugin.getPlayers().get(target);
        if (d == null) return "No data for " + target.getName() + ".";
        if (!Npc.available()) return "Bot tests need the v1_8_R3 packet layer, which is unavailable (" + Npc.failure() + ").";
        Npc npc;
        try {
            String name = FIRST[random.nextInt(FIRST.length)] + SECOND[random.nextInt(SECOND.length)]
                    + (random.nextBoolean() ? String.valueOf(random.nextInt(99)) : "");
            npc = Npc.create(target.getWorld(), name, null, null);
            double[] pos = position(target, c, 0, random.nextDouble() * Math.PI * 2);
            npc.show(target, pos[0], pos[1], pos[2], (float) pos[3], 0);
            if (c.invisible()) npc.invisible(target, true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLog().error("Spawning the test bot for " + target.getName(), e);
            return "Could not spawn the bot; details are in logs/errors.log.";
        }
        synchronized (d) {
            d.botHits = 0;
            d.botBlindHits = 0;
            d.botClosestAngle = 180;
            for (double[] t : d.botTrail) t[0] = 0;
            d.botEntityId = npc.getId();
        }
        Run r = new Run(target.getUniqueId(), npc, requester == null ? null : requester.getUniqueId(), random.nextDouble() * Math.PI * 2);
        runs.put(target.getUniqueId(), r);
        started++;
        lastRun.put(target.getUniqueId(), System.currentTimeMillis());
        return null;
    }

    /** {x, y, z, yaw}: behind the player, swaying from side to side, facing them. */
    private static double[] position(Player p, AuraBotCheck c, int age, double phase) {
        org.bukkit.Location l = p.getLocation();
        double sway = Math.sin(age * 0.18 + phase) * 40.0; // degrees either side of straight behind
        double ang = Math.toRadians(l.getYaw() + 180.0 + sway);
        double dist = c.distance() + Math.sin(age * 0.11 + phase) * 0.3;
        double x = l.getX() - Math.sin(ang) * dist;
        double z = l.getZ() + Math.cos(ang) * dist;
        double y = l.getY() + Math.max(0, Math.sin(age * 0.23 + phase)) * 0.35;
        float yaw = (float) Math.toDegrees(Math.atan2(-(l.getX() - x), l.getZ() - z));
        return new double[]{x, y, z, yaw};
    }

    /** Every server tick. */
    public void tick() {
        if (runs.isEmpty()) return;
        AuraBotCheck c = check();
        Iterator<Run> it = runs.values().iterator();
        java.util.List<Run> ended = new ArrayList<Run>();
        long now = System.currentTimeMillis();
        while (it.hasNext()) {
            Run r = it.next();
            Player p = plugin.getServer().getPlayer(r.target);
            PlayerData d = p == null ? null : plugin.getPlayers().get(p);
            if (p == null || d == null || c == null || !c.usable() || p.isDead()) {
                it.remove();
                if (d != null) clear(d);
                continue;
            }
            r.age++;
            double[] pos = position(p, c, r.age, r.phase);
            try {
                if (r.age == 30) r.npc.hideFromTab(p);
                r.npc.move(p, pos[0], pos[1], pos[2], (float) pos[3], 5f);
                if (r.age % 9 == 0) r.npc.swing(p);
            } catch (ReflectiveOperationException e) {
                plugin.getLog().error("Moving the test bot for " + p.getName(), e);
                r.age = Integer.MAX_VALUE - 1;
            }
            synchronized (d) {
                double[] t = d.botTrail[d.botTrailHead];
                t[0] = now;
                t[1] = pos[0];
                t[2] = pos[1];
                t[3] = pos[2];
                d.botTrailHead = (d.botTrailHead + 1) % d.botTrail.length;
            }
            if (r.age >= c.durationTicks()) {
                it.remove();
                ended.add(r);
            }
        }
        for (Run r : ended) finish(r, c);
    }

    private void finish(Run r, AuraBotCheck c) {
        Player p = plugin.getServer().getPlayer(r.target);
        if (p == null) return;
        PlayerData d = plugin.getPlayers().get(p);
        try {
            r.npc.destroy(p);
        } catch (ReflectiveOperationException e) {
            plugin.getLog().error("Removing the test bot for " + p.getName(), e);
        }
        if (d == null) return;
        int hits, blind;
        double closest;
        synchronized (d) {
            hits = d.botHits;
            blind = d.botBlindHits;
            closest = d.botClosestAngle;
        }
        clear(d);
        c.report(d, hits, blind, r.age, closest);
        if (blind >= c.minBlindHits()) caught++;
        Player req = r.requester == null ? null : plugin.getServer().getPlayer(r.requester);
        if (req != null) {
            boolean caught = blind >= c.minBlindHits();
            req.sendMessage(Style.header("Bot test"));
            req.sendMessage(Style.row("Player", p.getName()));
            req.sendMessage(Style.row("Hits on the bot", String.valueOf(hits)));
            req.sendMessage(Style.row("Outside their view", blind + " {m}(needs " + c.minBlindHits() + ")"));
            req.sendMessage(Style.row("Result", caught ? "{b}&lHit the hidden bot - flagged" : hits > 0
                    ? "{w}Some hits, not conclusive" : "{g}No hits {m}(not proof of innocence)"));
            req.sendMessage(Style.footer());
        }
    }

    private static void clear(PlayerData d) {
        synchronized (d) {
            d.botEntityId = -1;
        }
    }

    /** The player left: forget the run (the bot only ever existed on their client). */
    public void onQuit(UUID id) {
        runs.remove(id);
    }

    public void stopAll() {
        for (Run r : new ArrayList<Run>(runs.values())) {
            Player p = plugin.getServer().getPlayer(r.target);
            if (p == null) continue;
            try {
                r.npc.destroy(p);
            } catch (ReflectiveOperationException e) {
                plugin.getLog().error("Removing the test bot for " + p.getName(), e);
            }
            PlayerData d = plugin.getPlayers().get(p);
            if (d != null) clear(d);
        }
        runs.clear();
    }
}
