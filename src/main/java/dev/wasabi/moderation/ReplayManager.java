package dev.wasabi.moderation;

import dev.wasabi.Wasabi;
import dev.wasabi.packet.Npc;
import dev.wasabi.player.MovementLog;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.ActionBar;
import dev.wasabi.util.Chat;
import dev.wasabi.util.Style;
import dev.wasabi.util.Text;
import dev.wasabi.violation.FlagEntry;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Replays. Wasabi records the last 30 seconds of every player (position, rotation, ground state, arm swings,
 * attacks and who was attacked, sneaking and sprinting, 20 samples a second) and keeps a recording for 15 minutes
 * after a player leaves, so kicked or banned players can still be reviewed.
 * <p>
 * A replay rebuilds the <b>whole fight</b>: the recorded player and everyone they fought or stood near are spawned as
 * ghosts (packet-only fake players in their skins and gear that only the watching staff member can see) and act out
 * the recording together, with swings, hits (hurt flash and sound on whoever was hit) and sneaking.
 * <p>
 * The replay does not play in the live world: the part of the map the fight happened in is rebuilt on a private
 * stage in an empty world ({@link ReplayStage}), so other players never walk through the scene and the staff member
 * is truly alone with it. They fly around freely or look through the suspect's eyes (POV), and control playback with
 * a hotbar (pause, back, next flag, speed, POV, flag list, exit); their own inventory is put back afterwards, also
 * after a crash. Flags show as a title, a particle burst and a mark on the action-bar timeline, not as chat spam.
 * Before a replay starts Wasabi checks whether the player flagged at all; without flags it only plays on request.
 * Main thread only.
 */
public final class ReplayManager implements org.bukkit.event.Listener {

    /** One recorded player. */
    public static final class Actor {
        final String name;
        final Object skin;
        final List<double[]> samples;
        final int entityId;
        final ItemStack[] gear;     // hand, boots, leggings, chestplate, helmet
        final int hitsDealt, hitsTaken;
        final double closest;

        Actor(String name, Object skin, List<double[]> samples, int entityId, ItemStack[] gear, int hitsDealt, int hitsTaken, double closest) {
            this.name = name;
            this.skin = skin;
            this.samples = samples;
            this.entityId = entityId;
            this.gear = gear;
            this.hitsDealt = hitsDealt;
            this.hitsTaken = hitsTaken;
            this.closest = closest;
        }
    }

    /** A recorded stretch of a fight plus the suspect's flags during it. Actor 0 is the suspect. */
    public static final class Recording {
        final String player;
        final String world;
        final List<Actor> actors;
        final List<FlagEntry> flags;
        final long createdAt = System.currentTimeMillis();

        Recording(String player, String world, List<Actor> actors, List<FlagEntry> flags) {
            this.player = player;
            this.world = world;
            this.actors = actors;
            this.flags = flags;
        }

        List<double[]> samples() {
            return actors.get(0).samples;
        }

        public long start() {
            return (long) samples().get(0)[0];
        }

        public double seconds() {
            List<double[]> s = samples();
            if (s.size() < 2) return 0;
            return (s.get(s.size() - 1)[0] - s.get(0)[0]) / 1000.0;
        }

        public int flagCount() {
            return flags.size();
        }

        public String getPlayer() {
            return player;
        }

        /** Distinct flagged checks with counts, most frequent first. */
        public Map<String, Integer> flaggedChecks() {
            final Map<String, Integer> m = new HashMap<String, Integer>();
            for (FlagEntry f : flags) {
                Integer n = m.get(f.check);
                m.put(f.check, n == null ? 1 : n + 1);
            }
            List<Map.Entry<String, Integer>> l = new ArrayList<Map.Entry<String, Integer>>(m.entrySet());
            Collections.sort(l, new Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    return b.getValue() - a.getValue();
                }
            });
            Map<String, Integer> out = new LinkedHashMap<String, Integer>();
            for (Map.Entry<String, Integer> e : l) out.put(e.getKey(), e.getValue());
            return out;
        }
    }

    private static final class Playback {
        final Recording rec;
        final Npc[] npcs;
        final int[] index;
        final boolean[] sneaking;
        double speed;
        double playhead;      // ms since the start of the recording
        boolean paused, pov, shown, finished;
        int flagIndex, age, finishedAge;
        BukkitTask task;
        ReplayStage.Stage stage;
        double ox, oz;
        ItemStack[] savedInventory, savedArmor;

        Playback(Recording rec, Npc[] npcs, double speed, boolean pov) {
            this.rec = rec;
            this.npcs = npcs;
            this.index = new int[npcs.length];
            this.sneaking = new boolean[npcs.length];
            this.speed = speed;
            this.pov = pov;
        }
    }

    private static final long KEEP_AFTER_QUIT_MS = 15 * 60 * 1000L;

    private final Wasabi plugin;
    private final Map<String, Recording> departed = new HashMap<String, Recording>();
    private final Map<UUID, Playback> playing = new HashMap<UUID, Playback>();
    private final Map<UUID, Object> skins = new HashMap<UUID, Object>();
    private final Set<UUID> building = new HashSet<UUID>();
    private final ReplayStage stages;
    private final java.io.File inventories;

    public ReplayManager(Wasabi plugin) {
        this.plugin = plugin;
        this.stages = new ReplayStage(plugin);
        this.inventories = new java.io.File(plugin.getDataFolder(), "replay-inventories");
    }

    public ReplayStage getStages() {
        return stages;
    }

    /** Remembers the skin of a joining player (needed for their ghost after they leave). */
    public void onJoin(Player p) {
        Object t = Npc.textures(p);
        if (t != null) skins.put(p.getUniqueId(), t);
    }

    /** Captures the recording of a player that is leaving the server. */
    public void onQuit(PlayerData d) {
        Recording r = capture(d, MovementLog.SIZE / 20);
        if (r != null) departed.put(d.getName().toLowerCase(Locale.ROOT), r);
        Iterator<Recording> it = departed.values().iterator();
        long now = System.currentTimeMillis();
        while (it.hasNext()) if (now - it.next().createdAt > KEEP_AFTER_QUIT_MS) it.remove();
    }

    /** The recording of an online player, or of one that left in the last 15 minutes. */
    public Recording find(String name, int seconds) {
        Player p = plugin.getServer().getPlayerExact(name);
        if (p == null) p = plugin.getServer().getPlayer(name);
        if (p != null) {
            PlayerData d = plugin.getPlayers().get(p);
            return d == null ? null : capture(d, seconds);
        }
        Recording r = departed.get(name.toLowerCase(Locale.ROOT));
        if (r == null || System.currentTimeMillis() - r.createdAt > KEEP_AFTER_QUIT_MS) return null;
        if (seconds >= r.seconds()) return r;
        long since = (long) r.samples().get(r.samples().size() - 1)[0] - seconds * 1000L;
        List<Actor> actors = new ArrayList<Actor>();
        for (Actor a : r.actors) {
            List<double[]> cut = new ArrayList<double[]>();
            for (double[] s : a.samples) if (s[0] >= since) cut.add(s);
            if (cut.size() >= 2) actors.add(new Actor(a.name, a.skin, cut, a.entityId, a.gear, a.hitsDealt, a.hitsTaken, a.closest));
            else if (a == r.actors.get(0)) return r;
        }
        List<FlagEntry> flags = new ArrayList<FlagEntry>();
        for (FlagEntry f : r.flags) if (f.time >= since) flags.add(f);
        return new Recording(r.player, r.world, actors, flags);
    }

    /** The recording's players for an Evidence File (actor 0 is the suspect). */
    public List<dev.wasabi.evidence.EvidenceExporter.ActorData> evidenceActors(Recording r) {
        List<dev.wasabi.evidence.EvidenceExporter.ActorData> out = new ArrayList<dev.wasabi.evidence.EvidenceExporter.ActorData>();
        for (Actor a : r.actors) out.add(new dev.wasabi.evidence.EvidenceExporter.ActorData(a.name, a.entityId, new ArrayList<double[]>(a.samples)));
        return out;
    }

    /** The suspect's flags during the recording, oldest first. */
    public List<FlagEntry> evidenceFlags(Recording r) {
        return new ArrayList<FlagEntry>(r.flags);
    }

    /** Non-experimental flags of a player in the last {@code seconds} (for buttons and lore). */
    public int recentFlags(PlayerData d, int seconds) {
        long since = System.currentTimeMillis() - seconds * 1000L;
        int n = 0;
        for (FlagEntry f : d.history) if (f.time >= since && !f.experimental) n++;
        return n;
    }

    private Recording capture(PlayerData d, int seconds) {
        long since = System.currentTimeMillis() - seconds * 1000L;
        List<double[]> samples;
        synchronized (d) {
            samples = d.movementLog.snapshot(since);
        }
        if (samples.size() < 2) return null;
        long first = (long) samples.get(0)[0];
        List<FlagEntry> flags = new ArrayList<FlagEntry>();
        for (FlagEntry f : d.history) if (f.time >= first && !f.experimental) flags.add(f);
        Collections.reverse(flags); // history is newest first; playback wants oldest first

        int maxOpponents = Math.max(0, Math.min(10, plugin.getConfiguration().integer("replay.max-opponents", 6)));
        double nearby = plugin.getConfiguration().num("replay.nearby-distance", 10.0);
        List<Actor> others = new ArrayList<Actor>();
        if (maxOpponents > 0) {
            for (PlayerData o : plugin.getPlayers().all()) {
                if (o == d || o.quit || o.worldName == null || !o.worldName.equals(d.worldName)) continue;
                List<double[]> os;
                synchronized (o) {
                    os = o.movementLog.snapshot(since);
                }
                if (os.size() < 2) continue;
                int dealt = 0, taken = 0;
                for (double[] s : samples) if ((int) s[8] == o.getEntityId()) taken++;   // the suspect hit them
                for (double[] s : os) if ((int) s[8] == d.getEntityId()) dealt++;         // they hit the suspect
                double closest = closest(samples, os);
                if (dealt + taken == 0 && closest > nearby) continue;
                others.add(actor(o, os, dealt, taken, closest));
            }
            Collections.sort(others, new Comparator<Actor>() {
                @Override
                public int compare(Actor a, Actor b) {
                    int ha = a.hitsDealt + a.hitsTaken, hb = b.hitsDealt + b.hitsTaken;
                    if (ha != hb) return hb - ha;
                    return Double.compare(a.closest, b.closest);
                }
            });
            while (others.size() > maxOpponents) others.remove(others.size() - 1);
        }
        List<Actor> actors = new ArrayList<Actor>();
        actors.add(actor(d, samples, 0, 0, 0));
        actors.addAll(others);
        return new Recording(d.getName(), d.worldName, actors, flags);
    }

    private Actor actor(PlayerData d, List<double[]> samples, int dealt, int taken, double closest) {
        Object skin = skins.get(d.getUuid());
        Player online = plugin.getServer().getPlayer(d.getUuid());
        if (skin == null && online != null) skin = Npc.textures(online);
        ItemStack[] gear = new ItemStack[5];
        if (online != null) {
            PlayerInventory inv = online.getInventory();
            gear[0] = copy(inv.getItemInHand());
            gear[1] = copy(inv.getBoots());
            gear[2] = copy(inv.getLeggings());
            gear[3] = copy(inv.getChestplate());
            gear[4] = copy(inv.getHelmet());
        }
        return new Actor(d.getName(), skin, samples, d.getEntityId(), gear, dealt, taken, closest);
    }

    private static ItemStack copy(ItemStack i) {
        return i == null ? null : i.clone();
    }

    /** Smallest distance between two players at matching times (every 5th sample). */
    private static double closest(List<double[]> a, List<double[]> b) {
        double best = Double.MAX_VALUE;
        int j = 0;
        for (int i = 0; i < b.size(); i += 5) {
            double[] s = b.get(i);
            while (j < a.size() - 1 && a.get(j + 1)[0] <= s[0]) j++;
            double[] t = a.get(j);
            if (Math.abs(t[0] - s[0]) > 250) continue;
            double dx = t[1] - s[1], dy = t[2] - s[2], dz = t[3] - s[3];
            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        return best;
    }

    public boolean isPlaying(Player staff) {
        return playing.containsKey(staff.getUniqueId());
    }

    /**
     * The "did they even flag?" gate in front of a replay. Without flags it says so and offers a button to play
     * anyway; returns true when the replay should start now.
     */
    public boolean confirm(Player staff, Recording rec, int seconds, double speed, boolean pov, boolean force) {
        if (rec.flagCount() > 0 || force) return true;
        staff.sendMessage(Style.header("Replay"));
        staff.sendMessage(Style.row("Player", rec.player));
        staff.sendMessage(Style.row("Flags", "{a}none {t}in the last {v}" + Math.round(rec.seconds()) + "s"));
        staff.sendMessage(Style.line("{t}They did not flag in this recording, so there is nothing to review."));
        if (rec.actors.size() > 1) {
            staff.sendMessage(Style.line("{m}It still contains a fight with " + (rec.actors.size() - 1) + " other player"
                    + (rec.actors.size() == 2 ? "" : "s") + "."));
        }
        Chat.send(staff, Style.fmt("{rail} {m}[{a}Replay anyway{m}]"), Style.fmt("{t}Play the recording without flags"),
                "/wasabi replay " + rec.player + " " + seconds + " " + Text.fmt(speed) + (pov ? " pov" : " free") + " force", false);
        staff.sendMessage(Style.footer());
        return false;
    }

    /** Starts a replay for a staff member: builds the stage first (when enabled), then plays. */
    public void start(final Player staff, final Recording rec, final double speed, final boolean pov) {
        stop(staff, false);
        final World world = rec.world == null ? null : plugin.getServer().getWorld(rec.world);
        if (world == null) {
            staff.sendMessage(Style.error("The world of that recording is not loaded."));
            return;
        }
        if (!Npc.available()) {
            staff.sendMessage(Style.error("Replays need the v1_8_R3 packet layer, which is unavailable here (" + Npc.failure() + ")."));
            return;
        }
        final UUID id = staff.getUniqueId();
        if (!building.add(id)) {
            staff.sendMessage(Style.error("Your replay stage is still being built."));
            return;
        }
        if (!stages.enabled()) {
            building.remove(id);
            begin(staff, rec, speed, pov, world, null);
            return;
        }
        int[] box = bounds(rec);
        staff.sendTitle(Style.fmt("{p}&lREPLAY"), Style.fmt("{t}Rebuilding the scene of {v}" + rec.player + "{t}..."));
        stages.build(world, box[0], box[1], box[2], box[3], box[4], box[5], (stage, error) -> {
            building.remove(id);
            if (!staff.isOnline()) {
                stages.clear(stage, false);
                return;
            }
            if (stage == null) {
                staff.sendMessage(Style.error("Could not build the replay stage (" + error + "); playing in the live world instead."));
                begin(staff, rec, speed, pov, world, null);
                return;
            }
            begin(staff, rec, speed, pov, stage.world, stage);
        });
    }

    /** The block box around everyone in the recording, padded ({@code replay.stage.padding}). */
    private int[] bounds(Recording rec) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (Actor a : rec.actors) {
            for (double[] sm : a.samples) {
                minX = Math.min(minX, sm[1]);
                minY = Math.min(minY, sm[2]);
                minZ = Math.min(minZ, sm[3]);
                maxX = Math.max(maxX, sm[1]);
                maxY = Math.max(maxY, sm[2]);
                maxZ = Math.max(maxZ, sm[3]);
            }
        }
        int pad = Math.max(4, plugin.getConfiguration().integer("replay.stage.padding", 14));
        return new int[]{(int) Math.floor(minX) - pad, (int) Math.floor(minY) - 8, (int) Math.floor(minZ) - pad,
                (int) Math.floor(maxX) + pad, (int) Math.floor(maxY) + 10, (int) Math.floor(maxZ) + pad};
    }

    private void begin(final Player staff, Recording rec, double speed, boolean pov, World world, ReplayStage.Stage stage) {
        World source = rec.world == null ? null : plugin.getServer().getWorld(rec.world);
        Npc[] npcs = new Npc[rec.actors.size()];
        try {
            for (int i = 0; i < npcs.length; i++) {
                Actor a = rec.actors.get(i);
                String color = i == 0 ? "§a" : "§f";
                npcs[i] = Npc.create(world, color + (a.name.length() > 14 ? a.name.substring(0, 14) : a.name), null, a.skin);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLog().error("Creating the replay ghosts of " + rec.player, e);
            staff.sendMessage(Style.error("Could not create the replay ghosts; details are in logs/errors.log."));
            stages.clear(stage, false);
            return;
        }
        plugin.getModeration().enterSpectator(staff);
        final Playback pb = new Playback(rec, npcs, clampSpeed(speed), pov);
        pb.stage = stage;
        if (stage != null) {
            pb.ox = stage.ox;
            pb.oz = stage.oz;
        }
        // start a few seconds before the first flag, so staff do not sit through 20 quiet seconds
        if (!rec.flags.isEmpty() && plugin.getConfiguration().bool("replay.start-at-first-flag", true)) {
            long lead = Math.max(0, plugin.getConfiguration().integer("replay.lead-seconds", 4)) * 1000L;
            seek(pb, Math.max(0, rec.flags.get(0).time - rec.start() - lead));
        }
        double[] at = shift(pb, position(rec.samples(), rec.start() + (long) pb.playhead));
        staff.teleport(camera(world, at));
        if (!staff.getAllowFlight()) staff.setAllowFlight(true);
        staff.setFlying(true);
        if (source != null && stage != null) staff.setPlayerTime(source.getTime(), false);
        playing.put(staff.getUniqueId(), pb);
        PlayerData sd = plugin.getPlayers().get(staff);
        if (sd != null) sd.watchingReplay = true;
        giveControls(staff, pb);
        intro(staff, pb);
        // spectators cannot use hotbar items, so they get the clickable chat controls instead
        if (staff.getGameMode() == org.bukkit.GameMode.SPECTATOR) controls(staff);
        pb.task = plugin.getServer().getScheduler().runTaskTimer(plugin, new Runnable() {
            @Override
            public void run() {
                try {
                    tick(staff, pb);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    plugin.getLog().error("Replay of " + pb.rec.player + " for " + staff.getName(), e);
                    staff.sendMessage(Style.error("The replay stopped because of an error; details are in logs/errors.log."));
                    stop(staff, true);
                }
            }
        }, 1L, 1L);
    }

    /** A recorded {time, x, y, z, ...} moved onto the stage. */
    private static double[] shift(Playback pb, double[] p) {
        double[] c = p.clone();
        c[1] += pb.ox;
        c[3] += pb.oz;
        return c;
    }

    /** Spectator position: 4 blocks behind and 2 above the sample, looking at it. */
    private static Location camera(World world, double[] s) {
        double yawRad = Math.toRadians(s[4]);
        double bx = s[1] + Math.sin(yawRad) * 4.0, bz = s[3] - Math.cos(yawRad) * 4.0;
        Location l = new Location(world, bx, s[2] + 2.2, bz);
        double dx = s[1] - bx, dy = (s[2] + 1.0) - l.getY(), dz = s[3] - bz;
        l.setYaw((float) Math.toDegrees(Math.atan2(-dx, dz)));
        l.setPitch((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
        return l;
    }

    private static double clampSpeed(double s) {
        return Math.max(0.25, Math.min(4.0, s));
    }

    /** A title and one chat line (details in its hover) instead of a wall of text. */
    private void intro(Player staff, Playback pb) {
        Recording r = pb.rec;
        String flags = r.flags.isEmpty() ? "{a}no flags" : "{a}" + r.flags.size() + " flag" + (r.flags.size() == 1 ? "" : "s");
        staff.sendTitle(Style.fmt("{p}&lREPLAY {a}" + r.player), Style.fmt(flags + " {m}\u00b7 {t}" + (r.actors.size() > 1
                ? "fight with " + (r.actors.size() - 1) + " player" + (r.actors.size() == 2 ? "" : "s") : "no one else involved")));
        StringBuilder hover = new StringBuilder("{a}&lReplay of " + r.player);
        hover.append("\n{t}Length {v}").append(String.format(Locale.ROOT, "%.1fs", r.seconds())).append(" {m}at {v}").append(Text.fmt(pb.speed)).append("x");
        if (!r.flags.isEmpty()) {
            hover.append("\n\n{t}Flags:");
            for (Map.Entry<String, Integer> e : r.flaggedChecks().entrySet()) hover.append("\n {a}").append(e.getKey()).append(" {m}x").append(e.getValue());
        }
        if (r.actors.size() > 1) {
            hover.append("\n\n{t}In the fight:");
            for (int i = 1; i < r.actors.size(); i++) {
                Actor a = r.actors.get(i);
                hover.append("\n {v}").append(a.name).append(" {m}").append(a.hitsDealt + a.hitsTaken > 0
                        ? "(hit " + a.hitsTaken + "x, hit back " + a.hitsDealt + "x)" : "(nearby)");
            }
        }
        if (pb.stage != null) hover.append("\n\n{m}Rebuilt on a private stage (").append(pb.stage.blocks).append(" blocks).");
        hover.append("\n{m}Use the hotbar to control playback.");
        Chat.send(staff, Style.fmt(Style.prefix() + "{t}Replaying {v}" + r.player + " {m}\u00b7 " + flags + " {m}\u00b7 {t}"
                + String.format(Locale.ROOT, "%.0fs", r.seconds()) + " {m}(hover)"), Style.fmt(hover.toString()), null, false);
    }

    /** Short feedback in the subtitle (the action bar is the timeline). */
    private static void notice(Player staff, String text) {
        staff.sendTitle("", Style.fmt(text));
    }

    /** The clickable control bar. */
    public void controls(Player staff) {
        List<BaseComponent> row = new ArrayList<BaseComponent>();
        row.add(new TextComponent(TextComponent.fromLegacyText(Style.fmt("{rail} "))));
        row.add(button("▌▌", "/wasabi replay pause", "Pause or resume"));
        row.add(button("« 5s", "/wasabi replay back", "Back 5 seconds"));
        row.add(button("Next flag »", "/wasabi replay next", "Jump to just before the next flag"));
        row.add(button("0.5x", "/wasabi replay speed 0.5", "Half speed"));
        row.add(button("1x", "/wasabi replay speed 1", "Normal speed"));
        row.add(button("2x", "/wasabi replay speed 2", "Double speed"));
        Chat.send(staff, row.toArray(new BaseComponent[0]));
        List<BaseComponent> row2 = new ArrayList<BaseComponent>();
        row2.add(new TextComponent(TextComponent.fromLegacyText(Style.fmt("{rail} "))));
        row2.add(button("POV", "/wasabi replay pov", "Look through their eyes / fly freely"));
        row2.add(button("Restart", "/wasabi replay restart", "Play from the start"));
        row2.add(Chat.part(Style.fmt("{m}[{p}&lStop{m}]"), Style.fmt("{t}End the replay"), "/wasabi replay stop", false));
        Chat.send(staff, row2.toArray(new BaseComponent[0]));
    }

    private static TextComponent button(String label, String command, String hover) {
        return Chat.part(Style.fmt("{m}[{a}" + label + "{m}] "), Style.fmt("{t}" + hover), command, false);
    }

    /** Interpolated {time, x, y, z, yaw, pitch} of a sample list at a wall-clock time. */
    private static double[] position(List<double[]> s, long clock) {
        int i = 0;
        while (i < s.size() - 1 && s.get(i + 1)[0] <= clock) i++;
        return interpolate(s, i, clock);
    }

    private static double[] interpolate(List<double[]> s, int i, long clock) {
        double[] a = s.get(i);
        double[] b = i + 1 < s.size() ? s.get(i + 1) : a;
        double t = b[0] > a[0] ? Math.max(0, Math.min(1, (clock - a[0]) / (b[0] - a[0]))) : 0;
        return new double[]{clock, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t, a[3] + (b[3] - a[3]) * t,
                a[4] + wrap(b[4] - a[4]) * t, a[5] + (b[5] - a[5]) * t};
    }

    /** Moves the playhead (ms since start) and re-syncs every actor and the flag cursor. */
    private static void seek(Playback pb, double ms) {
        pb.playhead = Math.max(0, Math.min(pb.rec.seconds() * 1000.0, ms));
        long clock = pb.rec.start() + (long) pb.playhead;
        for (int k = 0; k < pb.npcs.length; k++) {
            List<double[]> s = pb.rec.actors.get(k).samples;
            int i = 0;
            while (i < s.size() - 1 && s.get(i + 1)[0] <= clock) i++;
            pb.index[k] = i;
        }
        int f = 0;
        while (f < pb.rec.flags.size() && pb.rec.flags.get(f).time < clock) f++;
        pb.flagIndex = f;
        pb.finished = false;
    }

    private void tick(Player staff, Playback pb) throws ReflectiveOperationException {
        if (!staff.isOnline()) {
            stop(staff, false);
            return;
        }
        pb.age++;
        Recording rec = pb.rec;
        if (pb.stage != null && pb.age > 5) {
            if (!stages.isStageWorld(staff.getWorld())) { // they teleported away
                stop(staff, false);
                return;
            }
            if (staff.getLocation().getY() < pb.stage.floorY() - 12) { // fell off the diorama
                Npc n = pb.npcs[0];
                staff.teleport(camera(staff.getWorld(), new double[]{0, n.getX(), n.getY(), n.getZ(), staff.getLocation().getYaw()}));
                staff.setAllowFlight(true);
                staff.setFlying(true);
            }
        }
        long clock = rec.start() + (long) pb.playhead;
        if (!pb.shown) {
            if (pb.age < 5) return; // let the client load the chunks around the new position first
            for (int k = 0; k < pb.npcs.length; k++) {
                Actor a = rec.actors.get(k);
                double[] p = shift(pb, position(a.samples, clock));
                pb.npcs[k].show(staff, p[1], p[2], p[3], (float) p[4], (float) p[5]);
                for (int slot = 0; slot < 5; slot++) if (a.gear[slot] != null) pb.npcs[k].equip(staff, slot, a.gear[slot]);
            }
            pb.shown = true;
            if (pb.pov) pb.npcs[0].camera(staff);
            return;
        }
        if (pb.age == 45) for (Npc n : pb.npcs) n.hideFromTab(staff); // skins are loaded by now
        double total = rec.seconds() * 1000.0;
        boolean advancing = !pb.paused && !pb.finished;
        if (advancing) pb.playhead = Math.min(total, pb.playhead + 50.0 * pb.speed);
        clock = rec.start() + (long) pb.playhead;

        double[] suspectPos = null;
        for (int k = 0; k < pb.npcs.length; k++) {
            List<double[]> s = rec.actors.get(k).samples;
            boolean swing = false;
            while (pb.index[k] < s.size() - 1 && s.get(pb.index[k] + 1)[0] <= clock) {
                pb.index[k]++;
                double[] cur = s.get(pb.index[k]);
                int act = (int) cur[6];
                if ((act & MovementLog.SWING) != 0) swing = true;
                if ((act & MovementLog.ATTACK) != 0 && advancing) hit(staff, pb, (int) cur[8]);
            }
            double[] p = shift(pb, interpolate(s, pb.index[k], clock));
            if (k == 0) suspectPos = p;
            if (advancing || pb.age % 20 == 0) pb.npcs[k].move(staff, p[1], p[2], p[3], (float) p[4], (float) p[5]);
            if (swing && advancing) pb.npcs[k].swing(staff);
            boolean sneaking = (((int) s.get(pb.index[k])[6]) & MovementLog.SNEAK) != 0;
            if (sneaking != pb.sneaking[k]) {
                pb.sneaking[k] = sneaking;
                pb.npcs[k].sneak(staff, sneaking);
            }
        }

        while (pb.flagIndex < rec.flags.size() && rec.flags.get(pb.flagIndex).time <= clock) {
            mark(staff, pb, rec.flags.get(pb.flagIndex++), suspectPos);
        }

        ActionBar.send(staff, timeline(pb, total));

        if (!pb.finished && pb.playhead >= total) {
            pb.finished = true;
            pb.finishedAge = pb.age;
            staff.sendTitle(Style.fmt("{p}&lEND"), Style.fmt("{t}Restart from the hotbar, or it closes in 10s"));
        }
        if (pb.finished && pb.age - pb.finishedAge > 200) stop(staff, true); // 10 s after the end
    }

    /** Someone attacked the entity {@code target}: flash whichever ghost that was and play the hit sound. */
    private void hit(Player staff, Playback pb, int target) throws ReflectiveOperationException {
        if (target < 0) return;
        for (int k = 0; k < pb.npcs.length; k++) {
            if (pb.rec.actors.get(k).entityId != target) continue;
            Npc n = pb.npcs[k];
            n.hurt(staff);
            staff.playSound(new Location(staff.getWorld(), n.getX(), n.getY(), n.getZ()), Sound.HURT_FLESH, 0.6f, 1.0f);
            return;
        }
    }

    private void mark(Player staff, Playback pb, FlagEntry f, double[] at) {
        if (at != null) {
            Location l = new Location(staff.getWorld(), at[1], at[2] + 1.0, at[3]);
            staff.spigot().playEffect(l, Effect.HAPPY_VILLAGER, 0, 0, 0.4f, 0.7f, 0.4f, 0.0f, 30, 64);
            staff.spigot().playEffect(l.clone().add(0, 1.3, 0), Effect.CRIT, 0, 0, 0.3f, 0.2f, 0.3f, 0.1f, 12, 64);
            staff.playSound(l, Sound.NOTE_PLING, 0.7f, 1.6f);
        }
        double sec = (f.time - pb.rec.start()) / 1000.0;
        staff.sendTitle("", Style.fmt("{a}\u25a0 {v}" + f.check + " {m}x" + Math.round(f.vl) + " {m}at " + String.format(Locale.ROOT, "%.1fs", sec)));
        if (!plugin.getConfiguration().bool("replay.flags-in-chat", false)) return;
        Chat.send(staff, Style.fmt("{rail} {a}■ {m}" + String.format(Locale.ROOT, "%5.1fs ", sec) + "{v}" + pb.rec.player + " {t}flagged {v}"
                        + f.check + " {t}(x" + Math.round(f.vl) + ")"),
                Style.fmt("{brand} {t}&l" + f.check + "\n{m}" + f.category + "\n\n{rail} {t}" + Text.sanitize(f.info)
                        + "\n{rail} {t}Ping {m}{arrow} " + Style.ping(f.ping) + "  {t}TPS {m}{arrow} " + Style.tps(f.tps)), null, false);
    }

    /** "REPLAY Name ► [|||||■|||····|··] 12.4/30.0s 1x" with the flags as bright squares on the timeline. */
    private String timeline(Playback pb, double totalMs) {
        int len = 40;
        int pos = totalMs <= 0 ? len : (int) Math.round(pb.playhead / totalMs * len);
        boolean[] marks = new boolean[len];
        for (FlagEntry f : pb.rec.flags) {
            int m = totalMs <= 0 ? 0 : (int) Math.min(len - 1, Math.max(0, (f.time - pb.rec.start()) / totalMs * len));
            marks[m] = true;
        }
        StringBuilder bar = new StringBuilder();
        String cur = null;
        for (int i = 0; i < len; i++) {
            String c = marks[i] ? "{a}" : i < pos ? "{p}" : "{m}";
            if (!c.equals(cur)) {
                bar.append(c);
                cur = c;
            }
            bar.append(marks[i] ? '■' : i < pos ? '|' : '·');
        }
        String state = pb.finished ? "{m}END" : pb.paused ? "{a}▌▌" : "{a}►";
        return Style.fmt("{p}&lREPLAY {a}" + pb.rec.player + " " + state + " {m}[" + bar + "{m}] {t}"
                + String.format(Locale.ROOT, "%.1f", pb.playhead / 1000.0) + "{m}/{t}" + String.format(Locale.ROOT, "%.1fs", totalMs / 1000.0)
                + " {m}" + Text.fmt(pb.speed) + "x" + (pb.pov ? " {a}POV" : ""));
    }

    private static double wrap(double deg) {
        deg %= 360.0;
        if (deg >= 180.0) deg -= 360.0;
        if (deg < -180.0) deg += 360.0;
        return deg;
    }

    public boolean togglePause(Player staff) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        pb.paused = !pb.paused;
        notice(staff, pb.paused ? "{v}Paused" : "{a}Playing");
        refreshControls(staff, pb);
        return true;
    }

    public boolean setSpeed(Player staff, double speed) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        pb.speed = clampSpeed(speed);
        notice(staff, "{t}Speed {v}" + Text.fmt(pb.speed) + "x");
        refreshControls(staff, pb);
        return true;
    }

    public boolean restart(Player staff) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        seek(pb, 0);
        pb.paused = false;
        notice(staff, "{t}Restarted");
        return true;
    }

    public boolean back(Player staff, int seconds) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        seek(pb, pb.playhead - seconds * 1000.0);
        notice(staff, "{t}Back to {v}" + String.format(Locale.ROOT, "%.1fs", pb.playhead / 1000.0));
        return true;
    }

    /** Jumps to 2 seconds before the next flag. */
    public boolean nextFlag(Player staff) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        long clock = pb.rec.start() + (long) pb.playhead;
        for (FlagEntry f : pb.rec.flags) {
            if (f.time > clock + 2100) {
                seek(pb, f.time - pb.rec.start() - 2000);
                pb.paused = false;
                notice(staff, "{t}Next: {v}" + f.check + " {t}at {v}" + String.format(Locale.ROOT, "%.1fs", (f.time - pb.rec.start()) / 1000.0));
                return true;
            }
        }
        notice(staff, "{m}No more flags after this point");
        return true;
    }

    public boolean togglePov(Player staff) {
        Playback pb = playing.get(staff.getUniqueId());
        if (pb == null) return false;
        pb.pov = !pb.pov;
        try {
            if (pb.pov) {
                pb.npcs[0].camera(staff);
            } else {
                Npc.resetCamera(staff);
                Npc n = pb.npcs[0];
                staff.teleport(camera(staff.getWorld(), new double[]{0, n.getX(), n.getY(), n.getZ(), staff.getLocation().getYaw()}));
            }
        } catch (ReflectiveOperationException e) {
            plugin.getLog().error("Replay camera for " + staff.getName(), e);
        }
        notice(staff, pb.pov ? "{t}Through {v}" + pb.rec.player + "{t}'s eyes" : "{t}Free camera");
        refreshControls(staff, pb);
        return true;
    }

    /** Ends a replay; restores the staff member's location and game mode. */
    public boolean stop(Player staff, boolean restore) {
        Playback pb = playing.remove(staff.getUniqueId());
        if (pb == null) return false;
        if (pb.task != null) pb.task.cancel();
        PlayerData sd = plugin.getPlayers().get(staff);
        if (sd != null) sd.watchingReplay = false;
        if (staff.isOnline()) {
            try {
                if (pb.pov) Npc.resetCamera(staff);
                if (pb.shown) for (Npc n : pb.npcs) n.destroy(staff);
            } catch (ReflectiveOperationException e) {
                plugin.getLog().error("Removing the replay ghosts for " + staff.getName(), e);
            }
            ActionBar.send(staff, "");
            staff.resetTitle();
            staff.resetPlayerTime();
            restoreInventory(staff, pb);
            plugin.getModeration().stopSpectating(staff);
        }
        stages.clear(pb.stage, !plugin.isEnabled());
        return true;
    }

    public void stopAll() {
        for (UUID id : new ArrayList<UUID>(playing.keySet())) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) stop(p, true);
            else {
                Playback pb = playing.remove(id);
                if (pb != null && pb.task != null) pb.task.cancel();
                if (pb != null) stages.clear(pb.stage, true);
            }
        }
    }

    private static final String CONTROL_MARK = "Wasabi replay control";
    private static final String[] CONTROLS = {"pause", "back", "next", "speed", "pov", "flags", "restart", null, "exit"};
    private static final double[] SPEEDS = {0.25, 0.5, 1.0, 2.0, 4.0};

    private static ItemStack control(org.bukkit.Material m, int data, String name, String... lore) {
        List<String> l = new ArrayList<String>();
        for (String x : lore) l.add(x);
        l.add("");
        l.add("{m}" + CONTROL_MARK);
        return dev.wasabi.gui.Menu.icon(m, data, name, l);
    }

    /** Saves the staff member's inventory (memory and disk) and hands out the control hotbar. */
    private void giveControls(Player staff, Playback pb) {
        PlayerInventory inv = staff.getInventory();
        pb.savedInventory = inv.getContents().clone();
        pb.savedArmor = inv.getArmorContents().clone();
        saveInventoryFile(staff, pb);
        inv.clear();
        inv.setArmorContents(new ItemStack[4]);
        refreshControls(staff, pb);
        inv.setHeldItemSlot(0);
    }

    private void refreshControls(Player staff, Playback pb) {
        if (pb.savedInventory == null) return;
        PlayerInventory inv = staff.getInventory();
        inv.setItem(0, pb.paused ? control(org.bukkit.Material.INK_SACK, 8, "{v}&lPaused {m}\u00bb {a}Right-click to play")
                : control(org.bukkit.Material.INK_SACK, 10, "{a}&lPlaying {m}\u00bb {t}Right-click to pause"));
        inv.setItem(1, control(org.bukkit.Material.ARROW, 0, "{a}&lBack 5 seconds"));
        inv.setItem(2, control(org.bukkit.Material.FEATHER, 0, "{a}&lNext flag", "{t}Jumps to 2s before the next flag"));
        inv.setItem(3, dev.wasabi.gui.Menu.amount(control(org.bukkit.Material.WATCH, 0, "{a}&lSpeed {m}\u00bb {v}" + Text.fmt(pb.speed) + "x",
                "{t}Right-click: faster", "{t}Left-click: slower"), Math.max(1, (int) Math.round(pb.speed * 4))));
        inv.setItem(4, control(org.bukkit.Material.EYE_OF_ENDER, 0, "{a}&lCamera {m}\u00bb {v}" + (pb.pov ? "POV" : "free"),
                "{t}Look through " + pb.rec.player + "'s eyes", "{t}or fly around freely"));
        inv.setItem(5, control(org.bukkit.Material.BOOK, 0, "{a}&lFlags {m}\u00bb {v}" + pb.rec.flags.size(), "{t}Every flag; click one to jump to it"));
        inv.setItem(6, control(org.bukkit.Material.NETHER_STAR, 0, "{a}&lRestart"));
        inv.setItem(8, control(org.bukkit.Material.BARRIER, 0, "{p}&lExit replay"));
        staff.updateInventory();
    }

    private void restoreInventory(Player staff, Playback pb) {
        if (pb.savedInventory == null) return;
        staff.getInventory().setContents(pb.savedInventory);
        staff.getInventory().setArmorContents(pb.savedArmor);
        staff.updateInventory();
        pb.savedInventory = null;
        new java.io.File(inventories, staff.getUniqueId() + ".yml").delete();
    }

    private void saveInventoryFile(Player staff, Playback pb) {
        org.bukkit.configuration.file.YamlConfiguration y = new org.bukkit.configuration.file.YamlConfiguration();
        y.set("name", staff.getName());
        y.set("contents", java.util.Arrays.asList(pb.savedInventory));
        y.set("armor", java.util.Arrays.asList(pb.savedArmor));
        try {
            if (!inventories.isDirectory() && !inventories.mkdirs()) throw new java.io.IOException("cannot create " + inventories);
            y.save(new java.io.File(inventories, staff.getUniqueId() + ".yml"));
        } catch (java.io.IOException e) {
            plugin.getLog().error("Saving the inventory of " + staff.getName() + " before a replay", e);
        }
    }

    /** After a crash during a replay: give the inventory back on the next join. */
    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onJoinRestore(org.bukkit.event.player.PlayerJoinEvent e) {
        java.io.File f = new java.io.File(inventories, e.getPlayer().getUniqueId() + ".yml");
        if (!f.isFile()) return;
        org.bukkit.configuration.file.YamlConfiguration y = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(f);
        List<?> c = y.getList("contents"), a = y.getList("armor");
        if (c == null || a == null) {
            plugin.getLog().warn("replay-inventories/" + f.getName() + " is unreadable; left in place");
            return;
        }
        e.getPlayer().getInventory().setContents(c.toArray(new ItemStack[0]));
        e.getPlayer().getInventory().setArmorContents(a.toArray(new ItemStack[0]));
        if (!f.delete()) plugin.getLog().warn("Could not delete " + f);
        e.getPlayer().sendMessage(Style.info("Your inventory from before the replay was restored."));
    }

    private String heldControl(Player p) {
        if (!playing.containsKey(p.getUniqueId())) return null;
        ItemStack it = p.getItemInHand();
        if (it == null || !it.hasItemMeta() || !it.getItemMeta().hasLore()) return null;
        List<String> lore = it.getItemMeta().getLore();
        if (!Text.strip(lore.get(lore.size() - 1)).equals(CONTROL_MARK)) return null;
        int slot = p.getInventory().getHeldItemSlot();
        return slot < CONTROLS.length ? CONTROLS[slot] : null;
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onControl(org.bukkit.event.player.PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!playing.containsKey(p.getUniqueId())) return;
        e.setCancelled(true);
        String c = heldControl(p);
        if (c == null || e.getAction() == org.bukkit.event.block.Action.PHYSICAL) return;
        boolean left = e.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_AIR || e.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK;
        Playback pb = playing.get(p.getUniqueId());
        switch (c) {
            case "pause": togglePause(p); break;
            case "back": back(p, 5); break;
            case "next": nextFlag(p); break;
            case "speed": {
                int i = 0;
                while (i < SPEEDS.length - 1 && SPEEDS[i] < pb.speed - 1e-6) i++;
                i = left ? Math.max(0, i - 1) : Math.min(SPEEDS.length - 1, i + 1);
                setSpeed(p, SPEEDS[i]);
                break;
            }
            case "pov": togglePov(p); break;
            case "flags": flagMenu(p, pb); break;
            case "restart": restart(p); break;
            case "exit": stop(p, true); break;
            default: break;
        }
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onDrop(org.bukkit.event.player.PlayerDropItemEvent e) {
        if (playing.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onInventory(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (playing.containsKey(e.getWhoClicked().getUniqueId()) && !(e.getInventory().getHolder() instanceof dev.wasabi.gui.Menu)) e.setCancelled(true);
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onPickup(org.bukkit.event.player.PlayerPickupItemEvent e) {
        if (playing.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    public void onQuitStop(org.bukkit.event.player.PlayerQuitEvent e) {
        if (playing.containsKey(e.getPlayer().getUniqueId())) stop(e.getPlayer(), true);
    }

    /** Every flag of the recording; clicking one jumps to just before it. */
    private void flagMenu(Player staff, final Playback pb) {
        dev.wasabi.gui.Menu m = new dev.wasabi.gui.Menu("&2&lFlags &8\u00bb &8" + pb.rec.player, 6).frame();
        int[] slots = m.inner();
        if (pb.rec.flags.isEmpty()) m.set(22, dev.wasabi.gui.Menu.icon(org.bukkit.Material.STAINED_GLASS_PANE, 5, "{a}&lNo flags",
                "{t}" + pb.rec.player + " did not flag in this recording."), null);
        for (int i = 0; i < pb.rec.flags.size() && i < slots.length; i++) {
            final FlagEntry f = pb.rec.flags.get(i);
            double sec = (f.time - pb.rec.start()) / 1000.0;
            List<String> lore = new ArrayList<String>();
            lore.add("{t}At {v}" + String.format(Locale.ROOT, "%.1fs", sec) + " {m}| {t}VL {v}" + Math.round(f.vl));
            lore.add("{t}Ping " + Style.ping(f.ping) + " {m}| {t}TPS " + Style.tps(f.tps));
            if (f.info != null && !f.info.isEmpty()) lore.add("{m}" + (f.info.length() > 40 ? f.info.substring(0, 40) + "..." : Text.sanitize(f.info)));
            lore.add("");
            lore.add("{m}\u00bb {a}Click to jump here");
            m.set(slots[i], dev.wasabi.gui.Menu.icon(org.bukkit.Material.PAPER, 0, "{a}" + f.check + " {m}" + f.category, lore), (p, t) -> {
                Playback cur = playing.get(p.getUniqueId());
                if (cur != pb) return;
                p.closeInventory();
                seek(pb, f.time - pb.rec.start() - 2000);
                pb.paused = false;
                notice(p, "{t}Jumped to {v}" + f.check);
                refreshControls(p, pb);
            });
        }
        m.open(staff);
    }
}
