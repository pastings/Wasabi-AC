package dev.wasabi.prediction;

import dev.wasabi.ml.CombatFeatures;
import dev.wasabi.ml.FightSimulator;
import dev.wasabi.ml.GradientBoosting;
import dev.wasabi.ml.ModelTrainer;
import dev.wasabi.ml.network.Json;
import dev.wasabi.ml.network.NetworkProtocol;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.UUID;

/**
 * The Wasabi network end to end: protocol validation, signatures, and a real collector receiving uploads over HTTP
 * from honest servers and one poisoning server, training, screening, publishing a signed model that verifies.
 */
public class NetworkTest {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failures++;
    }

    interface Io {
        void run() throws Exception;
    }

    private static boolean throwsIo(Io r) {
        try {
            r.run();
            return false;
        } catch (IOException e) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Protocol");
        byte[] secretA = new byte[32], secretB = new byte[32];
        secretB[0] = 1;
        UUID u = UUID.randomUUID();
        String pa = NetworkProtocol.pseudonym(secretA, u);
        check(pa.matches("[0-9a-f]{16}") && pa.equals(NetworkProtocol.pseudonym(secretA, u)), "pseudonyms are stable per server");
        check(!pa.equals(NetworkProtocol.pseudonym(secretB, u)) && !pa.contains(u.toString().substring(0, 8)), "another server's secret gives an unrelated pseudonym");

        NetworkProtocol.Upload up = upload("0123456789abcdef0123456789abcdef", FightSimulator.generate(1, 1, 3, 40, 5), secretA, false);
        String json = NetworkProtocol.encode(up);
        NetworkProtocol.Upload back = NetworkProtocol.decode(json);
        check(back.samples.size() == up.samples.size() && Math.abs(back.samples.get(0).x[3] - up.samples.get(0).x[3]) <= Math.abs(up.samples.get(0).x[3]) * 1e-3 + 1e-9,
                "uploads round-trip (" + up.samples.size() + " windows)");
        check(!json.contains(u.toString()) && !json.toLowerCase().contains("name") && !json.contains("uuid"), "an upload holds no UUID or name field");
        check(throwsIo(() -> NetworkProtocol.decode(json.replace("\"l\":0,\"src\":\"legit-permission\"", "\"l\":0,\"src\":\"auto-ban\""))),
                "a legit label from a ban source is refused");
        check(throwsIo(() -> NetworkProtocol.decode(json.replace(NetworkProtocol.schema(), "0000000000000000"))), "another feature schema is refused");
        check(throwsIo(() -> NetworkProtocol.decode(json.replaceFirst("\"x\":\\[[^,]*,", "\"x\":[\"NaN\","))), "non-numeric feature values are refused");
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 100; i++) deep.append('[');
        check(throwsIo(() -> Json.parse(deep.toString())), "deeply nested JSON is refused");
        byte[] bomb = NetworkProtocol.gzip(new String(new char[20 * 1024 * 1024]).replace('\0', ' '));
        check(bomb.length < NetworkProtocol.MAX_COMPRESSED && throwsIo(() -> NetworkProtocol.gunzip(bomb, NetworkProtocol.MAX_UNCOMPRESSED)),
                "a gzip bomb stops at the uncompressed limit (" + bomb.length / 1024 + " KB compressed)");
        check("\"\\u003c/script\\u003e\"".equals(Json.quote("</script>")), "JSON strings escape HTML");

        System.out.println("Signed models");
        List<ModelTrainer.Sample> small = FightSimulator.generate(3, 3, 8, 40, 9);
        GradientBoosting.Params p = new GradientBoosting.Params();
        p.trees = 20;
        GradientBoosting m = ModelTrainer.fit(small, p);
        m.meta.put("schema", NetworkProtocol.schema());
        GradientBoosting copy = GradientBoosting.fromText(m.toText());
        double diff = 0;
        for (ModelTrainer.Sample s : small) diff = Math.max(diff, Math.abs(copy.predict(s.features) - m.predict(s.features)));
        check(diff < 1e-12, "a model survives text form exactly");
        KeyPair kp = NetworkProtocol.generateKeys(), other = NetworkProtocol.generateKeys();
        String signed = NetworkProtocol.signModel(m.toText(), kp.getPrivate());
        check(NetworkProtocol.verifyModel(signed, kp.getPublic()).equals(m.toText()), "a signed model verifies with its key");
        check(throwsIo(() -> NetworkProtocol.verifyModel(signed, other.getPublic())), "another key's signature is refused");
        String tampered = signed.replace("\nrate " + 0.1 + "\n", "\nrate 0.2\n");
        check(!tampered.equals(signed) && throwsIo(() -> NetworkProtocol.verifyModel(tampered, kp.getPublic())), "a changed model is refused");
        check(throwsIo(() -> GradientBoosting.fromText("wasabi-gbdt 1\nfeatures 1\nbase 0\nrate 1\ngain 0\ntrees 1\ntree 2\n0 0.5 0 1 0\n-1 0 -1 -1 1\n")),
                "a model with a looping tree is refused (evaluation could never end)");
        check(throwsIo(() -> GradientBoosting.fromText("wasabi-gbdt 1\nfeatures 1\nbase 0\nrate 1\ngain 0\ntrees 999999999\n")), "absurd model sizes are refused");

        System.out.println("Collector end to end");
        File dir = Files.createTempDirectory("wasabi-collector").toFile();
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        Files.write(new File(dir, "collector.properties").toPath(), ("bind=127.0.0.1\nport=" + port + "\nmin-servers=3\nmin-players=10\n"
                + "train-hours=1000\nmax-legit-flag-rate=0.05\n").getBytes(StandardCharsets.UTF_8));
        PrintKeys keys = new PrintKeys(dir);
        dev.wasabi.collector.Collector.main(new String[]{"serve", dir.getPath()});
        String base = "http://127.0.0.1:" + port;
        check(get(base + "/v1/model") == null, "no model before the first training");
        int sent = 0;
        for (int sv = 0; sv < 4; sv++) {
            byte[] secret = new byte[32];
            secret[1] = (byte) sv;
            List<ModelTrainer.Sample> data = FightSimulator.generate(4, 6, 20, 40, 1000 + sv);
            NetworkProtocol.Upload x = upload(String.format("%032x", 1000 + sv), data, secret, false);
            check(post(base + "/v1/upload", NetworkProtocol.gzip(NetworkProtocol.encode(x))) == 200, "server " + sv + " uploads " + x.samples.size() + " windows");
            sent += x.samples.size();
        }
        NetworkProtocol.Upload poison = upload(String.format("%032x", 666), FightSimulator.generate(4, 6, 20, 40, 66), new byte[32], true);
        check(post(base + "/v1/upload", NetworkProtocol.gzip(NetworkProtocol.encode(poison))) == 200, "a poisoning server uploads flipped labels");
        check(post(base + "/v1/upload", "{\"v\":1}".getBytes(StandardCharsets.UTF_8)) == 400, "a malformed upload is answered 400");

        dev.wasabi.collector.Collector.main(new String[]{"train", dir.getPath()});
        String report = new String(Files.readAllBytes(new File(dir, "report.md").toPath()), StandardCharsets.UTF_8);
        check(report.contains("`" + String.format("%032x", 666).substring(0, 8) + "`") && report.contains("screened out: its labels disagree"),
                "the poisoning server is screened out");
        check(report.contains("**Published.**"), "the model is published");
        String body = get(base + "/v1/model?schema=" + NetworkProtocol.schema());
        check(body != null, "the signed model is served");
        GradientBoosting net = GradientBoosting.fromText(NetworkProtocol.verifyModel(body, keys.publicKey));
        check(net.featureCount() == CombatFeatures.SIZE && net.meta.containsKey("evidence-h") && "4".equals(net.meta.get("servers")),
                "the downloaded model verifies and carries its rule (" + net.meta.get("servers") + " servers, players " + net.meta.get("players") + ")");
        check(get(base + "/v1/model?schema=0000000000000000") == null, "other Wasabi versions get no model");
        String stats = get(base + "/v1/stats");
        check(stats != null && stats.contains("\"published\":true"), "stats are public");
        check(!report.contains(String.format("%032x", 1000)), "the report shows only short server ids");

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1); // the collector's HTTP threads would keep the JVM alive
    }

    /** Builds an upload: cheating windows as auto-ban, legit as legit-permission (or flipped, for poisoning). */
    static NetworkProtocol.Upload upload(String install, List<ModelTrainer.Sample> data, byte[] secret, boolean flip) {
        NetworkProtocol.Upload u = new NetworkProtocol.Upload();
        u.install = install;
        u.plugin = "test";
        u.schema = NetworkProtocol.schema();
        u.windowTicks = 40;
        int seq = 0;
        for (ModelTrainer.Sample s : data) {
            int label = flip ? 1 - s.label : s.label;
            UUID id = UUID.nameUUIDFromBytes(s.player.getBytes(StandardCharsets.UTF_8));
            u.samples.add(new NetworkProtocol.Sample(NetworkProtocol.pseudonym(secret, id), label, label == 1 ? "auto-ban" : "legit-permission", seq++, s.features));
        }
        return u;
    }

    static int post(String url, byte[] body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        if (body.length > 1 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) c.setRequestProperty("Content-Encoding", "gzip");
        try (OutputStream o = c.getOutputStream()) {
            o.write(body);
        }
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }

    static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (c.getResponseCode() != 200) {
            c.disconnect();
            return null;
        }
        try (InputStream in = c.getInputStream()) {
            return new String(NetworkProtocol.readLimited(in, 64 * 1024 * 1024), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /** Runs keygen and reads the public key it wrote. */
    static final class PrintKeys {
        final PublicKey publicKey;

        PrintKeys(File dir) throws Exception {
            dev.wasabi.collector.Collector.main(new String[]{"keygen", dir.getPath()});
            publicKey = NetworkProtocol.publicKey(new String(Files.readAllBytes(new File(dir, "keys/public.key").toPath()), StandardCharsets.US_ASCII));
        }
    }
}
