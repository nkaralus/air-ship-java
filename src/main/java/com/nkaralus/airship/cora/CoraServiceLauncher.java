package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

import javax.annotation.Nullable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts Cora's brain ({@code :8082}) and CPU voice server ({@code :8085}) with Minecraft, and stops them with it.
 * <ul>
 *   <li>On mod setup a virtual thread health-checks both ports (game boot never waits). A service that already answers is EXTERNAL and is left
 *       alone, now and at shutdown. A missing one is spawned headless (Java starts Windows children with CREATE_NO_WINDOW), its output appended
 *       to {@code run/logs/cora_brain.log} / {@code cora_voice.log}, and polled until {@code /health} is 200.</li>
 *   <li>Players see one status line in chat when it settles (and on joining later).</li>
 *   <li>A JVM shutdown hook terminates only the processes this launcher spawned (and their children).</li>
 * </ul>
 * Off when {@code -Dcora.services.autostart=false} (the GameTest server run sets it). Processes and HTTP go through {@link Ops} so the logic is testable.
 */
public final class CoraServiceLauncher {
    /** How a service ended up. */
    public enum State { EXTERNAL, SPAWNED, FAILED, MISSING }

    public record Outcome(CoraServiceConfig.Service service, State state, @Nullable Long pid, String detail) {}

    /** A spawned child process. */
    public interface Child {
        long pid();

        boolean isAlive();

        /** Terminates the process and its descendants. */
        void destroy();
    }

    /** Health checks and process spawning (real by default, fakes in tests). */
    public interface Ops {
        boolean healthy(int port);

        Child spawn(List<String> argv, Path log) throws IOException;
    }

    private final Ops ops;
    private final Duration startTimeout;
    private final Duration pollInterval;
    private final List<Child> spawned = new CopyOnWriteArrayList<>();
    private final AtomicBoolean shutDown = new AtomicBoolean();
    /** Services spawned and not yet answering /health (the brain takes ~10 s to load its model). */
    private final java.util.Set<String> loading = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile Map<String, Outcome> last = Map.of();

    public CoraServiceLauncher(Ops ops, Duration startTimeout, Duration pollInterval) {
        this.ops = ops;
        this.startTimeout = startTimeout;
        this.pollInterval = pollInterval;
    }

    // ------------------------------------------------------------------------------------------------ the core (no Minecraft types)

    /** Health-checks each service and spawns the missing ones, waiting for /health. Blocking: call it from a virtual thread. */
    public Map<String, Outcome> ensureRunning(List<CoraServiceConfig.Service> services) {
        Map<String, Outcome> result = new LinkedHashMap<>();
        List<Map.Entry<CoraServiceConfig.Service, Child>> starting = new ArrayList<>();
        for (CoraServiceConfig.Service s : services) {
            if (ops.healthy(s.port())) {
                result.put(s.name(), new Outcome(s, State.EXTERNAL, null, "already running on :" + s.port()));
                continue;
            }
            if (!s.launchable()) {
                result.put(s.name(), new Outcome(s, State.MISSING, null, s.problem() == null ? "nothing to launch" : s.problem()));
                continue;
            }
            if (shutDown.get()) {
                result.put(s.name(), new Outcome(s, State.FAILED, null, "Minecraft is closing"));
                continue;
            }
            try {
                Child child = ops.spawn(s.argv(), s.log());
                spawned.add(child);
                loading.add(s.name());
                starting.add(Map.entry(s, child));
            } catch (IOException | RuntimeException e) {
                result.put(s.name(), new Outcome(s, State.FAILED, null, "could not start: " + e.getMessage()));
            }
        }
        long deadline = System.nanoTime() + startTimeout.toNanos();
        for (Map.Entry<CoraServiceConfig.Service, Child> e : starting) {   // both boot in parallel; wait for each in turn
            CoraServiceConfig.Service s = e.getKey();
            Child child = e.getValue();
            Outcome outcome = null;
            while (outcome == null) {
                if (ops.healthy(s.port())) {
                    outcome = new Outcome(s, State.SPAWNED, child.pid(), "started (PID " + child.pid() + ")");
                } else if (!child.isAlive()) {
                    outcome = new Outcome(s, State.FAILED, child.pid(), "exited during startup, see " + s.log());
                } else if (System.nanoTime() > deadline) {
                    outcome = new Outcome(s, State.FAILED, child.pid(), "no /health after " + startTimeout.toSeconds() + " s, see " + s.log());
                } else {
                    sleep(pollInterval);
                }
            }
            result.put(s.name(), outcome);
            loading.remove(s.name());
        }
        Map<String, Outcome> ordered = new LinkedHashMap<>();
        for (CoraServiceConfig.Service s : services) {
            ordered.put(s.name(), result.get(s.name()));
        }
        last = Map.copyOf(ordered);
        return ordered;
    }

    /** Terminates every child this launcher spawned (services it found running are untouched). Idempotent. */
    public void shutdown() {
        shutDown.set(true);
        for (Child child : spawned) {
            if (child.isAlive()) {
                child.destroy();
            }
        }
        spawned.clear();
    }

    /** True while a service this launcher spawned is still loading (spawned, no /health yet). */
    public boolean isStarting(String name) {
        return loading.contains(name);
    }

    public List<Child> spawnedChildren() {
        return List.copyOf(spawned);
    }

    public Map<String, Outcome> lastOutcomes() {
        return last;
    }

    /** The chat line for a finished check. */
    public static String statusLine(Map<String, Outcome> outcomes) {
        Outcome brain = outcomes.get("brain");
        Outcome voice = outcomes.get("voice");
        boolean brainUp = brain != null && (brain.state() == State.EXTERNAL || brain.state() == State.SPAWNED);
        boolean voiceUp = voice != null && (voice.state() == State.EXTERNAL || voice.state() == State.SPAWNED);
        if (brainUp && voiceUp) {
            return "[Cora] Brain (:8082) & Voice (:8085) online - /cora <msg> to talk, /cora voice to hear me";
        }
        StringBuilder sb = new StringBuilder("[Cora]");
        sb.append(brainUp ? " Brain (:8082) online." : " Brain (:8082) offline: " + (brain == null ? "not checked" : brain.detail()) + ".");
        sb.append(voiceUp ? " Voice (:8085) online." : " Voice (:8085) offline: " + (voice == null ? "not checked" : voice.detail()) + ".");
        return sb.toString();
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------------------------------------ real processes and HTTP

    /** Real ops: java.net.http health checks and ProcessBuilder children (Java passes CREATE_NO_WINDOW on Windows, so no console pops up). */
    public static final class RealOps implements Ops {
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();

        @Override
        public boolean healthy(int port) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).timeout(Duration.ofMillis(800)).GET().build();
                return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
            } catch (IOException e) {
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override
        public Child spawn(List<String> argv, Path log) throws IOException {
            Files.createDirectories(log.toAbsolutePath().getParent());
            ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File(System.getProperty("os.name", "").toLowerCase().contains("win") ? "NUL" : "/dev/null")));
            Process process = pb.start();
            return new ProcessChild(process);
        }
    }

    /** A {@link Child} backed by a real {@link Process}. */
    public record ProcessChild(Process process) implements Child {
        @Override
        public long pid() {
            return process.pid();
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public void destroy() {
            process.descendants().forEach(ProcessHandle::destroy);
            process.destroy();
            try {
                if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ Minecraft wiring

    private static volatile CoraServiceLauncher instance;
    private static volatile MinecraftServer server;

    @Nullable
    public static CoraServiceLauncher instance() {
        return instance;
    }

    public static boolean autostartEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty("cora.services.autostart", "true"));
    }

    /** Called once from mod setup. Returns immediately; the check and any spawning run on a virtual thread. */
    public static synchronized void install(Path gameDir) {
        if (instance != null || !autostartEnabled()) {
            return;
        }
        CoraServiceLauncher launcher = new CoraServiceLauncher(new RealOps(), Duration.ofSeconds(180), Duration.ofMillis(500));
        instance = launcher;
        Runtime.getRuntime().addShutdownHook(new Thread(launcher::shutdown, "cora-services-shutdown"));
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {
            server = e.getServer();
            if (!launcher.lastOutcomes().isEmpty()) {
                announce(statusLine(launcher.lastOutcomes()));
            }
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> server = null);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (!launcher.lastOutcomes().isEmpty()) {
                e.getEntity().sendSystemMessage(Component.literal(statusLine(launcher.lastOutcomes())));
            }
        });
        Path logDir = gameDir.resolve("logs");
        Thread.ofVirtual().name("cora-services").start(() -> {
            try {
                Map<String, String> env = System.getenv();
                List<CoraServiceConfig.Service> services = CoraServiceConfig.load(CoraServiceConfig.manifestPath(env), env, logDir);
                Map<String, Outcome> outcomes = launcher.ensureRunning(services);
                outcomes.values().forEach(o -> AirshipMod.LOGGER.info("Cora {} (:{}): {} - {}", o.service().name(), o.service().port(), o.state(), o.detail()));
                announce(statusLine(outcomes));
            } catch (RuntimeException e) {
                AirshipMod.LOGGER.warn("Cora service launcher failed", e);   // never into the game
            }
        });
    }

    private static void announce(String line) {
        MinecraftServer s = server;
        if (s != null) {
            s.execute(() -> s.getPlayerList().broadcastSystemMessage(Component.literal(line), false));
        }
    }

    /** For tests: completes when a check started with {@link #ensureRunning} on a virtual thread finishes. */
    public CompletableFuture<Map<String, Outcome>> ensureRunningAsync(List<CoraServiceConfig.Service> services) {
        CompletableFuture<Map<String, Outcome>> f = new CompletableFuture<>();
        Thread.ofVirtual().name("cora-services-check").start(() -> {
            try {
                f.complete(ensureRunning(services));
            } catch (RuntimeException e) {
                f.completeExceptionally(e);
            }
        });
        return f;
    }
}
