package dev.wasabi.evidence;

import dev.wasabi.violation.FlagEntry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Builds an Evidence File: one self-contained HTML page (no external scripts, fonts or images) with an animated 3D
 * replay of a recorded fight, the suspect's aim ray against the opponents' hitboxes, aim-error / CPS / reach graphs,
 * the flag timeline and a SHA-256 of the embedded data so a copy can be checked against the server's index.
 * <p>
 * Pure Java, no Bukkit: everything it needs is passed in, so it is tested offline.
 */
public final class EvidenceExporter {

    /** One recorded player. Samples: {time, x, y, z, yaw, pitch, actions, ground, target entity id}. */
    public static final class ActorData {
        public final String name;
        public final int entityId;
        public final List<double[]> samples;

        public ActorData(String name, int entityId, List<double[]> samples) {
            this.name = name;
            this.entityId = entityId;
            this.samples = samples;
        }
    }

    /** Result: the page and the hash of its data block. */
    public static final class Page {
        public final String html;
        public final String sha256;

        Page(String html, String sha256) {
            this.html = html;
            this.sha256 = sha256;
        }
    }

    public static final int SWING = 1, ATTACK = 8;
    private static final double EYE = 1.62, HALF_WIDTH = 0.3, HEIGHT = 1.8;

    private EvidenceExporter() {
    }

    /**
     * @param caseId    short id shown on the page
     * @param reason    why the file was made (ban reason, "manual export", ...)
     * @param actors    actor 0 is the suspect
     * @param flags     the suspect's flags during the recording, oldest first
     * @param extra     extra summary lines (label -> value), e.g. model score, client fingerprint
     * @param anonymize replace every player name by "Suspect" / "Player 1..n"
     */
    public static Page export(String caseId, String reason, long created, List<ActorData> actors, List<FlagEntry> flags,
                              Map<String, String> extra, boolean anonymize) throws IOException {
        String data = json(caseId, reason, created, actors, flags, extra, anonymize);
        String hash = sha256(data);
        String template = template();
        // placeholders first, data last, so text inside the data can never be mistaken for a placeholder
        String html = template.replace("__WASABI_HASH__", hash).replace("__WASABI_TITLE__", esc(caseId))
                .replace("/*__WASABI_DATA__*/null", data.replace("</", "<\\/"));
        return new Page(html, hash);
    }

    /** SHA-256 of the data block embedded in a page, or null when the page has none. */
    public static String embeddedHash(String html) {
        int a = html.indexOf("const DATA = ");
        int b = a < 0 ? -1 : html.indexOf(";\n/*__END_DATA__*/", a);
        if (a < 0 || b < 0) return null;
        return sha256(html.substring(a + "const DATA = ".length(), b).replace("<\\/", "</"));
    }

    static String json(String caseId, String reason, long created, List<ActorData> actors, List<FlagEntry> flags,
                       Map<String, String> extra, boolean anonymize) {
        ActorData suspect = actors.get(0);
        long t0 = (long) suspect.samples.get(0)[0];
        StringBuilder j = new StringBuilder(64 * 1024);
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT);
        df.setTimeZone(TimeZone.getTimeZone("UTC"));
        j.append("{\"case\":").append(str(caseId)).append(",\"reason\":").append(str(reason))
                .append(",\"created\":").append(str(df.format(new Date(created))))
                .append(",\"start\":").append(str(df.format(new Date(t0))));
        j.append(",\"extra\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : (extra == null ? new LinkedHashMap<String, String>() : extra).entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append(str(e.getKey())).append(':').append(str(e.getValue()));
        }
        j.append("},\"actors\":[");
        for (int a = 0; a < actors.size(); a++) {
            ActorData ad = actors.get(a);
            if (a > 0) j.append(',');
            String name = anonymize ? (a == 0 ? "Suspect" : "Player " + a) : ad.name;
            j.append("{\"name\":").append(str(name)).append(",\"id\":").append(ad.entityId).append(",\"s\":[");
            for (int i = 0; i < ad.samples.size(); i++) {
                double[] s = ad.samples.get(i);
                if (i > 0) j.append(',');
                j.append('[').append((long) s[0] - t0).append(',').append(r3(s[1])).append(',').append(r3(s[2])).append(',')
                        .append(r3(s[3])).append(',').append(r2(s[4])).append(',').append(r2(s[5])).append(',')
                        .append((int) s[6]).append(',').append((int) s[8]).append(']');
            }
            j.append("]}");
        }
        j.append("],\"flags\":[");
        for (int i = 0; i < flags.size(); i++) {
            FlagEntry f = flags.get(i);
            if (i > 0) j.append(',');
            String info = anonymize ? anonymizeText(f.info, actors) : f.info;
            j.append("{\"t\":").append(f.time - t0).append(",\"check\":").append(str(f.check)).append(",\"category\":")
                    .append(str(f.category)).append(",\"vl\":").append(r2(f.vl)).append(",\"info\":").append(str(info))
                    .append(",\"ping\":").append(f.ping).append('}');
        }
        j.append("],");
        series(j, actors, t0);
        j.append('}');
        return j.toString();
    }

    private static String anonymizeText(String s, List<ActorData> actors) {
        if (s == null) return "";
        for (int a = 0; a < actors.size(); a++) {
            String n = actors.get(a).name;
            if (n != null && n.length() >= 3) s = s.replace(n, a == 0 ? "Suspect" : "Player " + a);
        }
        return s;
    }

    /** Aim error to the engaged opponent, CPS over the last second, reach of every hit. */
    static void series(StringBuilder j, List<ActorData> actors, long t0) {
        List<double[]> s = actors.get(0).samples;
        StringBuilder aim = new StringBuilder(), cps = new StringBuilder(), reach = new StringBuilder();
        int[] cursor = new int[actors.size()];
        List<Long> swings = new ArrayList<Long>();
        int swingHead = 0;
        double maxReach = 0, aimSum = 0;
        int aimN = 0, hits = 0;
        for (int i = 0; i < s.size(); i++) {
            double[] p = s.get(i);
            long t = (long) p[0];
            if ((((int) p[6]) & SWING) != 0) swings.add(t);
            while (swingHead < swings.size() && swings.get(swingHead) < t - 1000) swingHead++;
            if (i % 2 == 0) cps.append(cps.length() > 0 ? "," : "").append('[').append(t - t0).append(',').append(swings.size() - swingHead).append(']');
            // engaged opponent: the one attacked now, else the nearest within 6 blocks
            int target = (int) p[8];
            double best = Double.MAX_VALUE;
            double[] tp = null;
            for (int a = 1; a < actors.size(); a++) {
                double[] o = at(actors.get(a).samples, t, cursor, a);
                if (o == null) continue;
                double d = dist(p[1], p[2], p[3], o[1], o[2], o[3]);
                if (actors.get(a).entityId == target) {
                    tp = o;
                    best = -1;
                    break;
                }
                if (d < best && d < 6) {
                    best = d;
                    tp = o;
                }
            }
            if (tp == null) continue;
            double ex = p[1], ey = p[2] + EYE, ez = p[3];
            double err = angle(p[4], p[5], tp[1] - ex, tp[2] + HEIGHT / 2 - ey, tp[3] - ez);
            if (i % 2 == 0) aim.append(aim.length() > 0 ? "," : "").append('[').append(t - t0).append(',').append(r2(err)).append(']');
            aimSum += err;
            aimN++;
            if ((((int) p[6]) & ATTACK) != 0) {
                double rd = boxDistance(ex, ey, ez, tp[1], tp[2], tp[3]);
                maxReach = Math.max(maxReach, rd);
                hits++;
                reach.append(reach.length() > 0 ? "," : "").append('[').append(t - t0).append(',').append(r3(rd)).append(']');
            }
        }
        j.append("\"series\":{\"aim\":[").append(aim).append("],\"cps\":[").append(cps).append("],\"reach\":[").append(reach)
                .append("]},\"stats\":{\"hits\":").append(hits).append(",\"maxReach\":").append(r3(maxReach))
                .append(",\"meanAim\":").append(aimN > 0 ? r2(aimSum / aimN) : "null").append('}');
    }

    /** Position of an actor at time t (nearest earlier sample, interpolated), cursor advanced monotonically. */
    static double[] at(List<double[]> s, long t, int[] cursor, int a) {
        if (s.isEmpty() || t < s.get(0)[0] - 100 || t > s.get(s.size() - 1)[0] + 100) return null;
        int i = cursor[a];
        while (i < s.size() - 1 && s.get(i + 1)[0] <= t) i++;
        cursor[a] = i;
        double[] p = s.get(i);
        if (i + 1 < s.size()) {
            double[] q = s.get(i + 1);
            double span = q[0] - p[0];
            if (span > 0 && t > p[0]) {
                double k = Math.min(1, (t - p[0]) / span);
                return new double[]{t, p[1] + (q[1] - p[1]) * k, p[2] + (q[2] - p[2]) * k, p[3] + (q[3] - p[3]) * k};
            }
        }
        return p;
    }

    /** Angle in degrees between the look direction and a vector. */
    static double angle(double yaw, double pitch, double dx, double dy, double dz) {
        double ry = Math.toRadians(yaw), rp = Math.toRadians(pitch);
        double lx = -Math.sin(ry) * Math.cos(rp), ly = -Math.sin(rp), lz = Math.cos(ry) * Math.cos(rp);
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-6) return 0;
        double c = (lx * dx + ly * dy + lz * dz) / len;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }

    /** Distance from the eyes to a player's hitbox (0.6 x 1.8, grown by 0.1 like the server's reach check). */
    static double boxDistance(double ex, double ey, double ez, double x, double y, double z) {
        double hw = HALF_WIDTH + 0.1;
        double cx = clamp(ex, x - hw, x + hw), cy = clamp(ey, y - 0.1, y + HEIGHT + 0.1), cz = clamp(ez, z - hw, z + hw);
        return dist(ex, ey, ez, cx, cy, cz);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static double dist(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static String r2(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "0" : String.valueOf(Math.round(v * 100) / 100.0);
    }

    private static String r3(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "0" : String.valueOf(Math.round(v * 1000) / 1000.0);
    }

    /** JSON string literal; also escapes characters that could close the script block or break HTML. */
    static String str(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '<': b.append("\\u003c"); break;
                case '>': b.append("\\u003e"); break;
                case '&': b.append("\\u0026"); break;
                case '§': i++; break; // drop Minecraft colour codes
                default:
                    if (c < 0x20 || c == ' ' || c == ' ') b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static String sha256(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : h) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    private static volatile String cachedTemplate;

    static String template() throws IOException {
        String t = cachedTemplate;
        if (t != null) return t;
        try (InputStream in = EvidenceExporter.class.getResourceAsStream("/evidence.html")) {
            if (in == null) throw new IOException("evidence.html is missing from the plugin jar");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            t = new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
        cachedTemplate = t;
        return t;
    }
}
