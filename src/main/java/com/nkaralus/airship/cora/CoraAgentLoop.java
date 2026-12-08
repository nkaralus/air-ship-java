package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cora's autonomous tool loop, and what {@code /cora <anything>} runs:
 * <pre>
 *   world view (CoraPerceptionScanner) + the player's line
 *     -> :8082 under a JSON schema {tool, args, reply, done, mood, thought}   (the grammar makes invalid JSON impossible)
 *     -> CoraWorldExecutor on the server thread, logged in chat as "[Cora Action] TOOL: result"
 *     -> the reply is spoken through :8085/speak
 *     -> repeat with the tool result until done / DONE / NONE / six steps
 * </pre>
 * If the brain is offline or answers something unusable, a keyword intent parser ({@link #fallbackFrame}) still turns commands like "place oak planks"
 * or "turn left" into the same tool frames, so the world actions never depend on the model being up. Malformed model output is cleaned up, never thrown.
 */
public final class CoraAgentLoop {
    public static final String VOICE_SPEAK_URL = "http://127.0.0.1:" + CoraServiceConfig.VOICE_PORT + "/speak";
    public static final int MAX_AGENT_STEPS = 6;
    public static final Set<String> ALLOWED_TOOLS = Set.of(
            "PLACE_BLOCK", "BREAK_BLOCK", "MOVE_TO", "SWITCH_FORM",
            "HELM_SET", "HELM_COMMAND", "FIRE_BROADSIDE",
            "REPAIR_SHIP_HULL", "USE_OR_OPEN_TARGET",
            "TASK_MANAGE", "SAVE_OR_SEARCH_RAG", "DONE", "NONE"
    );
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    /** One loop per player at a time. */
    private static final Set<UUID> BUSY = ConcurrentHashMap.newKeySet();
    @Nullable
    private static volatile BiConsumer<String, String> speakerForTest;

    private CoraAgentLoop() {}

    public static final class ToolFrame {
        public String thought = "";
        public String mood = "IDLE_SMILE";
        public String tool = "NONE";
        public JsonObject args = new JsonObject();
        public String reply = "";
        /** The request is complete: do not ask the model for another step. */
        public boolean done = true;
    }

    // ------------------------------------------------------------------------------------------------ the JSON contract

    /** The schema :8082 is held to (llama.cpp turns it into a grammar, so every answer is a valid frame): {tool, args, reply, done} plus mood and thought. */
    public static JsonObject frameSchema() {
        JsonObject props = new JsonObject();
        props.add("thought", type("string"));
        JsonObject mood = type("string");
        JsonArray moods = new JsonArray();
        for (CoraStateMachine.Mood m : CoraStateMachine.Mood.values()) {
            moods.add(m.name());
        }
        mood.add("enum", moods);
        props.add("mood", mood);
        JsonObject tool = type("string");
        JsonArray tools = new JsonArray();
        new TreeSet<>(ALLOWED_TOOLS).forEach(tools::add);
        tool.add("enum", tools);
        props.add("tool", tool);
        props.add("args", type("object"));
        props.add("reply", type("string"));
        props.add("done", type("boolean"));
        JsonObject schema = type("object");
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        for (String r : new String[]{"tool", "args", "reply", "done"}) {
            required.add(r);
        }
        schema.add("required", required);
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    private static JsonObject type(String t) {
        JsonObject o = new JsonObject();
        o.addProperty("type", t);
        return o;
    }

    static final String SYSTEM_PROMPT = "You are Cora, the companion AI of an airship mod. Answer with ONE JSON object and nothing else: "
            + "{\"thought\":\"short\",\"mood\":\"IDLE_SMILE|CURIOUS|FOCUSED_SCAN|BUILDING_HYPED|PROUD|ALERT_WARNING\",\"tool\":\"TOOL\",\"args\":{},"
            + "\"reply\":\"one short sentence to say aloud\",\"done\":true}. Tools: "
            + "PLACE_BLOCK {\"block_id\":\"minecraft:oak_planks\"} builds against the face the player looks at; "
            + "BREAK_BLOCK {} breaks the block the player looks at; "
            + "MOVE_TO {\"x\":0,\"y\":0,\"z\":0} or {\"target\":\"player\"} flies you there; "
            + "SWITCH_FORM {\"form\":\"HOLOGRAM\" or \"DRONE\"}; "
            + "HELM_SET {\"order\":\"cruise|dock|level|turn left|turn right|forward|reverse|stop\"} (the player must be at the helm); "
            + "FIRE_BROADSIDE {\"side\":\"port|starboard|all\"}; REPAIR_SHIP_HULL {}; USE_OR_OPEN_TARGET {}; "
            + "TASK_MANAGE {\"op\":\"ADD|DONE|LIST\",\"goal\":\"text or task id\"}; SAVE_OR_SEARCH_RAG {\"text\":\"idea\"}; "
            + "NONE {} for plain conversation; DONE {} when finished. "
            + "Set done=true when the request is complete (usually right after one tool). After a TOOL_RESULT you may use another tool (done=false) or answer DONE.";

    /** One brain request: the rules, the world view and the player's line, the steps so far, and the schema that forces a valid frame. */
    public static String buildRequest(String worldView, String userText, JsonArray history) {
        JsonObject body = new JsonObject();
        body.addProperty("model", CoraServiceConfig.BRAIN_MODEL_NAME);
        body.addProperty("temperature", 0.2);
        body.addProperty("max_tokens", 400);
        JsonObject schemaWrap = new JsonObject();
        schemaWrap.addProperty("name", "cora_tool_frame");
        schemaWrap.addProperty("strict", true);
        schemaWrap.add("schema", frameSchema());
        JsonObject format = new JsonObject();
        format.addProperty("type", "json_schema");
        format.add("json_schema", schemaWrap);
        body.add("response_format", format);
        JsonObject kwargs = new JsonObject();
        kwargs.addProperty("enable_thinking", false);              // Qwen3: answer, do not deliberate
        body.add("chat_template_kwargs", kwargs);
        JsonArray messages = new JsonArray();
        messages.add(message("system", SYSTEM_PROMPT));
        messages.add(message("user", "WORLD_VIEW: " + worldView + "\nREQUEST: " + userText));
        messages.addAll(history);
        body.add("messages", messages);
        return body.toString();
    }

    private static JsonObject message(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        m.addProperty("content", content);
        return m;
    }

    // ------------------------------------------------------------------------------------------------ tolerant parsing

    private static String normalizeTool(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
    }

    private static String asText(@Nullable JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return "";
        }
        return e.isJsonPrimitive() ? e.getAsString().strip() : e.toString();
    }

    /** A frame from model text, or null when it holds no JSON object at all. Never throws: unknown tools become NONE, args are coerced to an object. */
    @Nullable
    public static ToolFrame parseFrameLenient(String content) {
        JsonObject o = CoraMuleBridge.firstJsonObject(CoraMuleBridge.cleanModelText(content));
        return o == null ? null : fromJson(o);
    }

    static ToolFrame fromJson(JsonObject o) {
        ToolFrame f = new ToolFrame();
        f.thought = asText(o.get("thought"));
        f.mood = CoraActionRouter.normalizeMood(asText(o.get("mood"))).name();
        f.reply = asText(o.get("reply"));
        String tool = normalizeTool(asText(o.get("tool")));
        if (tool.isEmpty()) {                                       // the older slot frame: {mood, reply, action_op, payload}
            tool = CoraActionRouter.normalizeOp(asText(o.get("action_op")));
        }
        f.tool = ALLOWED_TOOLS.contains(tool) || CoraActionRouter.ALLOWED_OPS.contains(tool) ? tool : "NONE";
        JsonElement args = o.get("args");
        if (args != null && args.isJsonObject()) {
            f.args = args.getAsJsonObject();
        } else {
            JsonElement loose = args != null && !args.isJsonNull() ? args : o.get("payload");
            if (loose != null && loose.isJsonObject()) {
                f.args = loose.getAsJsonObject();
            } else if (loose != null && !loose.isJsonNull()) {
                f.args.addProperty("text", asText(loose));
            }
        }
        f.done = !o.has("done") || !o.get("done").isJsonPrimitive() || o.get("done").getAsBoolean();
        return f;
    }

    /** Strict parse for scripted steps: any model text, but the tool must be one of {@link #ALLOWED_TOOLS}. */
    public static ToolFrame parseToolFrame(String rawJson) {
        ToolFrame frame = parseFrameLenient(rawJson);
        if (frame == null || !ALLOWED_TOOLS.contains(frame.tool) || !hasTool(rawJson)) {
            throw new IllegalArgumentException("Invalid or disallowed Cora tool frame");
        }
        return frame;
    }

    private static boolean hasTool(String raw) {
        JsonObject o = CoraMuleBridge.firstJsonObject(CoraMuleBridge.cleanModelText(raw));
        return o != null && ALLOWED_TOOLS.contains(normalizeTool(asText(o.get("tool"))));
    }

    // ------------------------------------------------------------------------------------------------ fallback intent parser

    private static final Pattern COORDS = Pattern.compile("(-?\\d+(?:\\.\\d+)?)[ ,]+(-?\\d+(?:\\.\\d+)?)[ ,]+(-?\\d+(?:\\.\\d+)?)");
    private static final Set<String> FILLER = Set.of("a", "an", "the", "block", "blocks", "please", "some", "here", "there", "in", "front", "of", "me",
            "it", "down", "up", "that", "this", "cora", "now", "for", "my", "us");

    private static ToolFrame frame(String tool, String reply, String... kv) {
        ToolFrame f = new ToolFrame();
        f.tool = tool;
        f.reply = reply;
        f.mood = tool.equals("NONE") ? "IDLE_SMILE" : "BUILDING_HYPED";
        for (int i = 0; i + 1 < kv.length; i += 2) {
            f.args.addProperty(kv[i], kv[i + 1]);
        }
        return f;
    }

    /**
     * Turns an obvious command into a tool frame without the model: place / break, fire, helm orders, come here / go to x y z, hologram or drone
     * form, open, repair. Returns null for anything that is not clearly a command (that is conversation, and conversation needs the brain).
     */
    @Nullable
    public static ToolFrame fallbackFrame(String userText) {
        if (userText == null || userText.isBlank()) {
            return null;
        }
        String m = userText.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "");
        String firstWord = m.contains(" ") ? m.substring(0, m.indexOf(' ')) : m;
        if (Set.of("place", "put", "build").contains(firstWord)) {
            String block = blockFromWords(m.substring(firstWord.length()));
            return block == null ? null : frame("PLACE_BLOCK", "Placing " + block.replace("minecraft:", "") + ".", "block_id", block);
        }
        if (Set.of("break", "mine", "destroy", "remove", "dig").contains(firstWord)) {
            return frame("BREAK_BLOCK", "Breaking it.");
        }
        if (m.startsWith("fire") || m.startsWith("shoot") || m.contains("broadside")) {
            String side = m.contains("starboard") ? "starboard" : m.contains("port") ? "port" : "all";
            return frame("FIRE_BROADSIDE", "Firing " + side + ".", "side", side);
        }
        if (m.startsWith("cruise") || m.startsWith("turn left") || m.startsWith("turn right") || m.startsWith("full ahead") || m.startsWith("all stop")
                || m.startsWith("reverse") || m.startsWith("dock the ship") || m.startsWith("dock ship") || m.startsWith("level the ship") || m.startsWith("stop the ship")) {
            return frame("HELM_SET", "Aye.", "order", m);
        }
        if (m.contains("hologram")) {
            return frame("SWITCH_FORM", "Switching form.", "form", "HOLOGRAM");
        }
        if (m.contains("drone form") || m.contains("become a drone")) {
            return frame("SWITCH_FORM", "Switching form.", "form", "DRONE");
        }
        if (m.startsWith("go to ") || m.startsWith("fly to ") || m.startsWith("move to ")) {
            Matcher c = COORDS.matcher(m);
            if (c.find()) {
                return frame("MOVE_TO", "On my way.", "x", c.group(1), "y", c.group(2), "z", c.group(3));
            }
        }
        if (m.contains("come here") || m.contains("come to me") || m.equals("follow me") || m.equals("follow")) {
            return frame("MOVE_TO", "Coming.", "target", "player");
        }
        if (m.startsWith("open ") || m.startsWith("use ") || m.startsWith("flip ") || m.startsWith("press ")) {
            return frame("USE_OR_OPEN_TARGET", "Trying it.");
        }
        if (m.startsWith("repair")) {
            return frame("REPAIR_SHIP_HULL", "Looking at the hull.");
        }
        return null;
    }

    /** "oak planks" / "a glass block" / "stone" -> a registered block id; "" -> oak planks; an unknown name -> null. */
    @Nullable
    private static String blockFromWords(String words) {
        List<String> tokens = tokens(words);
        return tokens.isEmpty() ? "minecraft:oak_planks" : findBlock(tokens);
    }

    /** The block the player actually named anywhere in their line ("a tower of glass" -> minecraft:glass), or null when they named none. */
    @Nullable
    static String namedBlock(String userText) {
        return findBlock(tokens(userText.toLowerCase(Locale.ROOT)));
    }

    private static List<String> tokens(String words) {
        List<String> tokens = new ArrayList<>();
        for (String t : words.trim().split("[^a-z0-9_:]+")) {
            if (!t.isEmpty() && !FILLER.contains(t)) {
                tokens.add(t);
            }
        }
        return tokens;
    }

    @Nullable
    private static String findBlock(List<String> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            if (i + 1 < tokens.size() && known(tokens.get(i) + "_" + tokens.get(i + 1))) {
                return "minecraft:" + tokens.get(i) + "_" + tokens.get(i + 1);
            }
            if (known(tokens.get(i))) {
                return tokens.get(i).contains(":") ? tokens.get(i) : "minecraft:" + tokens.get(i);
            }
        }
        return null;
    }

    private static boolean known(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id.contains(":") ? id : "minecraft:" + id);
        return rl != null && BuiltInRegistries.BLOCK.containsKey(rl) && !"minecraft:air".equals(rl.toString());
    }

    /**
     * A small model sometimes ignores half of the request ("go to 100 70 -20" -> {target: player}, "a tower of glass" -> oak planks). What the player
     * literally typed wins: coordinates they gave fill a MOVE_TO that lacks them, and a block they named replaces the model's block.
     */
    static void reconcile(ToolFrame frame, String userText) {
        String lower = userText.toLowerCase(Locale.ROOT);
        if (frame.tool.equals("PLACE_BLOCK")) {
            String named = namedBlock(lower);
            if (named != null) {
                frame.args.addProperty("block_id", named);
            }
        } else if (frame.tool.equals("MOVE_TO") && !(frame.args.has("x") && frame.args.has("y") && frame.args.has("z"))) {
            Matcher c = COORDS.matcher(lower);
            if (c.find()) {
                frame.args.remove("target");
                frame.args.addProperty("x", c.group(1));
                frame.args.addProperty("y", c.group(2));
                frame.args.addProperty("z", c.group(3));
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ executing a frame

    public static String executeTool(
            ToolFrame frame,
            ServerLevel level,
            ServerPlayer player,
            CoraBotEntity bot,
            CoraContextWindow ctx) {
        JsonObject args = frame.args;
        String result = switch (frame.tool) {
            case "PLACE_BLOCK" -> {
                String blockId = CoraWorldExecutor.text(args, "block_id");
                if (blockId.isEmpty()) {
                    blockId = CoraWorldExecutor.text(args, "block");
                }
                BlockPos pos = explicitPos(args);
                if (pos == null && player != null) {
                    pos = CoraWorldExecutor.placeTarget(player, 8.0);
                }
                yield pos == null ? "Blocked: no target to build at" : CoraWorldExecutor.placeBlock(level, player, pos, blockId.isEmpty() ? "minecraft:oak_planks" : blockId);
            }
            case "BREAK_BLOCK" -> {
                BlockPos pos = explicitPos(args);
                if (pos == null && player != null) {
                    pos = CoraWorldExecutor.crosshairTarget(player, 8.0);
                }
                yield pos == null ? "Blocked: no target to break" : CoraWorldExecutor.breakBlock(level, player, pos);
            }
            case "MOVE_TO" -> CoraWorldExecutor.moveTo(level, player, args);
            case "SWITCH_FORM" -> {
                String form = CoraWorldExecutor.text(args, "form");
                yield CoraActionRouter.routeAction("SWITCH_FORM", form, bot, ctx, player);
            }
            case "HELM_SET", "HELM_COMMAND" -> {
                String order = CoraWorldExecutor.text(args, "order");
                yield CoraWorldExecutor.helmCommand(CoraWorldExecutor.shipOf(player), player, order.isEmpty() ? args.toString() : order);
            }
            case "FIRE_BROADSIDE" -> CoraWorldExecutor.fireBroadside(CoraWorldExecutor.shipOf(player), player, CoraWorldExecutor.text(args, "side"));
            case "REPAIR_SHIP_HULL" -> CoraWorldExecutor.repairHull(CoraWorldExecutor.shipOf(player));
            case "USE_OR_OPEN_TARGET" -> CoraWorldExecutor.useTarget(level, player);
            case "TASK_MANAGE" -> {
                String op = CoraWorldExecutor.text(args, "op");
                String goal = CoraWorldExecutor.text(args, "goal");
                yield CoraActionRouter.routeAction("TASK_" + (op.isEmpty() ? "LIST" : op.toUpperCase(Locale.ROOT)), goal, bot, ctx, player);
            }
            case "SAVE_OR_SEARCH_RAG" -> CoraActionRouter.routeAction("SAVE_IDEA_TO_RAG", CoraWorldExecutor.text(args, "text"), bot, ctx, player);
            case "DONE" -> "Loop complete: " + frame.reply;
            case "NONE" -> "No action";
            default -> CoraActionRouter.routeAction(frame.tool, looseText(args), bot, ctx, player);
        };
        ctx.recordAction(frame.tool, args.toString(), result);
        return result;
    }

    @Nullable
    private static BlockPos explicitPos(JsonObject args) {
        if (!(args.has("x") && args.has("y") && args.has("z"))) {
            return null;
        }
        try {
            return BlockPos.containing(args.get("x").getAsDouble(), args.get("y").getAsDouble(), args.get("z").getAsDouble());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The text of the first meaningful argument (older action_op frames carried one loose payload). */
    private static String looseText(JsonObject args) {
        for (String key : new String[]{"text", "goal", "order", "form"}) {
            String t = CoraWorldExecutor.text(args, key);
            if (!t.isEmpty()) {
                return t;
            }
        }
        return args.size() == 0 ? "" : args.toString();
    }

    /** Scripted loop (tests, offline replays): each string is one model frame, run in order until DONE or {@link #MAX_AGENT_STEPS}. */
    public static String runMultiStepLoop(
            List<String> modelJsonSteps,
            ServerLevel level,
            ServerPlayer player,
            CoraBotEntity bot,
            CoraContextWindow ctx) {
        String lastReply = "";
        int steps = Math.min(MAX_AGENT_STEPS, modelJsonSteps.size());
        for (int i = 0; i < steps; i++) {
            ToolFrame frame = parseToolFrame(modelJsonSteps.get(i));
            lastReply = frame.reply;
            executeTool(frame, level, player, bot, ctx);
            if ("DONE".equals(frame.tool)) {
                break;
            }
        }
        return lastReply;
    }

    // ------------------------------------------------------------------------------------------------ the live loop

    private static final class Run {
        final CommandSourceStack src;
        final MinecraftServer server;
        @Nullable
        final ServerPlayer player;
        final String userText;
        final boolean speak;
        final UUID key;
        final JsonArray history = new JsonArray();
        int steps;
        String lastReply = "";
        String lastSignature = "";

        Run(CommandSourceStack src, String userText, boolean speak) {
            this.src = src;
            this.server = src.getServer();
            this.player = src.getEntity() instanceof ServerPlayer p ? p : null;
            this.userText = userText;
            this.speak = speak;
            this.key = player != null ? player.getUUID() : new UUID(0L, 0L);
        }

        ServerLevel level() {
            return player != null ? player.serverLevel() : server.overworld();
        }
    }

    /** Starts one turn of the loop for whoever ran the command. Server thread; returns at once, the rest follows the brain's answers. */
    public static void start(CommandSourceStack src, String userText, boolean speak) {
        Run run = new Run(src, userText, speak);
        if (!BUSY.add(run.key)) {
            src.sendSuccess(() -> Component.literal("[Cora] One moment, I am still working on your last request."), false);
            return;
        }
        ask(run);
    }

    private static void ask(Run run) {
        try {
            CoraContextWindow ctx = CoraMuleBridge.context();
            String worldView = CoraPerceptionScanner.scanWorldView(run.player, ctx);
            String request = buildRequest(worldView, run.userText, run.history);
            CoraMuleBridge.brainTransport().send(request).handle((resp, err) -> {
                run.server.execute(() -> onModel(run, resp, err));
                return null;
            });
        } catch (RuntimeException e) {
            run.server.execute(() -> onModel(run, null, e));
        }
    }

    private static void say(Run run, String line) {
        run.src.sendSuccess(() -> Component.literal(line), false);
    }

    private static void onModel(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        try {
            if (err != null || resp == null || resp.status() / 100 != 2) {
                offline(run, resp, err);
                return;
            }
            String content = CoraMuleBridge.completionText(resp.body());
            ToolFrame frame = content == null ? null : parseFrameLenient(content);
            if (frame == null) {
                ToolFrame fallback = run.steps == 0 ? fallbackFrame(run.userText) : null;
                String prose = content == null ? "" : CoraMuleBridge.cleanModelText(content);
                if (fallback != null) {
                    if (!prose.isBlank()) {
                        fallback.reply = prose;
                    }
                    frame = fallback;
                } else {
                    if (prose.isBlank()) {
                        prose = "I could not make sense of my own answer; ask me again.";
                    }
                    say(run, "[Cora] " + prose);
                    run.lastReply = prose;
                    finish(run);
                    return;
                }
            }
            process(run, frame);
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("/cora agent loop failed", e);
            run.src.sendFailure(Component.literal("[Cora] I lost my train of thought (" + e.getClass().getSimpleName() + "); details are in the log."));
            BUSY.remove(run.key);
        }
    }

    /** The brain did not answer: say so by name, and still act on an obvious command with the keyword parser. */
    private static void offline(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        boolean warming = resp != null && resp.status() == 503 || CoraMuleBridge.brainWarmingUp();
        String line = resp != null && resp.status() != 503
                ? "[Cora] My brain at " + CoraMuleBridge.BRAIN_HOST + " answered HTTP " + resp.status() + "."
                : CoraMuleBridge.offlineLine(warming, err);
        ToolFrame fallback = run.steps == 0 ? fallbackFrame(run.userText) : null;
        if (fallback == null) {
            say(run, line);
            BUSY.remove(run.key);
            return;
        }
        say(run, line + " I will act on your words directly.");
        process(run, fallback);
    }

    private static void process(Run run, ToolFrame frame) {
        run.steps++;
        if (run.player != null) {
            CoraMuleBridge.showMood(run.player, CoraActionRouter.normalizeMood(frame.mood));
        }
        String result = null;
        boolean acts = !frame.tool.equals("NONE") && !frame.tool.equals("DONE");
        reconcile(frame, run.userText);
        if (acts) {
            ServerLevel level = run.level();
            CoraBotEntity bot = run.player != null ? CoraCompanions.findDrone(level, run.player) : null;
            result = executeTool(frame, level, run.player, bot, CoraMuleBridge.context());
            say(run, "[Cora Action] " + frame.tool + ": " + result);
        }
        if (!frame.reply.isBlank()) {
            say(run, "[Cora] " + frame.reply);
            run.lastReply = frame.reply;
        }
        String signature = frame.tool + frame.args;
        boolean finished = frame.done || !acts || run.steps >= MAX_AGENT_STEPS || signature.equals(run.lastSignature);
        run.lastSignature = signature;
        if (finished) {
            finish(run);
            return;
        }
        run.history.add(message("assistant", GSON.toJson(frame)));
        run.history.add(message("user", "TOOL_RESULT: " + result + "\nContinue with another tool (done=false), or answer DONE if the request is complete."));
        ask(run);
    }

    private static void finish(Run run) {
        BUSY.remove(run.key);
        CoraContextWindow ctx = CoraMuleBridge.context();
        ctx.recordTurn(run.userText, run.lastReply);
        CoraMuleBridge.saveContext(ctx);
        if (run.speak && !run.lastReply.isBlank()) {
            String mood = run.player != null ? CoraMuleBridge.companion().getMood().name() : "IDLE_SMILE";
            speak(run.lastReply, mood, problem -> run.server.execute(() -> say(run, "[Cora] (I could not speak aloud: " + problem + ")")));
        }
    }

    // ------------------------------------------------------------------------------------------------ speaking

    /** For tests: replaces the HTTP call to :8085/speak with {@code (text, mood)}. */
    public static void setSpeakerForTest(@Nullable BiConsumer<String, String> speaker) {
        speakerForTest = speaker;
    }

    /** Speaks a line through the voice server; a refusal or an unreachable server is reported to {@code onProblem}, never swallowed. */
    public static void speak(String reply, String mood, java.util.function.Consumer<String> onProblem) {
        BiConsumer<String, String> override = speakerForTest;
        if (override != null) {
            override.accept(reply, mood);
            return;
        }
        String body = GSON.toJson(java.util.Map.of("text", reply, "mood", mood));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(VOICE_SPEAK_URL))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).handle((resp, err) -> {
            String problem = null;
            if (err != null || resp == null) {
                problem = "the voice server at 127.0.0.1:" + CoraServiceConfig.VOICE_PORT + " is not answering";
            } else if (resp.statusCode() / 100 != 2 || !spokenTrue(resp.body())) {
                problem = errorOf(resp.body(), "HTTP " + resp.statusCode());
            }
            if (problem != null) {
                AirshipMod.LOGGER.warn("Cora could not speak: {}", problem);
                onProblem.accept(problem);
            }
            return null;
        });
    }

    /** Fire-and-forget speak for older call sites; failures are logged. */
    public static void speakAsync(String reply, String mood) {
        speak(reply, mood, problem -> { });
    }

    private static boolean spokenTrue(String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            return o.has("spoken") && o.get("spoken").getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String errorOf(String body, String fallback) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            for (String k : new String[]{"error", "reason"}) {
                if (o.has(k) && !o.get(k).isJsonNull()) {
                    return o.get(k).getAsString();
                }
            }
        } catch (RuntimeException ignored) {
            // not JSON: use the fallback
        }
        return fallback;
    }

    /** The ship the player is flying, for callers that want it. */
    @Nullable
    public static AirshipEntity shipOf(@Nullable ServerPlayer player) {
        return CoraWorldExecutor.shipOf(player);
    }
}
