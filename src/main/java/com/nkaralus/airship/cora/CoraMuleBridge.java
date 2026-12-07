package com.nkaralus.airship.cora;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.nkaralus.airship.telemetry.ForgeTelemetryBridge;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The one {@code /cora} command tree, registered once from {@link #onRegisterCommands}:
 * <ul>
 *   <li>{@code /cora <msg>}: ask the Qwen 3B slot brain on {@code :8082} (mule-protocol JSON slot frame); the reply text is shown and its mood applied.</li>
 *   <li>{@code /cora idea <thought>}: keep a thought in Cora's section of Mule ({@code :8765/api/cora/mind}, channel {@code thought}).</li>
 *   <li>{@code /cora voice}: toggles spoken replies for you; each reply is then also posted to Cora's context feed ({@code :8771}, category
 *       {@code voice_reply}) for the CPU voice bridge (faster-whisper + piper) on the host.</li>
 *   <li>{@code /cora spawn}: wake your Cora as a drone beside you (or call her back).</li>
 *   <li>{@code /cora dock} / {@code /cora follow}: snap the drone into the nearest Forge Holo Emitter as a hologram / fold it back into the drone.</li>
 *   <li>{@code /cora status} / {@code /cora note <text>} (operators only): the dev telemetry bridge.</li>
 * </ul>
 * Every call is localhost-only and asynchronous (virtual threads): nothing blocks the server tick, and an offline service is reported, never thrown.
 * Only the typed text is sent: no player names, UUIDs or coordinates.
 */
public final class CoraMuleBridge {
    public static final String BRAIN_URL = System.getProperty("forge.cora.brain", "http://127.0.0.1:8082/v1/chat/completions");
    /** Cora's own section of Mule (table cora_entries), never the engineering notes written through /api/write. */
    public static final String CORA_MIND_URL = System.getProperty("forge.cora.rag", "http://127.0.0.1:8765") + "/api/cora/mind";
    public static final String VOICE_FEED_URL = System.getProperty("forge.cora.url", "http://127.0.0.1:8771") + "/api/cora/context";

    private static final ExecutorService VT_EXEC = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .executor(VT_EXEC)
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    /** The last mood the brain chose (each player's own Cora also takes it when the reply arrives, see {@link #showMood}). */
    private static final CoraStateMachine COMPANION = new CoraStateMachine();
    /** Players who asked for spoken replies. */
    private static final Set<UUID> VOICE_ON = ConcurrentHashMap.newKeySet();

    /** A parsed slot reply: what Cora says and the mood she says it in. */
    public record Reply(String text, String mood) {}

    private CoraMuleBridge() {}

    public static CoraStateMachine companion() {
        return COMPANION;
    }

    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("cora")
                .then(Commands.literal("spawn").executes(ctx -> companionCommand(ctx.getSource(), CoraCompanions::summon)))
                .then(Commands.literal("dock").executes(ctx -> companionCommand(ctx.getSource(), CoraCompanions::dock)))
                .then(Commands.literal("follow").executes(ctx -> companionCommand(ctx.getSource(), CoraCompanions::follow)))
                .then(Commands.literal("voice").executes(ctx -> {
                    boolean on = toggleVoice(voiceKey(ctx.getSource()));
                    ctx.getSource().sendSuccess(() -> Component.literal(on
                            ? "[Cora] Voice on: my replies go to the voice bridge as well as chat."
                            : "[Cora] Voice off: chat only."), false);
                    return on ? 1 : 0;
                }))
                .then(Commands.literal("idea").then(Commands.argument("thought", StringArgumentType.greedyString()).executes(ctx -> {
                    String thought = StringArgumentType.getString(ctx, "thought");
                    CommandSourceStack src = ctx.getSource();
                    COMPANION.onEvent("cora_chat");
                    saveIdea(thought).thenAccept(ok -> src.getServer().execute(() -> src.sendSuccess(() -> Component.literal(ok
                            ? "[Cora] Idea kept in my section of Mule RAG."
                            : "[Cora] Mule RAG is offline: the idea was NOT saved."), false)));
                    return 1;
                })))
                .then(Commands.literal("status").requires(source -> source.hasPermission(2)).executes(ctx -> {
                    String status = ForgeTelemetryBridge.statusText();
                    ctx.getSource().sendSuccess(() -> Component.literal("[cora] " + status), false);
                    return 1;
                }))
                .then(Commands.literal("note").requires(source -> source.hasPermission(2))
                    .then(Commands.argument("text", StringArgumentType.greedyString()).executes(ctx -> {
                        boolean queued = ForgeTelemetryBridge.queueNote(StringArgumentType.getString(ctx, "text"));
                        ctx.getSource().sendSuccess(() -> Component.literal(queued ? "[cora] note queued" : "[cora] telemetry bridge is off: note not sent"), false);
                        return queued ? 1 : 0;
                    })))
                .then(Commands.argument("msg", StringArgumentType.greedyString()).executes(ctx -> {
                    String msg = StringArgumentType.getString(ctx, "msg");
                    CommandSourceStack src = ctx.getSource();
                    boolean speak = VOICE_ON.contains(voiceKey(src));
                    COMPANION.onEvent("cora_chat");
                    askCora(src.getServer(), msg, reply -> {
                        src.sendSuccess(() -> Component.literal("[Cora] " + reply.text()), false);
                        if (src.getEntity() instanceof Player player) {
                            showMood(player, reply.mood());            // her visor / hologram takes the reply's mood
                        }
                        if (speak) {
                            postVoice(reply);
                        }
                    });
                    return 1;
                }))
        );
    }

    // ------------------------------------------------------------------------------------------------ her body

    private static int companionCommand(CommandSourceStack src, java.util.function.Function<Player, CoraCompanions.Result> action) {
        if (!(src.getEntity() instanceof Player player)) {
            src.sendFailure(Component.literal("[Cora] Only a player can do that: I follow a person, not a console."));
            return 0;
        }
        CoraCompanions.Result result = action.apply(player);
        if (result.ok()) {
            src.sendSuccess(() -> Component.literal("[Cora] " + result.message()), false);
        } else {
            src.sendFailure(Component.literal("[Cora] " + result.message()));
        }
        return result.ok() ? 1 : 0;
    }

    private static void showMood(Player player, String mood) {
        CoraStateMachine.Mood m;
        try {
            m = CoraStateMachine.Mood.valueOf(mood);
        } catch (IllegalArgumentException e) {
            return;
        }
        CoraBotEntity drone = CoraCompanions.findDrone(player.level(), player);
        if (drone != null) {
            drone.getState().setMood(m, 80);
        }
        CoraHologramEntity holo = CoraCompanions.findHologram(player.level(), player);
        if (holo != null) {
            holo.getState().setMood(m, 80);
        }
    }

    // ------------------------------------------------------------------------------------------------ voice

    /** The console and command blocks share one key; players use their own. */
    private static UUID voiceKey(CommandSourceStack source) {
        Entity entity = source.getEntity();
        return entity != null ? entity.getUUID() : new UUID(0L, 0L);
    }

    /** Flips spoken replies for one player; returns the new state. */
    public static boolean toggleVoice(UUID player) {
        if (VOICE_ON.remove(player)) {
            return false;
        }
        VOICE_ON.add(player);
        return true;
    }

    private static void postVoice(Reply reply) {
        JsonObject body = new JsonObject();
        body.addProperty("app_name", "forge_java_cora");
        body.addProperty("category", "voice_reply");
        body.addProperty("mood", reply.mood());
        body.addProperty("text", reply.text());
        post(VOICE_FEED_URL, body.toString(), Duration.ofSeconds(2));
    }

    // ------------------------------------------------------------------------------------------------ ideas

    /** The body {@code /cora idea} posts: Mule's cora-mind contract {channel, body, source, importance}. */
    public static String ideaPayload(String thought) {
        JsonObject body = new JsonObject();
        body.addProperty("channel", "thought");
        body.addProperty("body", thought);
        body.addProperty("source", "air-ship-java");
        body.addProperty("importance", 1.0);
        return body.toString();
    }

    /** Saves a thought to Cora's section of Mule, apart from the engineering notes. */
    public static CompletableFuture<Boolean> saveIdea(String thought) {
        return post(CORA_MIND_URL, ideaPayload(thought), Duration.ofSeconds(5));
    }

    // ------------------------------------------------------------------------------------------------ the slot brain

    public static CompletableFuture<Void> askCora(MinecraftServer server, String userMsg, Consumer<Reply> onReply) {
        JsonObject body = new JsonObject();
        body.addProperty("model", "qwen2.5-3b-instruct");
        body.addProperty("temperature", 0.1);
        JsonArray messages = new JsonArray();
        JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", "You are Cora, the airship companion. Return ONLY compact JSON {mood,form,reply,action_op,idea_tag,payload}.");
        messages.add(system);
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", userMsg);
        messages.add(user);
        body.add("messages", messages);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(BRAIN_URL))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenAccept(resp -> {
                    Reply reply = resp.statusCode() / 100 == 2
                            ? parseReply(resp.body())
                            : new Reply("my brain answered HTTP " + resp.statusCode() + ".", "ALERT_WARNING");
                    server.execute(() -> onReply.accept(reply));
                })
                .exceptionally(ex -> {
                    server.execute(() -> onReply.accept(new Reply("my brain on :8082 is offline right now.", "ALERT_WARNING")));
                    return null;
                });
    }

    /**
     * Reads an OpenAI-style chat completion and the slot frame inside it. Falls back to the plain content when the model answered with prose
     * instead of JSON, so the player always sees readable text rather than a raw HTTP body.
     */
    public static Reply parseReply(String httpBody) {
        String content;
        try {
            JsonObject root = JsonParser.parseString(httpBody).getAsJsonObject();
            content = root.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
        } catch (RuntimeException e) {
            return new Reply("I could not read my brain's answer.", "ALERT_WARNING");
        }
        String trimmed = content.strip();
        try {
            JsonElement parsed = JsonParser.parseString(trimmed);
            if (parsed.isJsonObject()) {
                JsonObject slot = parsed.getAsJsonObject();
                String text = slot.has("reply") && slot.get("reply").isJsonPrimitive() ? slot.get("reply").getAsString() : trimmed;
                String mood = slot.has("mood") && slot.get("mood").isJsonPrimitive() ? slot.get("mood").getAsString().toUpperCase(Locale.ROOT) : "CURIOUS";
                applyMood(mood);
                return new Reply(text, mood);
            }
        } catch (RuntimeException ignored) {
            // prose instead of a slot frame: show it as it is
        }
        return new Reply(trimmed, "CURIOUS");
    }

    private static void applyMood(String mood) {
        try {
            COMPANION.setMood(CoraStateMachine.Mood.valueOf(mood), 80);
        } catch (IllegalArgumentException ignored) {
            // a mood the state machine does not know: keep the current one
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static CompletableFuture<Boolean> post(String url, String json, Duration timeout) {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.discarding())
                .thenApply(resp -> resp.statusCode() / 100 == 2)
                .exceptionally(ex -> false);
    }
}
