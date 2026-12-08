package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nkaralus.airship.AirshipMod;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Cora's live remote eyes and hands: a tiny HTTP server on {@code 127.0.0.1:8086} (loopback only, never reachable from the network) so Claude Code and
 * Antigravity can look through Cora, make her act, capture a building, and take a screenshot from her point of view while the game runs.
 * <ul>
 *   <li>{@code GET /cora/look}: where she is, her form, what she holds, what the player looks at, the nearest airship and the blocks around her.</li>
 *   <li>{@code POST /cora/act} {@code {"tool": "...", "args": {...}}}: any {@link CoraAgentLoop#ALLOWED_TOOLS} tool, run exactly as the loop runs it.</li>
 *   <li>{@code POST /cora/scan_structure}: a box ({@code pos1}/{@code pos2}, or {@code radius} around Cora) to a replayable script and a structure file ({@link CoraScripts}).</li>
 *   <li>{@code POST /cora/screenshot}: moves Cora to a viewpoint and has the game client save {@code run/cora_captures/<label>.png} through her camera.</li>
 * </ul>
 * Every world read or write happens on the server thread ({@code server.execute}). Requests must name 127.0.0.1 / localhost as their Host (no DNS rebinding)
 * and POSTs must be {@code application/json} (no cross-site form posts). Off with {@code -Dcora.remote.autostart=false}.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class CoraRemoteBridge {
    public static final int PORT = 8086;
    private static final Gson GSON = new com.google.gson.GsonBuilder().serializeNulls().create();      // a null crosshair or airship is an answer, not a missing key
    private static final int MAX_BODY = 1 << 20;
    private static final int SCREENSHOT_SETTLE_FRAMES = 12;

    /** Takes the screenshot on the client: {@code (entityId, label, directory)} -> the PNG. Set by the client; null on a dedicated server. */
    public interface ScreenshotHandler {
        CompletableFuture<Path> capture(int cameraEntityId, String label, Path directory, int settleFrames);
    }

    private static volatile ScreenshotHandler screenshotHandler;
    private static HttpServer http;
    private static MinecraftServer boundServer;
    private static Path capturesDirOverride;
    private static volatile ServerPlayer subjectOverride;

    private CoraRemoteBridge() {}

    public static void setScreenshotHandler(@Nullable ScreenshotHandler handler) {
        screenshotHandler = handler;
    }

    /** For tests: where screenshots go. */
    public static void setCapturesDirForTest(@Nullable Path dir) {
        capturesDirOverride = dir;
    }

    static Path capturesDir() {
        return capturesDirOverride != null ? capturesDirOverride : net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve("cora_captures");
    }

    // ------------------------------------------------------------------------------------------------ lifecycle

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        if (!"false".equals(System.getProperty("cora.remote.autostart"))) {
            try {
                int port = start(event.getServer(), PORT);
                AirshipMod.LOGGER.info("Cora remote bridge listening on 127.0.0.1:{}", port);
            } catch (IOException e) {
                AirshipMod.LOGGER.warn("Cora remote bridge could not bind 127.0.0.1:{} ({})", PORT, e.getMessage());
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        stop();
    }

    /** Binds the loopback address only. {@code port} 0 picks a free port (tests). Returns the port. */
    public static synchronized int start(MinecraftServer server, int port) throws IOException {
        stop();
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 0);
        s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        s.createContext("/cora/look", ex -> handle(ex, server, "GET", body -> onServer(server, () -> look(server, body))));
        s.createContext("/cora/act", ex -> handle(ex, server, "POST", body -> act(server, body)));
        s.createContext("/cora/scan_structure", ex -> handle(ex, server, "POST", body -> onServer(server, () -> scan(server, body))));
        s.createContext("/cora/screenshot", ex -> handle(ex, server, "POST", body -> screenshot(server, body)));
        s.start();
        http = s;
        boundServer = server;
        return s.getAddress().getPort();
    }

    public static synchronized void stop() {
        if (http != null) {
            http.stop(0);
            http = null;
            boundServer = null;
        }
    }

    public static synchronized boolean isRunning() {
        return http != null;
    }

    // ------------------------------------------------------------------------------------------------ HTTP plumbing

    private interface Route {
        CompletableFuture<JsonObject> run(JsonObject body);
    }

    private static boolean loopbackHost(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host == null) {
            return false;
        }
        String h = host.contains(":") ? host.substring(0, host.lastIndexOf(':')) : host;
        return h.equals("127.0.0.1") || h.equalsIgnoreCase("localhost");
    }

    private static void handle(HttpExchange ex, MinecraftServer server, String method, Route route) throws IOException {
        try (ex) {
            if (!loopbackHost(ex) || !ex.getRemoteAddress().getAddress().isLoopbackAddress()) {
                send(ex, 403, error("this bridge only answers 127.0.0.1"));
                return;
            }
            if (!ex.getRequestMethod().equals(method)) {
                send(ex, 405, error("use " + method));
                return;
            }
            JsonObject body = new JsonObject();
            if (method.equals("POST")) {
                String type = ex.getRequestHeaders().getFirst("Content-Type");
                if (type == null || !type.toLowerCase().startsWith("application/json")) {
                    send(ex, 415, error("send Content-Type: application/json"));
                    return;
                }
                try (InputStream in = ex.getRequestBody()) {
                    byte[] raw = in.readNBytes(MAX_BODY + 1);
                    if (raw.length > MAX_BODY) {
                        send(ex, 413, error("body too large"));
                        return;
                    }
                    JsonElement parsed = raw.length == 0 ? new JsonObject() : JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
                    if (!parsed.isJsonObject()) {
                        send(ex, 400, error("the body must be a JSON object"));
                        return;
                    }
                    body = parsed.getAsJsonObject();
                } catch (RuntimeException e) {
                    send(ex, 400, error("the body is not valid JSON"));
                    return;
                }
            }
            JsonObject answer;
            try {
                answer = route.run(body).get(30, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                answer = error("the game did not answer in 30 s");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                answer = error("interrupted");
            } catch (java.util.concurrent.ExecutionException e) {
                answer = error(String.valueOf(e.getCause()));
            }
            send(ex, answer.has("ok") && !answer.get("ok").getAsBoolean() ? 422 : 200, answer);
        }
    }

    private static void send(HttpExchange ex, int status, JsonObject json) throws IOException {
        byte[] bytes = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }

    static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message);
        return o;
    }

    /** Runs {@code work} on the server thread; any exception becomes an error answer. */
    private static CompletableFuture<JsonObject> onServer(MinecraftServer server, Supplier<JsonObject> work) {
        CompletableFuture<JsonObject> f = new CompletableFuture<>();
        server.execute(() -> {
            try {
                f.complete(work.get());
            } catch (RuntimeException e) {
                AirshipMod.LOGGER.warn("Cora remote request failed", e);
                f.complete(error(e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        });
        return f;
    }

    // ------------------------------------------------------------------------------------------------ who and where

    /** For tests: the player Cora works for (a GameTest's mock player is not in the player list). */
    public static void setSubjectForTest(@Nullable ServerPlayer player) {
        subjectOverride = player;
    }

    public static synchronized InetSocketAddress localAddress() {
        return http == null ? null : http.getAddress();
    }

    @Nullable
    private static ServerPlayer subject(MinecraftServer server, JsonObject body) {
        if (subjectOverride != null) {
            return subjectOverride;
        }
        String name = body.has("player") ? body.get("player").getAsString() : "";
        if (!name.isEmpty()) {
            return server.getPlayerList().getPlayerByName(name);
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        return players.isEmpty() ? null : players.get(0);
    }

    /** Cora's body: the drone, else the docked hologram, else null. */
    @Nullable
    private static Entity coraBody(ServerLevel level, ServerPlayer player) {
        CoraBotEntity drone = CoraCompanions.findDrone(level, player);
        return drone != null ? drone : CoraCompanions.findHologram(level, player);
    }

    private static JsonArray vec(double x, double y, double z) {
        JsonArray a = new JsonArray();
        a.add(Math.round(x * 100.0) / 100.0);
        a.add(Math.round(y * 100.0) / 100.0);
        a.add(Math.round(z * 100.0) / 100.0);
        return a;
    }

    private static JsonArray ints(BlockPos p) {
        JsonArray a = new JsonArray();
        a.add(p.getX());
        a.add(p.getY());
        a.add(p.getZ());
        return a;
    }

    // ------------------------------------------------------------------------------------------------ GET /cora/look

    /** Server thread. */
    public static JsonObject look(MinecraftServer server, JsonObject body) {
        ServerPlayer player = subject(server, body);
        if (player == null) {
            return error("no player is in the world");
        }
        ServerLevel level = player.serverLevel();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("dimension", level.dimension().location().toString());
        JsonObject p = new JsonObject();
        p.addProperty("name", player.getGameProfile().getName());
        p.add("pos", vec(player.getX(), player.getY(), player.getZ()));
        p.addProperty("yaw", Math.round(player.getYRot() * 10.0) / 10.0);
        p.addProperty("pitch", Math.round(player.getXRot() * 10.0) / 10.0);
        out.add("player", p);

        Entity body_ = coraBody(level, player);
        JsonObject cora = new JsonObject();
        cora.addProperty("form", body_ instanceof CoraBotEntity ? "DRONE" : body_ instanceof CoraHologramEntity ? "HOLOGRAM" : "ASLEEP");
        BlockPos center = player.blockPosition();
        if (body_ != null) {
            cora.add("pos", vec(body_.getX(), body_.getY(), body_.getZ()));
            cora.addProperty("yaw", Math.round(body_.getYRot() * 10.0) / 10.0);
            cora.addProperty("pitch", Math.round(body_.getXRot() * 10.0) / 10.0);
            cora.addProperty("held_item", BuiltInRegistries.ITEM.getKey(((net.minecraft.world.entity.LivingEntity) body_).getMainHandItem().getItem()).toString());
            if (body_ instanceof CoraBotEntity bot) {
                cora.addProperty("on_errand", bot.isOnErrand());
            }
            center = body_.blockPosition();
        }
        out.add("cora", cora);
        out.add("crosshair", GSON.toJsonTree(CoraPerceptionScanner.crosshairTarget(player, player.pick(8.0, 0.0f, false))));
        var ship = CoraPerceptionScanner.airshipTelemetry(player);
        out.add("airship", ship == null ? null : GSON.toJsonTree(ship));

        int r = Math.max(1, Math.min(6, body.has("radius") ? body.get("radius").getAsInt() : 3));
        List<BlockPos> near = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-r, -r, -r), center.offset(r, r, r))) {
            if (level.hasChunkAt(pos) && !level.getBlockState(pos).isAir()) {
                near.add(pos.immutable());
            }
        }
        BlockPos c = center;
        near.sort(java.util.Comparator.comparingDouble(pos -> pos.distSqr(c)));
        JsonArray blocks = new JsonArray();
        for (BlockPos pos : near.subList(0, Math.min(150, near.size()))) {
            JsonObject b = new JsonObject();
            b.add("pos", ints(pos));
            b.addProperty("block", PlayerInteractionMemory.stateString(level.getBlockState(pos)));
            blocks.add(b);
        }
        out.add("blocks", blocks);
        out.addProperty("blocks_total", near.size());
        return out;
    }

    // ------------------------------------------------------------------------------------------------ POST /cora/act

    /** Runs a tool exactly as the agent loop does and answers {@code {ok, tool, result}}; RAG tools answer when Mule does. */
    public static CompletableFuture<JsonObject> act(MinecraftServer server, JsonObject body) {
        CompletableFuture<JsonObject> done = new CompletableFuture<>();
        server.execute(() -> {
            try {
                ServerPlayer player = subject(server, body);
                String tool = body.has("tool") ? CoraAgentLoop.normalizeTool(body.get("tool").getAsString()) : "";
                if (tool.isEmpty() || !CoraAgentLoop.ALLOWED_TOOLS.contains(tool) || tool.equals("NONE") || tool.equals("DONE")) {
                    done.complete(error("unknown tool \"" + tool + "\"; one of " + CoraAgentLoop.CANONICAL_TOOLS));
                    return;
                }
                if (player == null) {
                    done.complete(error("no player is in the world"));
                    return;
                }
                CoraAgentLoop.ToolFrame frame = new CoraAgentLoop.ToolFrame();
                frame.tool = tool;
                frame.args = body.has("args") && body.get("args").isJsonObject() ? CoraAgentLoop.trimKeys(body.getAsJsonObject("args")) : new JsonObject();
                ServerLevel level = player.serverLevel();
                CoraBotEntity bot = CoraCompanions.findDrone(level, player);
                CompletableFuture<String> result = CoraWorldExecutor.recording(new CoraWorldExecutor.UndoLog(),
                        () -> CoraAgentLoop.executeToolAsync(frame, level, player, bot, CoraMuleBridge.context(), new CoraWorldExecutor.Budget()));
                CompletableFuture<String> settled = result;
                if (tool.equals("MOVE_TO") && bot != null && bot.getGoal() != null && body.has("wait") && body.get("wait").getAsBoolean() && result.isDone()
                        && result.join().startsWith("Flying to")) {
                    settled = CoraStepHarness.awaitArrival(server, bot, bot.position().distanceTo(bot.getGoal()), "Moved to " + result.join().substring("Flying to ".length()));
                }
                settled.whenComplete((text, err) -> server.execute(() -> {
                    String r = err != null ? "Blocked: " + err.getClass().getSimpleName() : text;
                    boolean ok = !CoraStepHarness.failed(r);
                    CoraSessions.action(tool, frame.args.toString(), ok ? "VERIFIED" : "FAILED", "remote: " + r);
                    JsonObject o = new JsonObject();
                    o.addProperty("ok", ok);
                    o.addProperty("tool", tool);
                    o.addProperty("result", r);
                    done.complete(o);
                }));
            } catch (RuntimeException e) {
                AirshipMod.LOGGER.warn("Cora remote act failed", e);
                done.complete(error(e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        });
        return done;
    }

    // ------------------------------------------------------------------------------------------------ POST /cora/scan_structure

    @Nullable
    private static BlockPos posOf(JsonObject body, String key) {
        if (!body.has(key) || !body.get(key).isJsonArray() || body.getAsJsonArray(key).size() < 3) {
            return null;
        }
        JsonArray a = body.getAsJsonArray(key);
        return new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
    }

    /** Server thread. {@code {name, pos1, pos2}} or {@code {name, radius}} around Cora (else the player). */
    public static JsonObject scan(MinecraftServer server, JsonObject body) {
        ServerPlayer player = subject(server, body);
        if (player == null) {
            return error("no player is in the world");
        }
        String name = body.has("name") ? body.get("name").getAsString() : "building";
        BlockPos a = posOf(body, "pos1");
        BlockPos b = posOf(body, "pos2");
        if (a == null || b == null) {
            Entity cora = coraBody(player.serverLevel(), player);
            BlockPos center = cora != null ? cora.blockPosition() : player.blockPosition();
            int r = Math.max(1, Math.min(48, body.has("radius") ? body.get("radius").getAsInt() : 12));
            a = center.offset(-r, -r, -r);
            b = center.offset(r, r, r);
        }
        try {
            CoraScripts.Scan scan = CoraScripts.scan(player.serverLevel(), name, a, b);
            JsonObject o = new JsonObject();
            o.addProperty("ok", scan.blocks() > 0);
            o.addProperty("name", scan.name());
            o.addProperty("blocks", scan.blocks());
            o.add("min", ints(scan.min()));
            o.add("max", ints(scan.max()));
            o.add("palette", GSON.toJsonTree(scan.palette()));
            o.addProperty("script", scan.script().toString());
            o.addProperty("structure", scan.structure() == null ? null : scan.structure().toString());
            if (scan.blocks() == 0) {
                o.addProperty("error", "there are no blocks in that box");
            }
            return o;
        } catch (IllegalArgumentException | IOException e) {
            return error(e.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ POST /cora/screenshot

    /**
     * {@code {label, target?, offset?, pos?}}: {@code target} is {@code cora} (default: where she is), {@code crosshair}, {@code player} or {@code pos} [x, y, z];
     * with an {@code offset} [dx, dy, dz] a drone flies to target + offset and looks at the target. The client then renders through her camera and saves
     * {@code run/cora_captures/<label>.png}.
     */
    public static CompletableFuture<JsonObject> screenshot(MinecraftServer server, JsonObject body) {
        ScreenshotHandler handler = screenshotHandler;
        if (handler == null) {
            return CompletableFuture.completedFuture(error("no game window is attached (screenshots need runClient, not a dedicated server)"));
        }
        CompletableFuture<JsonObject> prepared = onServer(server, () -> {
            ServerPlayer player = subject(server, body);
            if (player == null) {
                return error("no player is in the world");
            }
            ServerLevel level = player.serverLevel();
            Entity cora = coraBody(level, player);
            if (cora == null) {
                return error("Cora is not awake: use /cora spawn first");
            }
            String target = body.has("target") ? body.get("target").getAsString().toLowerCase() : "cora";
            Vec3 focus = switch (target) {
                case "crosshair" -> Vec3.atCenterOf(CoraWorldExecutor.crosshairTarget(player, 24.0));
                case "player" -> player.getEyePosition();
                case "pos" -> {
                    BlockPos p = posOf(body, "pos");
                    yield p == null ? null : Vec3.atCenterOf(p);
                }
                default -> cora.getEyePosition();
            };
            if (focus == null) {
                return error("target \"pos\" needs pos [x, y, z]");
            }
            JsonObject o = new JsonObject();
            o.addProperty("ok", true);
            if (body.has("offset") && body.get("offset").isJsonArray() && body.getAsJsonArray("offset").size() >= 3 && cora instanceof CoraBotEntity drone) {
                JsonArray off = body.getAsJsonArray("offset");
                Vec3 at = focus.add(off.get(0).getAsDouble(), off.get(1).getAsDouble(), off.get(2).getAsDouble());
                double dx = focus.x - at.x;
                double dy = focus.y - at.y;
                double dz = focus.z - at.z;
                float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)));
                float pitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
                drone.setPos(at.x, at.y, at.z);
                drone.setYRot(yaw);
                drone.setXRot(pitch);
                drone.setYHeadRot(yaw);
                drone.flyTo(at, 200);
                o.add("camera", vec(at.x, at.y, at.z));
                o.addProperty("yaw", Math.round(yaw * 10.0) / 10.0);
                o.addProperty("pitch", Math.round(pitch * 10.0) / 10.0);
            } else {
                o.add("camera", vec(cora.getEyePosition().x, cora.getEyePosition().y, cora.getEyePosition().z));
            }
            o.addProperty("camera_entity", cora.getId());
            return o;
        });
        String label = ScreenLabel.clean(body.has("label") ? body.get("label").getAsString() : "inspect");
        return prepared.thenCompose(o -> {
            if (!o.get("ok").getAsBoolean()) {
                return CompletableFuture.completedFuture(o);
            }
            return handler.capture(o.get("camera_entity").getAsInt(), label, capturesDir(), SCREENSHOT_SETTLE_FRAMES).handle((path, err) -> {
                if (err != null || path == null) {
                    return error("the screenshot failed: " + (err == null ? "no file" : String.valueOf(err.getCause() != null ? err.getCause() : err)));
                }
                o.remove("camera_entity");
                o.addProperty("path", path.toString());
                o.addProperty("label", label);
                return o;
            });
        });
    }

    /** A file-name-safe label. */
    static final class ScreenLabel {
        static String clean(String raw) {
            String s = raw.trim().replaceAll("[^A-Za-z0-9_-]", "_");
            return s.isEmpty() ? "inspect" : s.length() > 64 ? s.substring(0, 64) : s;
        }
    }
}
