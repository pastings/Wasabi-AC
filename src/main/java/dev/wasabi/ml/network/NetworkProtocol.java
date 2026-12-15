package dev.wasabi.ml.network;

import dev.wasabi.ml.CombatFeatures;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The Wasabi network protocol, shared by the plugin (uploading anonymous labelled fight windows, downloading the
 * network model) and the collector (validating uploads, training and signing the model).
 * <p>
 * What an upload holds, and nothing else: a random install id, the plugin version, the feature schema, and per
 * window a <b>pseudonym</b> (HMAC-SHA256 of the player UUID with a secret that never leaves the server, so the
 * collector can group a player's windows but cannot tell who they are or link them across servers), the label
 * (0 legit / 1 cheating), where the label came from, the window's order number and its feature values (numbers
 * describing rotation, aim and clicking). No names, UUIDs, IP addresses, chat, coordinates, world names or times.
 * <p>
 * Models are signed with ECDSA P-256 (SHA256withECDSA, built into every Java 8 runtime); the plugin only loads a
 * network model whose signature matches the configured public key.
 */
public final class NetworkProtocol {

    public static final int VERSION = 1;
    public static final int MAX_SAMPLES = 5000;
    /** Largest accepted upload, compressed and uncompressed (a gzip bomb stops at the second limit). */
    public static final int MAX_COMPRESSED = 2 * 1024 * 1024, MAX_UNCOMPRESSED = 16 * 1024 * 1024;
    public static final List<String> SOURCES = Arrays.asList("auto-ban", "staff-ban", "staff-label", "legit-permission");

    /** One labelled fight window. */
    public static final class Sample {
        public final String player, source;
        public final int label, seq;
        public final double[] x;

        public Sample(String player, int label, String source, int seq, double[] x) {
            this.player = player;
            this.label = label;
            this.source = source;
            this.seq = seq;
            this.x = x;
        }
    }

    /** One upload. */
    public static final class Upload {
        public String install, plugin, schema;
        public int windowTicks;
        public final List<Sample> samples = new ArrayList<Sample>();
    }

    private NetworkProtocol() {
    }

    /** Identifies the feature set: uploads and models of another feature set are refused. */
    public static String schema() {
        StringBuilder b = new StringBuilder("v").append(VERSION);
        for (String n : CombatFeatures.NAMES) b.append(',').append(n);
        return sha256Hex(b.toString()).substring(0, 16);
    }

    public static String sha256Hex(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte x : h) out.append(String.format("%02x", x & 0xff));
            return out.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    /** HMAC-SHA256(secret, uuid), first 16 hex characters. */
    public static String pseudonym(byte[] secret, UUID uuid) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
            byte[] h = mac.doFinal(uuid.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 8; i++) out.append(String.format("%02x", h[i] & 0xff));
            return out.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is part of every Java runtime", e);
        }
    }

    public static String encode(Upload u) {
        StringBuilder b = new StringBuilder(256 + u.samples.size() * 400);
        b.append("{\"v\":").append(VERSION).append(",\"schema\":").append(Json.quote(u.schema)).append(",\"features\":")
                .append(CombatFeatures.SIZE).append(",\"install\":").append(Json.quote(u.install)).append(",\"plugin\":")
                .append(Json.quote(u.plugin)).append(",\"windowTicks\":").append(u.windowTicks).append(",\"samples\":[");
        for (int i = 0; i < u.samples.size(); i++) {
            Sample s = u.samples.get(i);
            if (i > 0) b.append(',');
            b.append("{\"p\":").append(Json.quote(s.player)).append(",\"l\":").append(s.label).append(",\"src\":")
                    .append(Json.quote(s.source)).append(",\"s\":").append(s.seq).append(",\"x\":[");
            for (int j = 0; j < s.x.length; j++) {
                if (j > 0) b.append(',');
                b.append(String.format(Locale.ROOT, "%.4g", s.x[j]));
            }
            b.append("]}");
        }
        return b.append("]}").toString();
    }

    /** Parses and validates an upload; anything unexpected is an IOException with a reason for the sender. */
    public static Upload decode(String json) throws IOException {
        Object root = Json.parse(json);
        if (!(root instanceof Map)) throw new IOException("not an object");
        Map<?, ?> m = (Map<?, ?>) root;
        if (num(m, "v") != VERSION) throw new IOException("unsupported protocol version");
        Upload u = new Upload();
        u.schema = str(m, "schema", 32);
        if (!schema().equals(u.schema) || num(m, "features") != CombatFeatures.SIZE) throw new IOException("feature schema differs from this collector's");
        u.install = str(m, "install", 64);
        if (!u.install.matches("[0-9a-f]{32}")) throw new IOException("bad install id");
        u.plugin = str(m, "plugin", 32);
        u.windowTicks = (int) num(m, "windowTicks");
        if (u.windowTicks < 20 || u.windowTicks > 200) throw new IOException("bad window size");
        Object list = m.get("samples");
        if (!(list instanceof List)) throw new IOException("no samples");
        List<?> l = (List<?>) list;
        if (l.size() > MAX_SAMPLES) throw new IOException("too many samples (max " + MAX_SAMPLES + ")");
        for (Object o : l) {
            if (!(o instanceof Map)) throw new IOException("bad sample");
            Map<?, ?> s = (Map<?, ?>) o;
            String p = str(s, "p", 16);
            if (!p.matches("[0-9a-f]{16}")) throw new IOException("bad pseudonym");
            int label = (int) num(s, "l");
            if (label != 0 && label != 1) throw new IOException("bad label");
            String src = str(s, "src", 32);
            if (!SOURCES.contains(src)) throw new IOException("unknown label source");
            if (label == 0 && !(src.equals("staff-label") || src.equals("legit-permission"))) throw new IOException("label and source disagree");
            int seq = (int) num(s, "s");
            Object xs = s.get("x");
            if (!(xs instanceof List) || ((List<?>) xs).size() != CombatFeatures.SIZE) throw new IOException("bad feature vector");
            double[] x = new double[CombatFeatures.SIZE];
            for (int j = 0; j < x.length; j++) {
                Object v = ((List<?>) xs).get(j);
                if (!(v instanceof Double)) throw new IOException("bad feature value");
                double d = (Double) v;
                if (Double.isNaN(d) || Double.isInfinite(d) || Math.abs(d) > 1.0E6) throw new IOException("feature value out of range");
                x[j] = d;
            }
            u.samples.add(new Sample(p, label, src, seq, x));
        }
        return u;
    }

    private static double num(Map<?, ?> m, String k) throws IOException {
        Object v = m.get(k);
        if (!(v instanceof Double)) throw new IOException("missing number '" + k + "'");
        return (Double) v;
    }

    private static String str(Map<?, ?> m, String k, int max) throws IOException {
        Object v = m.get(k);
        if (!(v instanceof String) || ((String) v).length() > max) throw new IOException("missing or long text '" + k + "'");
        return (String) v;
    }

    public static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) {
            g.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return bo.toByteArray();
    }

    public static String gunzip(byte[] data, int maxBytes) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return new String(readLimited(in, maxBytes), StandardCharsets.UTF_8);
        }
    }

    /** Reads a stream fully, refusing more than {@code max} bytes. */
    public static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new IOException("more than " + max + " bytes");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    public static KeyPair generateKeys() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    public static String encodeKey(java.security.Key k) {
        return Base64.getEncoder().encodeToString(k.getEncoded());
    }

    public static PublicKey publicKey(String base64) throws GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
    }

    public static PrivateKey privateKey(String base64) throws GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
    }

    /** "wasabi-signed 1\nsignature &lt;base64&gt;\n" followed by the model text. */
    public static String signModel(String modelText, PrivateKey key) throws GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        s.update(modelText.getBytes(StandardCharsets.UTF_8));
        return "wasabi-signed 1\nsignature " + Base64.getEncoder().encodeToString(s.sign()) + "\n" + modelText;
    }

    /** The model text of a signed model, or an IOException when it is not signed by {@code key}. */
    public static String verifyModel(String signed, PublicKey key) throws IOException {
        if (!signed.startsWith("wasabi-signed 1\nsignature ")) throw new IOException("not a signed Wasabi model");
        int a = "wasabi-signed 1\nsignature ".length(), nl = signed.indexOf('\n', a);
        if (nl < 0) throw new IOException("truncated signed model");
        String text = signed.substring(nl + 1);
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);
            s.update(text.getBytes(StandardCharsets.UTF_8));
            if (!s.verify(Base64.getDecoder().decode(signed.substring(a, nl)))) throw new IOException("signature does not match the network key");
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("signature could not be checked: " + e.getMessage(), e);
        }
        return text;
    }
}
