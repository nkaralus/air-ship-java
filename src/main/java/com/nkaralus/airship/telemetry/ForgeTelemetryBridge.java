package com.nkaralus.airship.telemetry;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

/**
 * Reference template (Minecraft Java 1.21.1, NeoForge 21.1.x, JDK 21): streams live tick time, vehicle physics telemetry and exceptions to Cora
 * (cora_daemon, POST http://127.0.0.1:8771/api/cora/context) and exposes the /cora command.
 *
 * Copy it into your mod and rename the package. Rules it follows (see docs/JAVA_MODDING_CODEX.md, domain java_gametest_and_telemetry):
 *  - SERVER SIDE ONLY: no net.minecraft.client.* import, so a dedicated server loads it safely.
 *  - DEV ONLY: disabled in a production install unless -Dforge.cora.force=true; -Dforge.cora.enabled=false turns it off anywhere.
 *  - NEVER BLOCKS THE TICK: the tick handler only reads numbers into a bounded buffer; a daemon thread does the HTTP call with short timeouts
 *    and backs off for 30 s after a failure. If Cora is not running the game does not notice.
 *  - PRIVACY: only tick time, vehicle pose / velocity / passenger COUNTS and exception summaries are sent, to localhost only. No player names, chat, IPs or paths.
 *  - Sent as the context `page` (live, in memory in the daemon for 15 minutes, never stored), so a stream does not fill Cora's permanent memory.
 *
 * Wire-up in your @Mod constructor:
 *     ForgeTelemetryBridge.install(AirshipMod.MOD_ID, AirshipEntity::activeShips);   // Supplier of your vehicle entities
 *     // optional: report a caught exception yourself
 *     try { ... } catch (Exception e) { ForgeTelemetryBridge.report(e); }
 */
public final class ForgeTelemetryBridge {
    private static final String DEFAULT_URL = "http://127.0.0.1:8771";
    private static final int FLUSH_EVERY_TICKS = 20;          // one POST per second at most
    private static final int MAX_SAMPLES = 100;               // bounded buffers: old data is dropped, memory never grows
    private static final int MAX_EXCEPTIONS = 20;
    private static final int MAX_PAGE_CHARS = 5500;           // cora_daemon keeps ~6000 characters of page text
    private static final long BACKOFF_MS = 30_000;

    private static ForgeTelemetryBridge instance;

    private final String modId;
    private final Supplier<? extends Collection<? extends Entity>> vehicles;
    private final String baseUrl = System.getProperty("forge.cora.url", DEFAULT_URL);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(daemon("forge-telemetry"));
    private final Object lock = new Object();
    private final Deque<Double> tickMillis = new ArrayDeque<>();
    private final Deque<String> exceptions = new ArrayDeque<>();
    private String vehicleLines = "";
    private long tickStartNanos;
    private int ticks;
    private volatile long pausedUntilMs;
    private volatile String lastStatus = "no data sent yet";

    private ForgeTelemetryBridge(String modId, Supplier<? extends Collection<? extends Entity>> vehicles) {
        this.modId = modId;
        this.vehicles = vehicles;
    }

    /** Installs the bridge (dev environments only, see the class comment) and chains the default uncaught-exception handler. */
    public static synchronized void install(String modId, Supplier<? extends Collection<? extends Entity>> vehicles) {
        boolean enabled = !"false".equalsIgnoreCase(System.getProperty("forge.cora.enabled", "true"))
                && (!FMLEnvironment.production || Boolean.getBoolean("forge.cora.force"));
        if (!enabled || instance != null || !isLocalhost(System.getProperty("forge.cora.url", DEFAULT_URL))) {
            return;
        }
        instance = new ForgeTelemetryBridge(modId, vehicles);
        NeoForge.EVENT_BUS.register(instance);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            report(error);
            if (previous != null) {
                previous.uncaughtException(thread, error);
            }
        });
    }

    /** Records an exception summary (class, message, top stack frames) for the next flush. Safe to call from any thread. */
    public static void report(Throwable error) {
        ForgeTelemetryBridge bridge = instance;
        if (bridge == null) {
            return;
        }
        StringWriter trace = new StringWriter();
        error.printStackTrace(new PrintWriter(trace));
        String[] lines = trace.toString().split("\\R");
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < Math.min(lines.length, 4); i++) {
            summary.append(lines[i].strip()).append(" | ");
        }
        synchronized (bridge.lock) {
            if (bridge.exceptions.size() >= MAX_EXCEPTIONS) {
                bridge.exceptions.removeFirst();
            }
            bridge.exceptions.addLast(summary.toString());
        }
    }

    // ------------------------------------------------------------------------------------------------ sampling (server thread, cheap)

    @SubscribeEvent
    public void onTickPre(ServerTickEvent.Pre event) {
        tickStartNanos = System.nanoTime();
    }

    @SubscribeEvent
    public void onTickPost(ServerTickEvent.Post event) {
        double ms = (System.nanoTime() - tickStartNanos) / 1_000_000.0;
        synchronized (lock) {
            if (tickMillis.size() >= MAX_SAMPLES) {
                tickMillis.removeFirst();
            }
            tickMillis.addLast(ms);
        }
        if (++ticks % FLUSH_EVERY_TICKS != 0 || System.currentTimeMillis() < pausedUntilMs) {
            return;
        }
        StringBuilder lines = new StringBuilder();
        int shown = 0;
        for (Entity vehicle : vehicles.get()) {                                         // numbers only: copy them now, never keep the entity
            if (vehicle.isRemoved() || shown++ >= 8) {
                continue;
            }
            Vec3 pos = vehicle.position();
            Vec3 vel = vehicle.getDeltaMovement();
            lines.append(String.format(Locale.ROOT, "vehicle %s pos=(%.2f,%.2f,%.2f) vel=(%.3f,%.3f,%.3f) speed=%.3f yaw=%.1f passengers=%d onGround=%b%n",
                    EntityType.getKey(vehicle.getType()), pos.x, pos.y, pos.z, vel.x, vel.y, vel.z, vel.length(),
                    vehicle.getYRot(), vehicle.getPassengers().size(), vehicle.onGround()));
        }
        String page = buildPage(event.getServer(), lines.toString());
        sender.execute(() -> post(page));                                               // the HTTP call happens on the daemon thread
    }

    private String buildPage(MinecraftServer server, String vehicleText) {
        double avg;
        double max;
        String errors;
        synchronized (lock) {
            avg = tickMillis.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            max = tickMillis.stream().mapToDouble(Double::doubleValue).max().orElse(0);
            errors = String.join("\n", exceptions);
            vehicleLines = vehicleText;
        }
        String text = String.format(Locale.ROOT, "mspt avg=%.2f max=%.2f (budget 50.0) players=%d%n%s%s",
                avg, max, server.getPlayerCount(), vehicleText, errors.isEmpty() ? "" : "exceptions:\n" + errors);
        return text.length() > MAX_PAGE_CHARS ? text.substring(0, MAX_PAGE_CHARS) : text;
    }

    // ------------------------------------------------------------------------------------------------ HTTP (daemon thread only)

    private void post(String text) {
        String body = "{\"app_name\":\"forge_java_telemetry\",\"page\":{\"title\":" + json(modId + " telemetry")
                + ",\"url\":\"mc://server\",\"headings\":[\"tick\",\"vehicles\",\"exceptions\"],\"text\":" + json(text) + "}}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/cora/context"))
                    .timeout(Duration.ofMillis(800))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            lastStatus = "HTTP " + response.statusCode() + " at " + System.currentTimeMillis();
            if (response.statusCode() >= 400) {
                pausedUntilMs = System.currentTimeMillis() + BACKOFF_MS;
            } else {
                synchronized (lock) {
                    exceptions.clear();                                                  // delivered
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {                                                          // Cora is offline: back off, never throw into the game
            pausedUntilMs = System.currentTimeMillis() + BACKOFF_MS;
            lastStatus = "Cora unreachable (" + e.getClass().getSimpleName() + "); retrying in 30 s";
        }
    }

    // ------------------------------------------------------------------------------------------------ /cora command

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("cora").requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> {
                    String status;
                    synchronized (lock) {
                        status = lastStatus + (vehicleLines.isEmpty() ? "" : "\n" + vehicleLines.strip());
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal("[cora] " + status), false);
                    return 1;
                }))
                .then(Commands.literal("note").then(Commands.argument("text", StringArgumentType.greedyString()).executes(ctx -> {
                    String note = StringArgumentType.getString(ctx, "text");
                    sender.execute(() -> postNote(note));
                    ctx.getSource().sendSuccess(() -> Component.literal("[cora] note queued"), false);
                    return 1;
                }))));
    }

    /** A permanent note (cora_remember) for decisions an operator wants Cora to keep; unlike the telemetry page this IS stored. */
    private void postNote(String note) {
        String body = "{\"app_name\":\"forge_java_telemetry\",\"category\":\"note\",\"text\":" + json(modId + ": " + note) + "}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/cora/context")).timeout(Duration.ofMillis(800))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            lastStatus = "note HTTP " + http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            lastStatus = "note failed (" + e.getClass().getSimpleName() + ")";
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static boolean isLocalhost(String url) {
        try {
            String host = URI.create(url).getHost();
            return "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
