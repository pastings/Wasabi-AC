package dev.wasabi.fingerprint;

import dev.wasabi.violation.FlagEntry;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Behaviour signature of a cheat setup: which techniques a player's flags show (rotation style, aura behaviour,
 * clicking, movement, packets), turned into a stable code. The same client with the same settings produces the
 * same techniques, so a code that turns up on several accounts points to a shared setup or an alt.
 * <p>
 * It deliberately does not name cheat clients: clients share modules and modes, so naming one from behaviour would
 * be a guess presented as fact. Pure Java (no Bukkit), tested offline.
 */
public final class Fingerprint {

    /** One technique: group (Rotation, Aura, ...) and a readable label. */
    public static final class Trait implements Comparable<Trait> {
        public final String group, label;

        Trait(String group, String label) {
            this.group = group;
            this.label = label;
        }

        String key() {
            return group + ":" + label;
        }

        @Override
        public int compareTo(Trait o) {
            return key().compareTo(o.key());
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Trait && ((Trait) o).key().equals(key());
        }

        @Override
        public int hashCode() {
            return key().hashCode();
        }
    }

    private static final Map<String, Trait> MAP = new HashMap<String, Trait>();

    private static void m(String checkType, String group, String label) {
        MAP.put(checkType.toLowerCase(java.util.Locale.ROOT), new Trait(group, label));
    }

    static {
        m("Aim:A", "Rotation", "sub-step smoothing");
        m("Aim:B", "Rotation", "fixed-speed turning");
        m("Aim:C", "Rotation", "2-D smoothing");
        m("Aim:D", "Rotation", "randomiser table");
        m("Aim:E", "Rotation", "rounded rotations");
        m("Aim:F", "Rotation", "aim lock");
        m("Aim:G", "Rotation", "snap lock");
        m("Aim:H", "Rotation", "wrapped yaw");
        m("Aim:I", "Rotation", "jitter rotations");
        m("Aim:J", "Rotation", "eased rotations");
        m("AimSmooth", "Rotation", "2-D smoothing");
        m("AimLock", "Rotation", "aim lock");
        m("AimAssist", "Rotation", "off-grid yaw");
        m("Rotation:A", "Rotation", "pitchless snaps");
        m("Rotation:B", "Rotation", "off-grid pitch");
        m("CombatModel:A", "Rotation", "learned-model match");
        m("KillAura:A", "Aura", "no swing");
        m("KillAura:B", "Aura", "post attacks");
        m("KillAura:C", "Aura", "keep-sprint");
        m("KillAura:D", "Aura", "snap-back");
        m("KillAura:E", "Aura", "fast target switch");
        m("KillAura:F", "Aura", "autoblock");
        m("KillAura:G", "Aura", "packet unblock");
        m("MultiAura", "Aura", "multi-target");
        m("AuraBot", "Aura", "hits bots");
        m("Hitbox", "Aura", "hitbox expand");
        m("ThroughWall", "Aura", "through walls");
        m("Reach", "Aura", "reach");
        m("Criticals:A", "Aura", "packet criticals");
        m("Criticals:B", "Aura", "mini-jump criticals");
        m("Velocity:A", "Aura", "velocity cancel");
        m("Velocity:B", "Aura", "vertical velocity");
        m("AutoClicker:A", "Clicking", "high CPS");
        m("AutoClicker:B", "Clicking", "randomised clicks");
        m("AutoClicker:C", "Clicking", "consistent clicks");
        m("Speed:A", "Movement", "speed");
        m("Speed:B", "Movement", "speed (omitted moves)");
        m("Speed:C", "Movement", "ceiling speed");
        m("Fly:A", "Movement", "flight");
        m("Fly:B", "Movement", "hover");
        m("Step:A", "Movement", "step");
        m("Step:B", "Movement", "ceiling step");
        m("NoSlow:A", "Movement", "packet no-slow");
        m("NoSlow:B", "Movement", "no-slow");
        m("Jesus:A", "Movement", "water walk");
        m("Jesus:B", "Movement", "water speed");
        m("GroundSpoof:A", "Movement", "ground spoof");
        m("GroundSpoof:B", "Movement", "no-ground");
        m("Sprint:A", "Movement", "omni-sprint");
        m("Sprint:B", "Movement", "sneak sprint");
        m("Sprint:C", "Movement", "hunger sprint");
        m("Sprint:D", "Movement", "sprint reset");
        m("Timer", "Movement", "timer");
        m("BadPackets:H", "Packets", "action order");
        m("PingSpoof:A", "Packets", "transaction order");
        m("PingSpoof:B", "Packets", "keep-alive spoof");
        m("PingSpoof:C", "Packets", "ping desync");
        m("PingSpoof:D", "Packets", "withheld transactions");
        m("Disabler:A", "Packets", "abilities disabler");
        m("Disabler:B", "Packets", "steer disabler");
        m("Disabler:C", "Packets", "spectate disabler");
        m("Disabler:D", "Packets", "transaction disabler");
        m("Disabler:E", "Packets", "placement disabler");
        m("Scaffold:A", "World", "scaffold ray");
        m("Scaffold:B", "World", "scaffold cursor");
        m("Scaffold:C", "World", "scaffold hit point");
        m("ChestStealer:A", "World", "chest stealer");
        m("ChestStealer:B", "World", "chest stealer rhythm");
    }

    private Fingerprint() {
    }

    /** The type letter of a flag ("[B] ..." -> 'B'), or 0. */
    static char typeOf(String info) {
        return info != null && info.length() >= 3 && info.charAt(0) == '[' && info.charAt(2) == ']' ? info.charAt(1) : 0;
    }

    /** Trait of one flag, or null when it says nothing about the setup. */
    public static Trait trait(FlagEntry f) {
        char t = typeOf(f.info);
        Trait tr = t != 0 ? MAP.get((f.check + ":" + t).toLowerCase(java.util.Locale.ROOT)) : null;
        if (tr == null) tr = MAP.get(f.check.toLowerCase(java.util.Locale.ROOT));
        return tr;
    }

    /** Traits seen at least {@code minFlags} times among non-experimental flags. */
    public static TreeSet<Trait> traits(Collection<FlagEntry> flags, int minFlags) {
        Map<Trait, Integer> c = new TreeMap<Trait, Integer>();
        for (FlagEntry f : flags) {
            if (f.experimental) continue;
            Trait t = trait(f);
            if (t != null) c.merge(t, 1, Integer::sum);
        }
        TreeSet<Trait> out = new TreeSet<Trait>();
        for (Map.Entry<Trait, Integer> e : c.entrySet()) if (e.getValue() >= minFlags) out.add(e.getKey());
        return out;
    }

    /** "WSB-" + 6 characters from the SHA-256 of the sorted trait keys; null for an empty set. */
    public static String code(Collection<Trait> traits) {
        if (traits.isEmpty()) return null;
        StringBuilder b = new StringBuilder();
        for (Trait t : new TreeSet<Trait>(traits)) b.append(t.key()).append('\n');
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(b.toString().getBytes(StandardCharsets.UTF_8));
            String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
            long v = 0;
            for (int i = 0; i < 6; i++) v = (v << 8) | (h[i] & 0xff);
            StringBuilder code = new StringBuilder("WSB-");
            for (int i = 0; i < 6; i++) {
                code.append(alphabet.charAt((int) (v % alphabet.length())));
                v /= alphabet.length();
            }
            return code.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    /** "Rotation: aim lock, 2-D smoothing · Aura: autoblock, keep-sprint". */
    public static String describe(Collection<Trait> traits) {
        Map<String, StringBuilder> g = new TreeMap<String, StringBuilder>();
        for (Trait t : traits) {
            StringBuilder sb = g.get(t.group);
            if (sb == null) g.put(t.group, sb = new StringBuilder());
            else sb.append(", ");
            sb.append(t.label);
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, StringBuilder> e : g.entrySet()) {
            if (out.length() > 0) out.append(" · ");
            out.append(e.getKey()).append(": ").append(e.getValue());
        }
        return out.toString();
    }

    /** Jaccard similarity of two trait sets (keys). */
    public static double similarity(Collection<String> a, Collection<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 0;
        TreeSet<String> union = new TreeSet<String>(a);
        union.addAll(b);
        int both = 0;
        for (String s : a) if (b.contains(s)) both++;
        return both / (double) union.size();
    }

    public static java.util.List<String> keys(Collection<Trait> traits) {
        java.util.List<String> l = new java.util.ArrayList<String>();
        for (Trait t : traits) l.add(t.key());
        return l;
    }
}
