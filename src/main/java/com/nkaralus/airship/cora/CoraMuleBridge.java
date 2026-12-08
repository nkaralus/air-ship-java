package com.nkaralus.airship.cora;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.telemetry.ForgeTelemetryBridge;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.StringReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The one {@code /cora} command tree, registered once from {@link #onRegisterCommands}. It never fails loudly:
 * <ul>
 *   <li>{@code /cora} alone prints help. {@code /cora <anything>} is a chat turn: the text goes to the Qwen slot brain on {@code :8082} with the
 *       rolling {@link CoraContextWindow}; the reply's mood is normalized, its {@code action_op} routed by {@link CoraActionRouter}, the turn
 *       recorded. Free text that starts with a command word ({@code /cora follow me}, {@code /cora status of the hull}) is chat too: only the bare
 *       words are commands.</li>
 *   <li>{@code spawn}, {@code dock}, {@code follow}: her body ({@link CoraCompanions}). {@code voice}: spoken replies through {@code :8085/speak}.
 *       {@code idea <thought>}: Cora's section of Mule. {@code status}: services and telemetry (everyone). {@code note <text>}: operators.</li>
 * </ul>
 * Malformed model output (thinking tags, code fences, prose, unknown moods or actions, object payloads) is cleaned up, never thrown; an offline or
 * warming-up brain is named in chat ({@code 127.0.0.1:8082}). Every network call is localhost-only and asynchronous; only the typed text and
 * Cora's own context window are sent, never player names, UUIDs or coordinates.
 */
public final class CoraMuleBridge {
    public static final String BRAIN_HOST = "127.0.0.1:" + CoraServiceConfig.BRAIN_PORT;
    public static final String BRAIN_URL = System.getProperty("forge.cora.brain", "http://" + BRAIN_HOST + "/v1/chat/completions");
    /** Cora's own section of Mule (table cora_entries), never the engineering notes written through /api/write. */
    public static final String CORA_MIND_URL = System.getProperty("forge.cora.rag", "http://127.0.0.1:8765") + "/api/cora/mind";
    /** The CPU voice sidecar (java-forge-mcp cora_voice_server.py): POST /speak {text, mood}. */
    public static final String VOICE_SPEAK_URL = "http://127.0.0.1:" + CoraServiceConfig.VOICE_PORT + "/speak";
    public static final String HELP = "[Cora] Talk to me with /cora <anything>. Commands: /cora help | spawn | dock | follow | voice | status | idea <thought>. Say it in your own words: /cora help shows examples.";

    private static final ExecutorService VT_EXEC = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .executor(VT_EXEC)
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private static final Pattern THINK_BLOCK = Pattern.compile("(?is)<think>.*?</think>");
    private static final Pattern THINK_OPEN = Pattern.compile("(?is)^.*</think>");           // a reply whose opening tag was cut off
    private static final Pattern FENCE = Pattern.compile("(?s)```[a-zA-Z0-9_-]*\\s*(.*?)\\s*```");
    private static final Pattern TRAILING_COMMA = Pattern.compile(",\\s*([}\\]])");

    /** The last mood the brain chose (each player's own Cora also takes it when the reply arrives). */
    private static final CoraStateMachine COMPANION = new CoraStateMachine();
    /** Players who asked for spoken replies. */
    private static final Set<UUID> VOICE_OFF = ConcurrentHashMap.newKeySet();

    /** What came back from the brain: an HTTP status and body. */
    public record BrainResponse(int status, String body) {}

    /** How a request reaches the brain (HTTP to :8082 by default; tests swap in a fake). */
    public interface Brain {
        CompletableFuture<BrainResponse> send(String requestJson);
    }

    private static final Brain HTTP_BRAIN = requestJson -> HTTP.sendAsync(HttpRequest.newBuilder()
                    .uri(URI.create(BRAIN_URL))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .thenApply(resp -> new BrainResponse(resp.statusCode(), resp.body()));

    private static volatile Brain brain = HTTP_BRAIN;

    /** Gemma 4 on :8081, Cora's planner. Its own client with a one second connect timeout: an unloaded model must fail fast, not stall the player. */
    public static final String GEMMA_URL = System.getProperty("forge.cora.gemma.url", "http://127.0.0.1:8081/v1/chat/completions");
    private static final HttpClient GEMMA_HTTP = HttpClient.newBuilder().executor(VT_EXEC).connectTimeout(Duration.ofSeconds(1)).build();
    private static final Brain HTTP_GEMMA = requestJson -> GEMMA_HTTP.sendAsync(HttpRequest.newBuilder()
                    .uri(URI.create(GEMMA_URL))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .thenApply(resp -> new BrainResponse(resp.statusCode(), resp.body()));
    private static volatile Brain gemma = HTTP_GEMMA;
    @Nullable
    private static CoraContextWindow context;
    @Nullable
    private static Path contextPath;

    /**
     * A cleaned-up slot reply: what Cora says, her normalized mood ({@link CoraStateMachine.Mood} name), the normalized {@code action_op}
     * ({@link CoraActionRouter#ALLOWED_OPS}, else {@code NONE}) and its payload as text.
     */
    public record Reply(String text, String mood, String actionOp, String payload) {
        static Reply plain(String text, CoraStateMachine.Mood mood) {
            return new Reply(text, mood.name(), "NONE", "");
        }
    }

    private CoraMuleBridge() {}

    public static CoraStateMachine companion() {
        return COMPANION;
    }

    // ------------------------------------------------------------------------------------------------ commands

    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("cora")
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(HELP), false);
                    return 1;
                })
                .then(word("spawn", ctx -> companionCommand(ctx.getSource(), CoraCompanions::summon)))
                .then(word("dock", ctx -> companionCommand(ctx.getSource(), CoraCompanions::dock)))
                .then(word("follow", ctx -> companionCommand(ctx.getSource(), CoraCompanions::follow)))
                .then(word("help", ctx -> {
                    CoraHelp.show(ctx.getSource(), isVoiceOn(voiceKey(ctx.getSource())));
                    return 1;
                }))
                .then(word("voice", ctx -> {
                    boolean on = toggleVoice(voiceKey(ctx.getSource()));
                    ctx.getSource().sendSuccess(() -> Component.literal(on
                            ? "[Cora] Voice on: I will also speak my replies through the :8085 voice server."
                            : "[Cora] Voice off: chat only."), false);
                    return 1;
                }))
                .then(word("status", ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(statusText()), false);
                    return 1;
                }))
                .then(Commands.literal("idea")
                    .executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal("[Cora] Tell me the idea: /cora idea <thought>"), false);
                        return 1;
                    })
                    .then(Commands.argument("thought", StringArgumentType.greedyString()).executes(ctx -> {
                        String thought = StringArgumentType.getString(ctx, "thought");
                        CommandSourceStack src = ctx.getSource();
                        COMPANION.onEvent("cora_chat");
                        saveIdea(thought).thenAccept(ok -> src.getServer().execute(() -> src.sendSuccess(() -> Component.literal(ok
                                ? "[Cora] Idea kept in my section of Mule RAG."
                                : "[Cora] Mule RAG is offline at 127.0.0.1:8765: the idea was NOT saved."), false)));
                        return 1;
                    })))
                .then(Commands.literal("note")
                    .executes(ctx -> chat(ctx.getSource(), "note"))
                    .then(Commands.argument("text", StringArgumentType.greedyString()).executes(ctx -> {
                        String text = StringArgumentType.getString(ctx, "text");
                        if (!ctx.getSource().hasPermission(2)) {
                            return chat(ctx.getSource(), "note " + text);          // only operators file notes; for anyone else it is chat
                        }
                        boolean queued = ForgeTelemetryBridge.queueNote(text);
                        ctx.getSource().sendSuccess(() -> Component.literal(queued ? "[cora] note queued" : "[cora] telemetry bridge is off: note not sent"), false);
                        return 1;
                    })))
                .then(Commands.argument("msg", StringArgumentType.greedyString())
                    .executes(ctx -> chat(ctx.getSource(), StringArgumentType.getString(ctx, "msg"))))
        );
    }

    /**
     * A one-word command that also takes free text after it. Brigadier tries a matching literal instead of the greedy chat argument, so without
     * this tail {@code /cora follow me} would be a parse error; with it, anything after the word is a chat turn.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> word(String name, com.mojang.brigadier.Command<CommandSourceStack> action) {
        return Commands.literal(name)
                .executes(ctx -> safely(ctx, action))
                .then(Commands.argument("rest", StringArgumentType.greedyString())
                        .executes(ctx -> chat(ctx.getSource(), name + " " + StringArgumentType.getString(ctx, "rest"))));
    }

    private static int safely(CommandContext<CommandSourceStack> ctx, com.mojang.brigadier.Command<CommandSourceStack> action) {
        try {
            return action.run(ctx);
        } catch (Exception e) {
            AirshipMod.LOGGER.warn("/cora command failed", e);
            ctx.getSource().sendFailure(Component.literal("[Cora] That did not work (" + e.getClass().getSimpleName() + "); details are in the log."));
            return 0;
        }
    }

    // ------------------------------------------------------------------------------------------------ a chat turn

    /** One turn of {@code /cora <text>}: the agent loop (brain -> tool -> chat log -> voice). Never throws into Brigadier. */
    public static int chat(CommandSourceStack src, String msg) {
        try {
            String text = msg.strip();
            if (text.isEmpty()) {
                src.sendSuccess(() -> Component.literal(HELP), false);
                return 1;
            }
            COMPANION.onEvent("cora_chat");
            CoraAgentLoop.start(src, text, isVoiceOn(voiceKey(src)));
            return 1;
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("/cora chat failed before reaching the brain", e);
            src.sendFailure(Component.literal("[Cora] I could not send that (" + e.getClass().getSimpleName() + "); details are in the log."));
            return 0;
        }
    }

    /** The reply text of an OpenAI-style completion, or null when the body is not one. */
    @Nullable
    static String completionText(String httpBody) {
        try {
            JsonObject root = JsonParser.parseString(httpBody).getAsJsonObject();
            JsonObject message = root.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            JsonElement c = message.get("content");
            return c == null || c.isJsonNull() ? "" : c.getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Brain brainTransport() {
        return brain;
    }

    static Brain gemmaTransport() {
        return gemma;
    }

    /** The chat line for a brain that did not answer. */
    public static String offlineLine(boolean warmingUp, @Nullable Throwable err) {
        if (warmingUp) {
            return "[Cora] Brain warming up on :" + CoraServiceConfig.BRAIN_PORT + "... try again in a few seconds.";
        }
        Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
        String why = cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException ? "not listening"
                : cause instanceof HttpTimeoutException ? "too slow to answer"
                : cause == null ? "no answer" : cause.getClass().getSimpleName();
        return "[Cora] Brain offline at " + BRAIN_HOST + " (" + why + "). Restart Minecraft to launch it, or run start_vram.ps1 -Mode brain.";
    }

    static boolean brainWarmingUp() {
        CoraServiceLauncher launcher = CoraServiceLauncher.instance();
        return launcher != null && launcher.isStarting("brain");
    }

    /** The OpenAI-style request: Cora's rules, the allowed slot values and her context window, then the player's line. */
    public static String buildRequest(String userText, String contextJson) {
        JsonObject body = new JsonObject();
        body.addProperty("model", CoraServiceConfig.BRAIN_MODEL_NAME);
        body.addProperty("temperature", 0.1);
        JsonArray messages = new JsonArray();
        JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", "You are Cora, the airship companion. Return ONLY compact JSON {mood,form,reply,action_op,idea_tag,payload}. "
                + "mood is one of " + String.join(",", moodNames()) + ". action_op is one of " + String.join(",", CoraActionRouter.ALLOWED_OPS)
                + ". payload is a short string. Context (tasks, recent actions, recent turns): " + contextJson);
        messages.add(system);
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", userText);
        messages.add(user);
        body.add("messages", messages);
        return body.toString();
    }

    private static String[] moodNames() {
        CoraStateMachine.Mood[] all = CoraStateMachine.Mood.values();
        String[] names = new String[all.length];
        for (int i = 0; i < all.length; i++) {
            names[i] = all[i].name();
        }
        return names;
    }

    // ------------------------------------------------------------------------------------------------ tolerant parsing

    /** Reads an OpenAI-style completion and the slot frame inside it. Never throws. */
    public static Reply parseReply(String httpBody) {
        String content;
        try {
            JsonObject root = JsonParser.parseString(httpBody).getAsJsonObject();
            JsonObject message = root.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            JsonElement c = message.get("content");
            content = c == null || c.isJsonNull() ? "" : c.getAsString();
        } catch (RuntimeException e) {
            return Reply.plain("I could not read my brain's answer.", CoraStateMachine.Mood.ALERT_WARNING);
        }
        return parseSlot(content);
    }

    /** Model text without {@code <think>} blocks (closed, or cut off at the start) and code fences, trimmed. */
    static String cleanModelText(@Nullable String content) {
        String text = content == null ? "" : content;
        text = THINK_BLOCK.matcher(text).replaceAll("");
        if (text.contains("</think>")) {
            text = THINK_OPEN.matcher(text).replaceFirst("");
        }
        text = text.replace("<think>", "");
        var fence = FENCE.matcher(text);
        if (fence.find()) {
            text = fence.group(1);
        }
        return text.strip();
    }

    /** The outermost {@code {...}} of cleaned model text as lenient JSON (single quotes, trailing commas, unquoted keys), or null when there is none. */
    @Nullable
    static JsonObject firstJsonObject(String text) {
        int open = text.indexOf('{');
        int close = text.lastIndexOf('}');
        if (open < 0 || close <= open) {
            return null;
        }
        try {
            String candidate = TRAILING_COMMA.matcher(text.substring(open, close + 1)).replaceAll("$1");
            JsonReader reader = new JsonReader(new StringReader(candidate));
            reader.setLenient(true);
            JsonElement parsed = JsonParser.parseReader(reader);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Turns model text into a {@link Reply}: strips {@code <think>} blocks and code fences, takes the outermost {@code {...}} (lenient JSON), and
     * normalizes mood and action. Prose without JSON becomes the reply as it is; an empty answer gets a short fallback line.
     */
    public static Reply parseSlot(String content) {
        String text = cleanModelText(content);
        if (text.isEmpty()) {
            return Reply.plain("I was still thinking; ask me again.", CoraStateMachine.Mood.FOCUSED_SCAN);
        }
        int open = text.indexOf('{');
        int close = text.lastIndexOf('}');
        if (open >= 0 && close > open) {
            try {
                String candidate = TRAILING_COMMA.matcher(text.substring(open, close + 1)).replaceAll("$1");   // lenient Gson still rejects {"a":1,}
                JsonReader reader = new JsonReader(new StringReader(candidate));
                reader.setLenient(true);                                      // single quotes, trailing commas, unquoted keys
                JsonElement parsed = JsonParser.parseReader(reader);
                if (parsed.isJsonObject()) {
                    JsonObject slot = parsed.getAsJsonObject();
                    String reply = asText(slot.get("reply"));
                    if (reply.isBlank()) {
                        reply = open > 0 ? text.substring(0, open).strip() : "";
                    }
                    if (reply.isBlank()) {
                        reply = "Done.";
                    }
                    CoraStateMachine.Mood mood = CoraActionRouter.normalizeMood(asText(slot.get("mood")));
                    COMPANION.setMood(mood, 80);
                    return new Reply(reply, mood.name(), CoraActionRouter.normalizeOp(asText(slot.get("action_op"))), asText(slot.get("payload")));
                }
            } catch (RuntimeException ignored) {
                // not JSON after all: fall through to prose
            }
        }
        return Reply.plain(text, CoraStateMachine.Mood.CURIOUS);
    }

    private static String asText(@Nullable JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return "";
        }
        return e.isJsonPrimitive() ? e.getAsString().strip() : e.toString();
    }

    // ------------------------------------------------------------------------------------------------ status

    /** Services (from the launcher) and the dev telemetry bridge, for {@code /cora status}. */
    public static String statusText() {
        CoraServiceLauncher launcher = CoraServiceLauncher.instance();
        String services;
        if (launcher == null) {
            services = "[Cora] Service autostart is off; brain " + BRAIN_HOST + ", voice 127.0.0.1:" + CoraServiceConfig.VOICE_PORT + ".";
        } else if (launcher.isStarting("brain") || launcher.isStarting("voice")) {
            services = "[Cora] Starting up: " + (launcher.isStarting("brain") ? "brain :8082 " : "") + (launcher.isStarting("voice") ? "voice :8085" : "");
        } else if (launcher.lastOutcomes().isEmpty()) {
            services = "[Cora] Checking my services...";
        } else {
            services = CoraServiceLauncher.statusLine(launcher.lastOutcomes());
        }
        return services + "\n[Cora] Mood " + COMPANION.getMood().name() + "; telemetry: " + ForgeTelemetryBridge.statusText();
    }

    // ------------------------------------------------------------------------------------------------ her body

    private static int companionCommand(CommandSourceStack src, Function<Player, CoraCompanions.Result> action) {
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

    static void showMood(Player player, CoraStateMachine.Mood mood) {
        CoraBotEntity drone = CoraCompanions.findDrone(player.level(), player);
        if (drone != null) {
            drone.getState().setMood(mood, 80);
        }
        CoraHologramEntity holo = CoraCompanions.findHologram(player.level(), player);
        if (holo != null) {
            holo.getState().setMood(mood, 80);
        }
    }

    // ------------------------------------------------------------------------------------------------ the context window

    /** The server's rolling context window ({@code <game dir>/cora_context_window.json}); a corrupt file starts a fresh one. Server thread. */
    public static CoraContextWindow context() {
        if (context == null) {
            Path path = FMLPaths.GAMEDIR.get().resolve("cora_context_window.json");
            CoraContextWindow loaded;
            try {
                loaded = CoraContextWindow.load(path);
            } catch (IOException | RuntimeException e) {
                AirshipMod.LOGGER.warn("Cora context window {} is unreadable; starting a fresh one", path, e);
                loaded = new CoraContextWindow();
            }
            context = loaded;
            contextPath = path;
        }
        return context;
    }

    static void saveContext(CoraContextWindow ctx) {
        Path path = contextPath;
        if (path == null) {
            return;
        }
        String snapshot = ctx.toCompactJson();                                // taken on the server thread, written off it
        VT_EXEC.execute(() -> {
            try {
                Files.createDirectories(path.toAbsolutePath().getParent());
                Files.writeString(path, snapshot, StandardCharsets.UTF_8);
            } catch (IOException e) {
                AirshipMod.LOGGER.warn("Could not save the Cora context window to {}", path, e);
            }
        });
    }

    // ------------------------------------------------------------------------------------------------ test hooks

    /** Swaps the Gemma (:8081) transport (null restores HTTP) and forgets any "Gemma is down" memory. */
    public static void setGemmaForTest(@Nullable Brain fake) {
        gemma = fake == null ? HTTP_GEMMA : fake;
        CoraAgentLoop.resetGemmaForTest();
    }

    /** Swaps the brain transport (null restores HTTP to :8082). */
    public static void setBrainForTest(@Nullable Brain fake) {
        brain = fake == null ? HTTP_BRAIN : fake;
    }

    /** Uses an in-memory context window that is never written to disk (null restores the file-backed one on next use). */
    public static void setContextForTest(@Nullable CoraContextWindow window) {
        context = window;
        contextPath = null;
    }

    // ------------------------------------------------------------------------------------------------ voice

    /** The console and command blocks share one key; players use their own. */
    private static UUID voiceKey(CommandSourceStack source) {
        Entity entity = source.getEntity();
        return entity != null ? entity.getUUID() : new UUID(0L, 0L);
    }

    /** Whether Cora speaks her replies aloud to this player: ON unless they turned it off with /cora voice. */
    public static boolean isVoiceOn(UUID player) {
        return !VOICE_OFF.contains(player);
    }

    /** Flips spoken replies for one player; returns the new state (true = she speaks). */
    public static boolean toggleVoice(UUID player) {
        if (VOICE_OFF.remove(player)) {
            return true;
        }
        VOICE_OFF.add(player);
        return false;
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

    /** Posts a ready-made body to Cora's mind channel in Mule RAG (Bobby's memory); false when Mule is not there. */
    public static CompletableFuture<Boolean> postMind(String json) {
        return post(CORA_MIND_URL, json, Duration.ofSeconds(5));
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

    /** For callers that only want the reply text (kept for older call sites). */
    public static void askCora(MinecraftServer server, String userMsg, Consumer<Reply> onReply) {
        brain.send(buildRequest(userMsg, context().toCompactJson())).handle((resp, err) -> {
            Reply reply = err != null || resp == null ? Reply.plain(offlineLine(brainWarmingUp(), err), CoraStateMachine.Mood.ALERT_WARNING)
                    : resp.status() / 100 == 2 ? parseReply(resp.body())
                    : Reply.plain("My brain at " + BRAIN_HOST + " answered HTTP " + resp.status() + ".", CoraStateMachine.Mood.ALERT_WARNING);
            server.execute(() -> onReply.accept(reply));
            return null;
        });
    }
}
