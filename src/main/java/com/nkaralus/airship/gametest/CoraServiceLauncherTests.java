package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraServiceConfig;
import com.nkaralus.airship.cora.CoraServiceConfig.Service;
import com.nkaralus.airship.cora.CoraServiceLauncher;
import com.nkaralus.airship.cora.CoraServiceLauncher.State;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CoraServiceLauncher: skips services that already answer /health, spawns missing ones and waits for them, reports failures, and on shutdown
 * terminates only what it spawned. Fakes cover the decision logic; one test spawns and kills a real child process, one answers /health over real
 * HTTP, and the manifest parser reads a real temp file.
 */
@GameTestHolder(AirshipMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CoraServiceLauncherTests {
    private CoraServiceLauncherTests() {}

    // ------------------------------------------------------------------------------------------------ fakes

    private static final class FakeChild implements CoraServiceLauncher.Child {
        static final AtomicLong NEXT = new AtomicLong(40_000);
        final long pid = NEXT.incrementAndGet();
        boolean alive = true;
        int destroyed;

        @Override public long pid() { return pid; }
        @Override public boolean isAlive() { return alive; }
        @Override public void destroy() { destroyed++; alive = false; }
    }

    /** Ports in {@code healthy} answer at once; a spawned service answers after {@code bootPolls} checks, or dies when {@code dies} is set. */
    private static final class FakeOps implements CoraServiceLauncher.Ops {
        final Set<Integer> healthy = new HashSet<>();
        final Map<Integer, Integer> booting = new HashMap<>();
        final List<List<String>> spawns = new ArrayList<>();
        final List<FakeChild> children = new ArrayList<>();
        int bootPolls = 3;
        boolean dies;

        @Override
        public boolean healthy(int port) {
            if (healthy.contains(port)) {
                return true;
            }
            Integer left = booting.get(port);
            if (left == null) {
                return false;
            }
            if (left <= 0) {
                healthy.add(port);
                return true;
            }
            booting.put(port, left - 1);
            return false;
        }

        @Override
        public CoraServiceLauncher.Child spawn(List<String> argv, Path log) {
            spawns.add(argv);
            FakeChild child = new FakeChild();
            children.add(child);
            int port = Integer.parseInt(argv.get(argv.size() - 1));    // test argv ends with the port
            if (dies) {
                child.alive = false;
            } else {
                booting.put(port, bootPolls);
            }
            return child;
        }
    }

    private static Service svc(String name, int port) {
        return new Service(name, port, List.of("fake-" + name, String.valueOf(port)), Path.of("logs", "cora_" + name + ".log"), null);
    }

    private static List<Service> both() {
        return List.of(svc("brain", CoraServiceConfig.BRAIN_PORT), svc("voice", CoraServiceConfig.VOICE_PORT));
    }

    private static CoraServiceLauncher launcher(CoraServiceLauncher.Ops ops) {
        return new CoraServiceLauncher(ops, Duration.ofSeconds(5), Duration.ofMillis(1));
    }

    // ------------------------------------------------------------------------------------------------ decision logic

    @GameTest(template = "empty")
    public static void launcherSkipsServicesThatAreAlreadyHealthy(GameTestHelper helper) {
        FakeOps ops = new FakeOps();
        ops.healthy.add(CoraServiceConfig.BRAIN_PORT);
        ops.healthy.add(CoraServiceConfig.VOICE_PORT);
        CoraServiceLauncher l = launcher(ops);
        var out = l.ensureRunning(both());
        helper.assertTrue(ops.spawns.isEmpty(), "spawned " + ops.spawns.size() + " duplicate services next to healthy ones");
        helper.assertTrue(out.get("brain").state() == State.EXTERNAL && out.get("voice").state() == State.EXTERNAL, "outcomes " + out);
        helper.assertTrue(l.ensureRunning(both()).values().stream().allMatch(o -> o.state() == State.EXTERNAL) && ops.spawns.isEmpty(),
                "a second check launched something");
        helper.assertTrue(CoraServiceLauncher.statusLine(out).contains("Brain (:8082) & Voice (:8085) online"), CoraServiceLauncher.statusLine(out));
        l.shutdown();
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void launcherSpawnsMissingServicesAndWaitsForHealth(GameTestHelper helper) {
        FakeOps ops = new FakeOps();
        ops.healthy.add(CoraServiceConfig.VOICE_PORT);                // voice already up, brain missing
        CoraServiceLauncher l = launcher(ops);
        var out = l.ensureRunning(both());
        helper.assertTrue(ops.spawns.size() == 1 && ops.spawns.get(0).get(0).equals("fake-brain"), "spawns " + ops.spawns);
        helper.assertTrue(out.get("brain").state() == State.SPAWNED && out.get("brain").pid() == ops.children.get(0).pid(), "brain " + out.get("brain"));
        helper.assertTrue(out.get("voice").state() == State.EXTERNAL, "voice " + out.get("voice"));
        helper.assertTrue(l.spawnedChildren().size() == 1, "tracked children " + l.spawnedChildren().size());
        helper.assertTrue(l.ensureRunning(both()).get("brain").state() == State.EXTERNAL && ops.spawns.size() == 1, "the healthy spawned brain was launched again");
        l.shutdown();
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void launcherReportsDeadStartsAndMissingPiecesWithoutSpawning(GameTestHelper helper) {
        FakeOps ops = new FakeOps();
        ops.dies = true;
        Service unlaunchable = new Service("voice", CoraServiceConfig.VOICE_PORT, List.of(), Path.of("x.log"), "voice.stt is MISSING in the manifest");
        CoraServiceLauncher l = launcher(ops);
        var out = l.ensureRunning(List.of(svc("brain", CoraServiceConfig.BRAIN_PORT), unlaunchable));
        helper.assertTrue(out.get("brain").state() == State.FAILED && out.get("brain").detail().contains("exited"), "brain " + out.get("brain"));
        helper.assertTrue(out.get("voice").state() == State.MISSING && ops.spawns.size() == 1, "an unlaunchable service was spawned: " + ops.spawns);
        String line = CoraServiceLauncher.statusLine(out);
        helper.assertTrue(line.contains("Brain (:8082) offline") && line.contains("Voice (:8085) offline") && line.contains("MISSING"), line);
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void shutdownStopsOnlyTheChildrenTheLauncherSpawned(GameTestHelper helper) {
        FakeOps ops = new FakeOps();
        ops.healthy.add(CoraServiceConfig.BRAIN_PORT);                // an externally started brain
        CoraServiceLauncher l = launcher(ops);
        l.ensureRunning(both());
        helper.assertTrue(ops.children.size() == 1, "expected one spawned child (voice), got " + ops.children.size());
        FakeChild voice = ops.children.get(0);
        l.shutdown();
        helper.assertTrue(voice.destroyed == 1 && !voice.alive, "the spawned voice server was not stopped");
        helper.assertTrue(l.spawnedChildren().isEmpty(), "children still tracked after shutdown");
        l.shutdown();                                                // idempotent
        helper.assertTrue(voice.destroyed == 1, "a second shutdown destroyed again");
        helper.assertTrue(l.ensureRunning(List.of(svc("voice", 59_999))).get("voice").state() == State.FAILED && ops.children.size() == 1,
                "the launcher spawned after shutdown");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ real process, real HTTP, real manifest

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void realChildProcessIsLoggedAndKilledOnShutdown(GameTestHelper helper) {
        Path dir = tempDir();
        Path log = dir.resolve("logs").resolve("cora_fake.log");
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<String> argv = win ? List.of("ping", "-n", "60", "127.0.0.1") : List.of("sleep", "60");
        CoraServiceLauncher.Ops ops = new CoraServiceLauncher.Ops() {
            final CoraServiceLauncher.RealOps real = new CoraServiceLauncher.RealOps();
            @Override public boolean healthy(int port) { return false; }    // never healthy: the test only checks spawn + cleanup
            @Override public CoraServiceLauncher.Child spawn(List<String> a, Path l) throws IOException { return real.spawn(a, l); }
        };
        CoraServiceLauncher l = new CoraServiceLauncher(ops, Duration.ofMillis(300), Duration.ofMillis(50));
        var out = l.ensureRunning(List.of(new Service("fake", 59_998, argv, log, null)));
        helper.assertTrue(out.get("fake").state() == State.FAILED && out.get("fake").detail().contains("no /health"), "outcome " + out.get("fake"));
        long pid = out.get("fake").pid();
        helper.assertTrue(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "the real child is not running (PID " + pid + ")");
        helper.assertTrue(Files.exists(log), "the child's output log was not created at " + log);
        l.shutdown();
        helper.assertTrue(!ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "shutdown left the real child PID " + pid + " running");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void realHealthCheckSeesAListeningServiceAndSkipsIt(GameTestHelper helper) {
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/health", ex -> {
            byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            CoraServiceLauncher.RealOps real = new CoraServiceLauncher.RealOps();
            helper.assertTrue(real.healthy(port), "RealOps did not see /health 200 on :" + port);
            int[] spawns = {0};
            CoraServiceLauncher.Ops ops = new CoraServiceLauncher.Ops() {
                @Override public boolean healthy(int p) { return real.healthy(p); }
                @Override public CoraServiceLauncher.Child spawn(List<String> a, Path l) { spawns[0]++; throw new IllegalStateException("must not spawn"); }
            };
            var out = launcher(ops).ensureRunning(List.of(new Service("brain", port, List.of("x"), Path.of("x.log"), null)));
            helper.assertTrue(out.get("brain").state() == State.EXTERNAL && spawns[0] == 0, "a healthy real service was relaunched: " + out);
        } finally {
            server.stop(0);
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void manifestGivesTheBrainAndVoiceCommandLines(GameTestHelper helper) {
        Path dir = tempDir();
        try {
            Path exe = Files.createFile(dir.resolve("llama-server.exe"));
            Path gguf = Files.createFile(dir.resolve("Qwen_3_4b-Q6_K.gguf"));
            Path manifest = dir.resolve("forge_models.json");
            String json = "{\"llama_server\":{\"path\":" + q(exe) + "},\"workers\":{\"brain\":{\"port\":8082,\"gguf_path\":null},"
                    + "\"image\":{\"text_encoders\":[" + q(gguf) + "]}},\"voice\":{\"stt\":{\"status\":\"READY\"},\"tts\":{\"status\":\"READY\"}}}";
            Files.writeString(manifest, json);
            List<Service> s = CoraServiceConfig.load(manifest, Map.of(), dir.resolve("logs"));
            Service brain = s.get(0);
            Service voice = s.get(1);
            helper.assertTrue(brain.launchable() && brain.argv().get(0).equals(exe.toString()), "brain argv " + brain.argv() + " problem " + brain.problem());
            helper.assertTrue(brain.argv().containsAll(List.of("-m", gguf.toString(), "--port", "8082", "--alias", CoraServiceConfig.BRAIN_MODEL_NAME)), "brain argv " + brain.argv());
            helper.assertTrue(brain.log().getFileName().toString().equals("cora_brain.log") && voice.log().getFileName().toString().equals("cora_voice.log"), "log names");
            helper.assertTrue(voice.launchable() && voice.argv().containsAll(List.of("-m", "java_forge_mcp.vision.cora_voice_server")), "voice argv " + voice.argv());

            Files.writeString(manifest, json.replace("\"stt\":{\"status\":\"READY\"}", "\"stt\":{\"status\":\"MISSING\"}"));
            helper.assertTrue(!CoraServiceConfig.load(manifest, Map.of(), dir).get(1).launchable(), "voice launched with its STT model missing");
            List<Service> none = CoraServiceConfig.load(dir.resolve("absent.json"), Map.of(), dir);
            helper.assertTrue(!none.get(0).launchable() && none.get(0).problem().contains("cannot read"), "absent manifest: " + none.get(0));
            Path other = Files.createFile(dir.resolve("my-brain.gguf"));
            Service overridden = CoraServiceConfig.load(manifest, Map.of("CORA_BRAIN_GGUF", other.toString()), dir).get(0);
            helper.assertTrue(overridden.argv().contains(other.toString()), "CORA_BRAIN_GGUF was ignored: " + overridden.argv());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void theGameTestRunNeverAutostartsCorasServices(GameTestHelper helper) {
        helper.assertTrue(!CoraServiceLauncher.autostartEnabled(), "cora.services.autostart is not false in the GameTest run (build.gradle)");
        helper.assertTrue(CoraServiceLauncher.instance() == null, "the launcher was installed during the GameTest run");
        helper.succeed();
    }

    private static String q(Path p) {
        return "\"" + p.toString().replace("\\", "\\\\") + "\"";
    }

    private static Path tempDir() {
        try {
            Path d = Files.createTempDirectory("cora-launcher-test");
            d.toFile().deleteOnExit();
            return d;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
