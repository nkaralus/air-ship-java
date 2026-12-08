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
import java.net.URLEncoder;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cora's two-tier brain and autonomous tool loop, and what {@code /cora <anything>} runs.
 * <pre>
 *   simple request                      -> Qwen :8082 (fast live driver)
 *   complex / spatial / multi-step ask  -> Gemma :8081 plans (folded system prompt, JSON schema) -> the plan goes to Qwen :8082, which drives it
 *   Qwen frame {tool, args, reply, done} -> CoraWorldExecutor on the server thread -> "[Cora Action] TOOL: result" in chat
 *     -> the tool result goes back to Qwen for the next step (up to six) -> the final reply is spoken through :8085/speak
 * </pre>
 * Nothing stalls: with :8081 unloaded (the usual state while Minecraft runs, to save VRAM) Cora thinks with Qwen alone in the very same loop; with :8082
 * down she executes Gemma's plan directly, and an obvious command still works from the keyword parser ({@link #fallbackFrame}). Malformed model output
 * is cleaned up, never thrown; what the player literally typed beats a careless model ({@link #reconcile}).
 */
public final class CoraAgentLoop {
    public static final String VOICE_SPEAK_URL = "http://127.0.0.1:" + CoraServiceConfig.VOICE_PORT + "/speak";
    public static final int MAX_AGENT_STEPS = 6;
    /** The tools the models are offered (the schema's enum). */
    public static final List<String> CANONICAL_TOOLS = List.of(
            "PLACE_BLOCK", "BREAK_BLOCK", "FILL_OR_BUILD", "USE_BLOCK_OR_ITEM", "OPEN_AND_TRANSFER",
            "MOVE_TO", "FOLLOW_PLAYER", "SWITCH_FORM",
            "HELM_SET", "FIRE_BROADSIDE", "REPAIR_SHIP_HULL",
            "INTERACT_ENTITY", "RAG_AND_TASKS", "UNDO_LAST_STEP", "LEARN_CORRECTION",
            "CRAFT_ITEM", "SMELT_ITEM", "EQUIP_ITEM", "SORT_CONTAINER", "FILL_STRUCTURE", "COLLECT_DROPS", "DOCK_HOLOGRAM",
            "SCAN_BUILDING", "RUN_SCRIPT", "DEMO_RECORD", "DEFEND_AREA", "BOBBY_COMMAND", "DONE", "NONE");
    /** Tools that work on the plan itself (undo, learn): they are not steps of it. */
    static final Set<String> META_TOOLS = Set.of("UNDO_LAST_STEP", "LEARN_CORRECTION");
    /** Every tool name that is accepted: the canonical ones plus the older names (kept so saved frames and older prompts keep working). */
    public static final Set<String> ALLOWED_TOOLS = Set.of(
            "PLACE_BLOCK", "BREAK_BLOCK", "FILL_OR_BUILD", "USE_BLOCK_OR_ITEM", "OPEN_AND_TRANSFER",
            "MOVE_TO", "FOLLOW_PLAYER", "SWITCH_FORM",
            "HELM_SET", "FIRE_BROADSIDE", "REPAIR_SHIP_HULL",
            "INTERACT_ENTITY", "RAG_AND_TASKS", "UNDO_LAST_STEP", "LEARN_CORRECTION",
            "CRAFT_ITEM", "SMELT_ITEM", "EQUIP_ITEM", "SORT_CONTAINER", "FILL_STRUCTURE", "COLLECT_DROPS", "DOCK_HOLOGRAM",
            "SCAN_BUILDING", "RUN_SCRIPT", "DEMO_RECORD", "DEFEND_AREA", "BOBBY_COMMAND", "DONE", "NONE",
            "HELM_COMMAND", "USE_OR_OPEN_TARGET", "TASK_MANAGE", "SAVE_OR_SEARCH_RAG"
    );
    public static final String GEMMA_HOST = "127.0.0.1:8081";
    /** After Gemma fails to answer, ask it again only after this long (an unloaded model is not loaded a moment later). */
    private static final long GEMMA_BACKOFF_MS = 30_000L;
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    /** One loop per player at a time. */
    private static final Set<UUID> BUSY = ConcurrentHashMap.newKeySet();
    @Nullable
    private static volatile BiConsumer<String, String> speakerForTest;
    private static volatile long gemmaDownUntilMs;

    private CoraAgentLoop() {}

    public static final class ToolFrame {
        public String thought = "";
        public String mood = "IDLE_SMILE";
        public String tool = "NONE";
        public JsonObject args = new JsonObject();
        public String reply = "";
        /** The request is complete: do not ask the model for another step. */
        public boolean done = true;
        /** The harness step this frame runs as (not part of the JSON contract). */
        public transient CoraStepHarness.Step step;
    }

    // ------------------------------------------------------------------------------------------------ the JSON contracts

    private static JsonObject type(String t) {
        JsonObject o = new JsonObject();
        o.addProperty("type", t);
        return o;
    }

    private static JsonObject toolEnum() {
        JsonObject tool = type("string");
        JsonArray tools = new JsonArray();
        new TreeSet<>(CANONICAL_TOOLS).forEach(tools::add);
        tool.add("enum", tools);
        return tool;
    }

    private static JsonObject moodEnum() {
        JsonObject mood = type("string");
        JsonArray moods = new JsonArray();
        for (CoraStateMachine.Mood m : CoraStateMachine.Mood.values()) {
            moods.add(m.name());
        }
        mood.add("enum", moods);
        return mood;
    }

    private static JsonArray required(String... keys) {
        JsonArray a = new JsonArray();
        for (String k : keys) {
            a.add(k);
        }
        return a;
    }

    /** The schema Qwen :8082 is held to (llama.cpp turns it into a grammar, so every answer is a valid frame): {tool, args, reply, done} plus mood and thought. */
    public static JsonObject frameSchema() {
        JsonObject props = new JsonObject();
        props.add("thought", type("string"));
        props.add("mood", moodEnum());
        props.add("tool", toolEnum());
        props.add("args", type("object"));
        props.add("reply", type("string"));
        props.add("done", type("boolean"));
        JsonObject schema = type("object");
        schema.add("properties", props);
        schema.add("required", required("tool", "args", "reply", "done"));
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    /** The schema Gemma :8081 is held to: an ordered plan of at most {@link #MAX_AGENT_STEPS} tool steps, and what to say. */
    public static JsonObject planSchema() {
        JsonObject step = type("object");
        JsonObject stepProps = new JsonObject();
        stepProps.add("tool", toolEnum());
        stepProps.add("args", type("object"));
        stepProps.add("why", type("string"));
        step.add("properties", stepProps);
        step.add("required", required("tool", "args"));
        JsonObject plan = type("array");
        plan.add("items", step);
        plan.addProperty("maxItems", MAX_AGENT_STEPS);
        JsonObject props = new JsonObject();
        props.add("thought", type("string"));
        props.add("mood", moodEnum());
        props.add("plan", plan);
        props.add("reply", type("string"));
        JsonObject schema = type("object");
        schema.add("properties", props);
        schema.add("required", required("plan", "reply"));
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    private static final String TOOL_DOCS = "Tools: "
            + "PLACE_BLOCK {\"block_id\":\"minecraft:oak_planks\"} builds against the face the player looks at (or x,y,z / dx,dy,dz); "
            + "BREAK_BLOCK {} breaks the block the player looks at (or x,y,z / dx,dy,dz); "
            + "FILL_OR_BUILD {\"block_id\":\"minecraft:glass\",\"shape\":\"line|tower|wall|floor|box\",\"length\":4,\"width\":4,\"height\":3,\"direction\":\"north|south|east|west|up|down\",\"hollow\":false} at most 64 blocks per request; "
            + "USE_BLOCK_OR_ITEM {\"target\":\"block|item|helm|emitter\"} right-clicks the block looked at, the held item, takes the helm, or docks at the holo emitter; "
            + "OPEN_AND_TRANSFER {\"action\":\"inspect|take|deposit|equip|unequip\",\"item\":\"cobblestone\",\"count\":8,\"to\":\"player|cora\"} works with the nearest chest or barrel; add \"container\":\"last\" for the box the player used last, or \"direction\":\"PLAYER_TO_CONTAINER|CONTAINER_TO_PLAYER\"; "
            + "MOVE_TO {\"x\":0,\"y\":0,\"z\":0} or {\"target\":\"player|crosshair|emitter\"} flies you there; FOLLOW_PLAYER {} comes back to the player; "
            + "SWITCH_FORM {\"form\":\"HOLOGRAM|DRONE\"}; "
            + "HELM_SET (player at the helm; give ONLY the keys the request needs, never all of them) with keys: altitude (a number: fly to that height), "
            + "heading (north, east, south, west or degrees), turn_degrees (a number, positive = right), cruise (true or false, only if asked), "
            + "travel_blocks (a number: fly that far then stop, e.g. move 30 blocks north = travel_blocks 30 + heading north; the helm is taken for the player if nobody is at it), "
            + "level_hold (true or false, only if asked), dock (true, only if asked to dock), order (turn left, turn right, forward, reverse or stop); "
            + "FIRE_BROADSIDE {\"side\":\"port|starboard|all\"}; REPAIR_SHIP_HULL {} restores every damaged hull block; "
            + "SCAN_BUILDING {\"name\":\"hut\",\"radius\":12} (or pos1 and pos2 as [x,y,z], or \"corners\":true for the two Corner Markers the player placed: the square between them, 20 blocks tall) saves the building around the player as a script; "
            + "BOBBY_COMMAND {\"op\":\"attack|rest\",\"type\":\"wolf\"} Bobby the holo dog: attack hunts the nearest creature of that type (never a player or a tamed pet), rest puts him back in his Holo Dog Bed (NEVER DOCK_HOLOGRAM for Bobby: that is Cora's own form); "
            + "the Holo Helm is an ITEM the player right-clicks on a ship to save its block layout (people say \"hollow helm\"): you cannot use it and it does not drive anything, so answer with NONE and say so; "
            + "DEFEND_AREA {\"op\":\"start|stop\",\"radius\":16} sends Bobby as the Guardian Robot Wolf to guard the Corner Marker square (else the player's spot) and attack hostiles; RUN_SCRIPT {\"name\":\"hut\"} rebuilds it where the player looks; "
            + "DEMO_RECORD {\"op\":\"start|stop\",\"name\":\"farm\"} watches the player do a task; UNDO_LAST_STEP {} takes back your last step (also when the player says undo or wrong); "
            + "CRAFT_ITEM {\"item\":\"diamond_sword\",\"count\":1} crafts from the player's inventory; SMELT_ITEM {\"item\":\"raw_iron\",\"count\":8} loads the nearest furnace with the input and fuel; "
            + "EQUIP_ITEM {\"item\":\"iron_helmet\",\"to\":\"player|cora\"}; SORT_CONTAINER {\"container\":\"last\"}; COLLECT_DROPS {\"radius\":8} picks up dropped items; "
            + "FILL_STRUCTURE is FILL_OR_BUILD with shape wall|floor|platform|stairs|tower|box; DOCK_HOLOGRAM {} snaps you into the nearest holo emitter; "
            + "INTERACT_ENTITY {\"action\":\"interact|mount|dismount|info\",\"type\":\"villager\"}; "
            + "RAG_AND_TASKS {\"op\":\"SEARCH|SAVE|TASK_ADD|TASK_DONE|TASK_LIST\",\"text\":\"...\"}; "
            + "NONE {} for plain conversation; DONE {} when finished. ";

    /** The player never has to know keywords: they talk (typed or by voice) and she maps what they MEAN onto her tools. */
    static final String NATURAL_LANGUAGE = "The player speaks naturally and may be vague, chatty or ungrammatical: never ask for exact words, pick the tool that matches what they MEAN "
            + "(put / stash / store = OPEN_AND_TRANSFER deposit; get / grab / pull out = take; make / craft = CRAFT_ITEM; cook / smelt = SMELT_ITEM; turn / fly / head / climb = HELM_SET; "
            + "shoot / fire = FIRE_BROADSIDE; fix / mend = REPAIR_SHIP_HULL; flip / press / open / switch = USE_BLOCK_OR_ITEM; undo / wrong / no = UNDO_LAST_STEP). "
            + "\"that chest\", \"the box I used\" and \"it\" mean last_opened_container in WORLD_VIEW; \"that\" and \"there\" mean crosshair_target. Quantities such as \"a few\" or \"all\" are fine. "
            + "Describe only what WORLD_VIEW shows (airship_telemetry.platform_map lists the helm, cannons and chests on the ship): if it is not there, say you cannot see it, never guess. "
            + "Only talk (tool NONE) when nothing needs doing; never claim you did something you did not use a tool for. ";

    static final String SYSTEM_PROMPT = "You are Cora, the companion AI of an airship mod. Answer with ONE JSON object and nothing else: "
            + "{\"thought\":\"short\",\"mood\":\"IDLE_SMILE|CURIOUS|FOCUSED_SCAN|BUILDING_HYPED|PROUD|ALERT_WARNING\",\"tool\":\"TOOL\",\"args\":{},"
            + "\"reply\":\"one short sentence to say aloud\",\"done\":true}. " + NATURAL_LANGUAGE + BobbyLore.promptSection() + TOOL_DOCS
            + "Set done=true when the request is complete (usually right after one tool). After a TOOL_RESULT you may use another tool (done=false) or answer DONE. "
            + "When a PLAN is given, carry it out in order, one tool per answer, with exactly its tool and args (change them only if a TOOL_RESULT says Blocked).";

    static final String PLAN_PROMPT = "You are Cora's planner, the thinking half of an airship mod's companion AI. Look at WORLD_VIEW (where the player is, what they look at, the ship, "
            + "your tasks and recent actions) and the REQUEST, then answer with ONE JSON object and nothing else: "
            + "{\"thought\":\"how you reasoned\",\"mood\":\"CURIOUS\",\"plan\":[{\"tool\":\"TOOL\",\"args\":{},\"why\":\"short\"}],\"reply\":\"one short sentence to say aloud\"}. "
            + "Give the SHORTEST ordered plan of at most " + MAX_AGENT_STEPS + " steps that fulfils the request; an empty plan with a helpful reply when it only needs talking or looking. "
            + "A fast executor will carry out each step exactly as written, so be concrete: real block ids, real numbers, in the right order. " + NATURAL_LANGUAGE + TOOL_DOCS;

    /** One Qwen request: the rules, the world view and the player's line (with Gemma's plan when there is one), the steps so far, and the schema that forces a valid frame. */
    public static String buildRequest(String worldView, String userText, JsonArray history, @Nullable JsonArray plan) {
        JsonObject body = new JsonObject();
        body.addProperty("model", CoraServiceConfig.BRAIN_MODEL_NAME);
        body.addProperty("temperature", 0.2);
        body.addProperty("max_tokens", 400);
        body.add("response_format", schemaFormat("cora_tool_frame", frameSchema()));
        JsonObject kwargs = new JsonObject();
        kwargs.addProperty("enable_thinking", false);              // Qwen3: answer, do not deliberate
        body.add("chat_template_kwargs", kwargs);
        JsonArray messages = new JsonArray();
        messages.add(message("system", SYSTEM_PROMPT));
        String user = "WORLD_VIEW: " + worldView + "\nREQUEST: " + userText;
        if (plan != null && plan.size() > 0) {
            user += "\nPLAN (from the planner, " + plan.size() + " steps, carry it out in order, one tool per answer): " + plan;
        }
        messages.add(message("user", user));
        messages.addAll(history);
        body.add("messages", messages);
        return body.toString();
    }

    public static String buildRequest(String worldView, String userText, JsonArray history) {
        return buildRequest(worldView, userText, history, null);
    }

    /**
     * One Gemma request. Gemma's chat template has no system role, so with {@code foldSystem} the rules are folded into the one user message
     * (the default for :8081); the answer is held to {@link #planSchema()}.
     */
    public static String buildPlanRequest(String worldView, String userText, boolean foldSystem) {
        JsonObject body = new JsonObject();
        body.addProperty("model", "gemma-4-e4b-it");
        body.addProperty("temperature", 0.3);
        body.addProperty("max_tokens", 900);
        body.add("response_format", schemaFormat("cora_plan", planSchema()));
        String task = "WORLD_VIEW: " + worldView + "\nREQUEST: " + userText;
        JsonArray messages = new JsonArray();
        if (foldSystem) {
            messages.add(message("user", PLAN_PROMPT + "\n\n" + task));
        } else {
            messages.add(message("system", PLAN_PROMPT));
            messages.add(message("user", task));
        }
        body.add("messages", messages);
        return body.toString();
    }

    private static JsonObject schemaFormat(String name, JsonObject schema) {
        JsonObject wrap = new JsonObject();
        wrap.addProperty("name", name);
        wrap.addProperty("strict", true);
        wrap.add("schema", schema);
        JsonObject format = new JsonObject();
        format.addProperty("type", "json_schema");
        format.add("json_schema", wrap);
        return format;
    }

    private static JsonObject message(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        m.addProperty("content", content);
        return m;
    }

    // ------------------------------------------------------------------------------------------------ tolerant parsing

    static String normalizeTool(String raw) {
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
        f.thought = asText(o.has("thought") ? o.get("thought") : o.get("why"));
        f.mood = CoraActionRouter.normalizeMood(asText(o.get("mood"))).name();
        f.reply = asText(o.get("reply"));
        String tool = normalizeTool(asText(o.get("tool")));
        if (tool.isEmpty()) {                                       // the older slot frame: {mood, reply, action_op, payload}
            tool = CoraActionRouter.normalizeOp(asText(o.get("action_op")));
        }
        f.tool = ALLOWED_TOOLS.contains(tool) || CoraActionRouter.ALLOWED_OPS.contains(tool) ? tool : "NONE";
        if (f.tool.equals("NONE") && !tool.isEmpty() && !tool.equals("NONE")) {
            CoraSessions.missing(tool, "the model asked for a tool Cora does not have: " + o);
        }
        JsonElement args = o.get("args");
        if (args != null && args.isJsonObject()) {
            f.args = trimKeys(args.getAsJsonObject());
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

    /** A copy of the object whose keys have no stray spaces or case (small models write {" altitude": 100}). */
    static JsonObject trimKeys(JsonObject in) {
        JsonObject out = new JsonObject();
        in.entrySet().forEach(e -> out.add(e.getKey().trim(), e.getValue()));
        return out;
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

    /** What Gemma planned: the ordered steps (unknown tools dropped, at most {@link #MAX_AGENT_STEPS}) and what to say. */
    public static final class Plan {
        public final List<ToolFrame> steps = new ArrayList<>();
        public String reply = "";
        public String thought = "";
        public String mood = "CURIOUS";

        /** The plan as it is handed to Qwen: [{tool, args, why}, ...]. */
        public JsonArray toJson() {
            JsonArray a = new JsonArray();
            for (ToolFrame f : steps) {
                JsonObject s = new JsonObject();
                s.addProperty("tool", f.tool);
                s.add("args", f.args);
                s.addProperty("why", f.thought);
                a.add(s);
            }
            return a;
        }
    }

    /** A plan from Gemma's text, or null when it holds no JSON object. Never throws. */
    @Nullable
    public static Plan parsePlan(String content) {
        JsonObject o = CoraMuleBridge.firstJsonObject(CoraMuleBridge.cleanModelText(content));
        if (o == null) {
            return null;
        }
        Plan plan = new Plan();
        plan.reply = asText(o.get("reply"));
        plan.thought = asText(o.get("thought"));
        plan.mood = CoraActionRouter.normalizeMood(asText(o.get("mood"))).name();
        JsonElement steps = o.has("plan") ? o.get("plan") : o.get("steps");
        if (steps != null && steps.isJsonArray()) {
            for (JsonElement e : steps.getAsJsonArray()) {
                if (e.isJsonObject() && plan.steps.size() < MAX_AGENT_STEPS) {
                    ToolFrame f = fromJson(e.getAsJsonObject());
                    if (!f.tool.equals("NONE") && !f.tool.equals("DONE")) {
                        f.done = false;
                        plan.steps.add(f);
                    }
                }
            }
        }
        return plan;
    }

    // ------------------------------------------------------------------------------------------------ routing: who thinks

    private static final Pattern MULTI_STEP = Pattern.compile("\\b(and then|then|after that|afterwards|first|next|finally|once you|before you|and also)\\b");
    private static final Pattern SPATIAL = Pattern.compile("\\b(around|behind|in front|next to|nearest|closest|nearby|above|below|across|over there|look|see|scan|survey|where|what's|what is|which|find|inspect)\\b");
    private static final Pattern BIG_BUILD = Pattern.compile("\\b(build|construct|make|create)\\b.*\\b(house|hut|shelter|tower|bridge|platform|wall|stairs|room|fort|dock|pier|base|structure)\\b");

    /** Complex, multi-step or spatial / perception requests go to Gemma for a plan; short direct commands go straight to Qwen. */
    public static boolean needsPlanning(String userText) {
        String m = userText.toLowerCase(Locale.ROOT).trim();
        if (m.isEmpty()) {
            return false;
        }
        int words = m.split("\\s+").length;
        return words >= 14 || MULTI_STEP.matcher(m).find() || SPATIAL.matcher(m).find() || BIG_BUILD.matcher(m).find();
    }

    private static boolean gemmaWanted() {
        return !"off".equalsIgnoreCase(System.getProperty("forge.cora.gemma", "on")) && System.currentTimeMillis() >= gemmaDownUntilMs;
    }

    /** For tests: forget that Gemma was down. */
    public static void resetGemmaForTest() {
        gemmaDownUntilMs = 0L;
    }

    // ------------------------------------------------------------------------------------------------ fallback intent parser

    private static final Pattern COORDS = Pattern.compile("(-?\\d+(?:\\.\\d+)?)[ ,]+(-?\\d+(?:\\.\\d+)?)[ ,]+(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern NUMBER = Pattern.compile("(\\d+)");
    private static final Set<String> FILLER = Set.of("a", "an", "the", "block", "blocks", "please", "some", "here", "there", "in", "front", "of", "me",
            "it", "down", "up", "that", "this", "cora", "now", "for", "my", "us", "tower", "wall", "floor", "line");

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
     * Turns an obvious command into a tool frame without the model: place / build, break, fire, helm orders, come here / follow / go to x y z, hologram or
     * drone form, open, repair. Returns null for anything that is not clearly a command (that is conversation, and conversation needs the brain).
     */
    @Nullable
    public static ToolFrame fallbackFrame(String userText) {
        if (userText == null || userText.isBlank()) {
            return null;
        }
        String m = userText.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "");
        String firstWord = m.contains(" ") ? m.substring(0, m.indexOf(' ')) : m;
        ToolFrame memory = memoryFrame(userText);
        if (memory != null) {
            return memory;
        }
        ToolFrame inventory = inventoryIntent(userText);
        if (inventory != null) {
            return inventory;
        }
        if (Set.of("build", "make", "place", "put").contains(firstWord)) {
            String shape = m.contains("tower") ? "tower" : m.contains("wall") ? "wall" : m.contains("floor") ? "floor" : null;
            String block = blockFromWords(m.substring(firstWord.length()));
            if (block == null) {
                return null;
            }
            if (shape != null) {
                Matcher n = NUMBER.matcher(m);
                int first = n.find() ? Integer.parseInt(n.group(1)) : 0;
                ToolFrame f = frame("FILL_OR_BUILD", "Building a " + shape + ".", "block_id", block, "shape", shape);
                switch (shape) {
                    case "tower" -> f.args.addProperty("height", first > 0 ? Math.min(first, 64) : 5);
                    case "wall" -> {
                        f.args.addProperty("length", first > 0 ? Math.min(first, 64) : 5);
                        f.args.addProperty("height", 3);
                    }
                    default -> {
                        f.args.addProperty("length", first > 0 ? Math.min(first, 8) : 4);
                        f.args.addProperty("width", first > 0 ? Math.min(first, 8) : 4);
                    }
                }
                return f;
            }
            return Set.of("place", "put").contains(firstWord) ? frame("PLACE_BLOCK", "Placing " + block.replace("minecraft:", "") + ".", "block_id", block) : null;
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
            if (m.contains("emitter")) {
                return frame("MOVE_TO", "On my way.", "target", "emitter");
            }
        }
        if (m.equals("follow me") || m.equals("follow") || m.startsWith("follow me")) {
            return frame("FOLLOW_PLAYER", "Following you.");
        }
        if (m.contains("come here") || m.contains("come to me")) {
            return frame("MOVE_TO", "Coming.", "target", "player");
        }
        if (m.startsWith("repair")) {
            return frame("REPAIR_SHIP_HULL", "Looking at the hull.");
        }
        if (m.startsWith("open ") || m.startsWith("use ") || m.startsWith("flip ") || m.startsWith("press ")) {
            return frame("USE_BLOCK_OR_ITEM", "Trying it.", "target", "block");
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

    private static final Pattern MOUNT = Pattern.compile("\\b(hop on|get on|climb on|climb onto|ride|mount|saddle up)\\b");
    private static final Pattern EQUIP = Pattern.compile("^(equip|wear|put on|put the|hold)\\b");
    private static final Set<String> COMPASS_WORDS = Set.of("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest");
    private static final Set<String> ITEM_STOP = Set.of("equip", "wear", "put", "on", "hold", "have", "give", "cora", "to", "with", "your", "yourself", "the", "a", "an", "my", "me", "please");

    /** An unprompted state change is never executed: the helm's cruise, dock and level hold, and its compass heading, need the player's own words. */
    public static void sanitize(ToolFrame frame, String userText) {
        frame.args = trimKeys(frame.args);
        if (frame.tool.equals("HELM_SET") || frame.tool.equals("HELM_COMMAND")) {
            String m = userText.toLowerCase(Locale.ROOT);
            if (!m.contains("cruise")) {
                frame.args.remove("cruise");                       // cruise sends the ship off at full speed, hands free
            }
            if (!m.contains("dock") && !m.contains("land")) {
                frame.args.remove("dock");                         // dock puts the whole hull back into the world where it floats
            }
            if (!m.contains("level") && !m.contains("hold")) {
                frame.args.remove("level_hold");
            }
            boolean namesHeading = m.contains("heading") || m.contains("bearing") || m.contains("course") || java.util.Arrays.stream(m.split("[^a-z]+")).anyMatch(COMPASS_WORDS::contains);
            if (!namesHeading) {
                frame.args.remove("heading");
            }
            // "move 30 blocks north": the number of blocks and the compass word the player said beat whatever the model wrote (it likes to echo the current heading)
            Matcher dist = Pattern.compile("\\b(?:move|fly|go|travel|sail|head|cruise|push)\\b[^0-9]{0,24}?(\\d{1,4})\\s*(?:blocks?|meters?|metres?)").matcher(m);
            if (dist.find()) {
                frame.args.addProperty("travel_blocks", Integer.parseInt(dist.group(1)));
                frame.args.remove("cruise");
                for (String w : m.split("[^a-z]+")) {
                    if (COMPASS_WORDS.contains(w)) {
                        frame.args.addProperty("heading", w);
                        break;
                    }
                }
            } else if (frame.args.has("travel_blocks") && !m.matches(".*\\d.*")) {
                frame.args.remove("travel_blocks");                // no number was said: never guess a distance
            }
            if (frame.args.has("turn_degrees")) {                  // the words beat the sign: "to port" is negative whatever number the model wrote
                try {
                    int degrees = (int) Math.round(Math.abs(frame.args.get("turn_degrees").getAsDouble()));
                    boolean left = m.contains("port") || m.contains("left");
                    boolean right = m.contains("starboard") || m.contains("right");
                    frame.args.addProperty("turn_degrees", left && !right ? -degrees : right && !left ? degrees : frame.args.get("turn_degrees").getAsInt());
                } catch (RuntimeException ignored) {
                    frame.args.remove("turn_degrees");             // not a number: never guess a turn
                }
            }
        }
    }

    /** "remember ...", "save ...", "add a task to ...", "finish task T1", "list my tasks": the memory commands (null for anything else). */
    @Nullable
    static ToolFrame memoryFrame(String userText) {
        String m = userText.trim().replaceAll("[.!?]+$", "").replaceAll("(?i)^(hey |ok |okay )?(cora[ ,]+)?(please )?", "");
        String lower = m.toLowerCase(Locale.ROOT);
        Matcher remember = Pattern.compile("^(remember|save|note|write down|keep in mind)\\b[ :,]*(that )?(.+)$", Pattern.CASE_INSENSITIVE).matcher(m);
        if (remember.find() && !remember.group(3).isBlank()) {
            return frame("RAG_AND_TASKS", "I will remember that.", "op", "SAVE", "text", remember.group(3).strip());
        }
        Matcher add = Pattern.compile("^(add|create|set|make)( a| another)? (new )?task( to| for|:)?\\s*(.+)$", Pattern.CASE_INSENSITIVE).matcher(m);
        if (add.find() && !add.group(5).isBlank()) {
            return frame("RAG_AND_TASKS", "Task added.", "op", "TASK_ADD", "goal", add.group(5).strip());
        }
        Matcher done = Pattern.compile("^(finish|complete|close|mark)( task)? (t\\d+)\\b", Pattern.CASE_INSENSITIVE).matcher(m);
        if (done.find()) {
            return frame("RAG_AND_TASKS", "Task done.", "op", "TASK_DONE", "goal", done.group(3).toUpperCase(Locale.ROOT));
        }
        if (lower.startsWith("list") && lower.contains("task") || lower.contains("what are my tasks") || lower.contains("what tasks")) {
            return frame("RAG_AND_TASKS", "Here are your tasks.", "op", "TASK_LIST");
        }
        return null;
    }

    /** The item a player named ("iron helmet" -> minecraft:iron_helmet), or null. */
    @Nullable
    static String namedItem(String userText) {
        List<String> tokens = new ArrayList<>();
        for (String t : userText.toLowerCase(Locale.ROOT).split("[^a-z0-9_:]+")) {
            if (!t.isEmpty() && !ITEM_STOP.contains(t)) {
                tokens.add(t);
            }
        }
        for (int i = 0; i < tokens.size(); i++) {
            if (i + 1 < tokens.size() && knownItem(tokens.get(i) + "_" + tokens.get(i + 1))) {
                return "minecraft:" + tokens.get(i) + "_" + tokens.get(i + 1);
            }
            if (knownItem(tokens.get(i))) {
                return tokens.get(i).contains(":") ? tokens.get(i) : "minecraft:" + tokens.get(i);
            }
        }
        return null;
    }

    private static boolean knownItem(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id.contains(":") ? id : "minecraft:" + id);
        return rl != null && BuiltInRegistries.ITEM.containsKey(rl) && !"minecraft:air".equals(rl.toString());
    }

    /** A creature named in the line ("that horse" -> horse), or "" (the nearest one is used). */
    static String namedEntity(String userText) {
        for (String t : userText.toLowerCase(Locale.ROOT).split("[^a-z0-9_]+")) {
            if (t.length() > 2 && BuiltInRegistries.ENTITY_TYPE.containsKey(ResourceLocation.withDefaultNamespace(t))) {
                return t;
            }
        }
        return "";
    }

    private static final Pattern CRAFT = Pattern.compile("^(?:craft|make|create)\\s+(?:me\\s+)?(?:(\\d+)\\s+)?(?:a\\s+|an\\s+|some\\s+|the\\s+)?([a-z_ ]+?)(?:\\s+(?:for me|please|from .*))?$");
    private static final Pattern SMELT = Pattern.compile("^(?:smelt|cook|bake)\\s+(?:(\\d+|all)\\s+)?(?:of\\s+)?(?:my\\s+|the\\s+)?([a-z_ ]+?)(?:\\s+(?:in|with|using|for me|please).*)?$");

    /** Crafting, smelting, sorting, collecting and docking in plain words, or null. Used when the model gave no tool (or no JSON at all). */
    @Nullable
    static ToolFrame inventoryIntent(String userText) {
        String m = userText.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "").trim();
        Matcher c = CRAFT.matcher(m);
        if (c.find() && CoraInventoryTools.resolveItem(c.group(2)) != null) {
            ToolFrame f = frame("CRAFT_ITEM", "Crafting.", "item", CoraInventoryTools.id(CoraInventoryTools.resolveItem(c.group(2))));
            f.args.addProperty("count", c.group(1) == null ? 1 : Integer.parseInt(c.group(1)));
            return f;
        }
        Matcher sm = SMELT.matcher(m);
        if (sm.find() && CoraInventoryTools.resolveItem(sm.group(2)) != null) {
            ToolFrame f = frame("SMELT_ITEM", "Smelting.", "item", CoraInventoryTools.id(CoraInventoryTools.resolveItem(sm.group(2))));
            f.args.addProperty("count", sm.group(1) == null || sm.group(1).equals("all") ? 64 : Integer.parseInt(sm.group(1)));
            return f;
        }
        if (m.matches("^(?:copy|scan|capture|save|record)\s+(?:this|the|that|my)\s+(?:area|square|plot|region)(?:\s+(?:as|called|named)\s+([a-z0-9_ -]+))?$")) {
            Matcher nm = Pattern.compile("(?:as|called|named)\s+([a-z0-9_ -]+)$").matcher(m);
            ToolFrame f = frame("SCAN_BUILDING", "Copying the area.", "name", nm.find() ? nm.group(1).trim().replace(' ', '_') : "area");
            f.args.addProperty("corners", true);
            return f;
        }
        if (m.matches(".*\\b(?:holl?ow|holo)[ -]?helm\\b.*") && !m.matches(".*\\b(?:scan|save|capture|blueprint)\\b.*")) {
            return frame("NONE", "The Holo Helm is an item you right-click on a ship's hull to save its block layout; it does not fly anything. To fly, sit at the Helm block, or ask me to move the ship once it is launched.");
        }
        if (m.matches(".*\\bbobby\\b.*\\b(?:back in|into|to|in) (?:his |the )?(?:holo )?(?:dog )?bed\\b.*|.*\\b(?:put|send|tuck|tell) bobby\\b.*\\b(?:bed|sleep|rest)\\b.*")) {
            return frame("BOBBY_COMMAND", "Bobby, to bed.", "op", "rest");
        }
        if (m.matches(".*\\bbobby\\b.*\\b(?:attack|kill|fight|bite|chase|get rid of|deal with)\\b.*|.*\\b(?:attack|kill|get rid of|chase)\\b.*\\bwith bobby\\b.*")) {
            return frame("BOBBY_COMMAND", "Bobby, go!", "op", "attack", "type", namedEntity(m));
        }
        if (m.matches("^(?:defend|guard|protect|watch)\s+(?:this|the|that|my)\s+(?:area|square|plot|place|base|camp|spot)$")) {
            ToolFrame f = frame("DEFEND_AREA", "Bobby, guard!", "op", "start");
            return f;
        }
        if (m.matches("^(?:stop (?:defending|guarding)|stand down|at ease)(?:\s+.*)?$")) {
            return frame("DEFEND_AREA", "Bobby, stand down.", "op", "stop");
        }
        Matcher scan = Pattern.compile("^(?:scan|capture|save|copy|record|export)\\s+(?:this|the|that|my)?\\s*(?:building|house|structure|build|base|ship)?\\s*(?:as|called|named)?\\s*([a-z0-9_ -]*)$").matcher(m);
        if (scan.matches() && m.matches(".*(building|house|structure|build|base|scan).*")) {
            return frame("SCAN_BUILDING", "Scanning.", "name", scan.group(1).trim().isEmpty() ? "building" : scan.group(1).trim().replace(' ', '_'));
        }
        Matcher run = Pattern.compile("^(?:build|rebuild|run|replay|place)\\s+(?:the\\s+)?(?:script\\s+)?([a-z0-9_-]+)\\s+(?:here|there|again|at (?:my|the) crosshair)$").matcher(m);
        if (run.matches() && java.nio.file.Files.isRegularFile(CoraScripts.scriptsDir().resolve(CoraScripts.safeName(run.group(1)) + ".json"))) {
            return frame("RUN_SCRIPT", "Building it.", "name", run.group(1));
        }
        Matcher demo = Pattern.compile("^(?:watch me|start recording|record(?: a)? demo(?:nstration)?|learn from me)(?:.*(?:called|named|as)\\s+([a-z0-9_ -]+))?.*$").matcher(m);
        if (demo.matches()) {
            return frame("DEMO_RECORD", "Watching.", "op", "start", "name", demo.group(1) == null ? "demo" : demo.group(1).trim().replace(' ', '_'));
        }
        if (m.matches("^(stop|end|finish|save)\\s+(recording|the demo|the demonstration|watching).*")) {
            return frame("DEMO_RECORD", "Saved.", "op", "stop", "name", "demo");
        }
        if (m.matches("^(sort|organi[sz]e|tidy)\\b.*(chest|box|barrel|container).*")) {
            return frame("SORT_CONTAINER", "Sorting.", "container", m.contains("last") || m.contains("used") ? "last" : "");
        }
        if (m.matches("^(collect|pick up|gather|grab)\\b.*(drops?|items?|loot).*")) {
            return frame("COLLECT_DROPS", "Collecting.");
        }
        if (m.matches("^(dock|go|move)\\b.*(hologram|emitter)\\b.*") && !m.contains("ship")) {
            return frame("DOCK_HOLOGRAM", "Docking.");
        }
        return null;
    }

    private static final Pattern PUT_VERB = Pattern.compile("^(?:cora[ ,]+)?(?:please )?(put|store|deposit|stash|place|drop|move)\\b.*\\b(in|into|inside|to|in to)\\b.*");
    private static final Pattern TAKE_VERB = Pattern.compile("^(?:cora[ ,]+)?(?:please )?(take|get|grab|withdraw|fetch|pull|remove)\\b.*\\b(from|out of|out)\\b.*");

    /**
     * A small model sometimes ignores half of the request ("go to 100 70 -20" -> {target: player}, "a tower of glass" -> oak planks). What the player
     * literally typed wins: coordinates they gave fill a MOVE_TO that lacks them, and a block they named replaces the model's block.
     */
    public static void reconcile(ToolFrame frame, String userText) {
        String lower = userText.toLowerCase(Locale.ROOT).trim();
        boolean looseTool = frame.tool.equals("NONE") || frame.tool.equals("USE_BLOCK_OR_ITEM") || frame.tool.equals("USE_OR_OPEN_TARGET");
        ToolFrame area = inventoryIntent(userText);                  // "copy this area" / "defend this area" are exact commands whatever tool the model picked
        if (area != null && (area.tool.equals("DEFEND_AREA") || area.tool.equals("BOBBY_COMMAND")
                || (area.tool.equals("NONE") && lower.matches(".*\\b(?:holl?ow|holo)[ -]?helm\\b.*")) || (area.tool.equals("SCAN_BUILDING") && area.args.has("corners")))) {
            frame.reply = area.reply;
            frame.tool = area.tool;
            frame.args = area.args;
            return;
        }
        if (frame.tool.equals("NONE")) {
            ToolFrame action = inventoryIntent(userText);             // "craft a diamond sword" is a command, not a reply (a 4B model answers "done" without doing it)
            if (action != null) {
                frame.tool = action.tool;
                frame.args = action.args;
                return;
            }
            ToolFrame memory = memoryFrame(userText);                // "remember that ..." is a command, whatever the model made of it
            if (memory != null) {
                frame.tool = memory.tool;
                frame.args = memory.args;
                return;
            }
        }
        if (looseTool && MOUNT.matcher(lower).find() && !lower.contains("ship") && !lower.contains("helm")) {
            frame.tool = "INTERACT_ENTITY";                          // "hop on that horse": a creature, not a block
            frame.args = new JsonObject();
            frame.args.addProperty("action", "mount");
            String type = namedEntity(lower);
            if (!type.isEmpty()) {
                frame.args.addProperty("type", type);
            }
            return;
        }
        if ((looseTool || frame.tool.equals("OPEN_AND_TRANSFER")) && EQUIP.matcher(lower).find()) {
            String item = namedItem(lower);
            if (item != null) {
                frame.tool = "OPEN_AND_TRANSFER";                    // "equip the iron helmet": an item, not the helm
                frame.args = new JsonObject();
                frame.args.addProperty("action", "equip");
                frame.args.addProperty("item", item);
                frame.args.addProperty("to", lower.contains("cora") || lower.contains("yourself") ? "cora" : "player");
                return;
            }
        }
        if (frame.tool.equals("OPEN_AND_TRANSFER") && !EQUIP.matcher(lower).find()) {
            String act = CoraWorldExecutor.text(frame.args, "action").toLowerCase(Locale.ROOT);
            if (act.isEmpty() || act.equals("take") || act.equals("deposit") || act.equals("inspect")) {   // the verb the player used decides the direction, not the model
                if (PUT_VERB.matcher(lower).find() && !lower.contains("from the") ) {
                    frame.args.addProperty("action", "deposit");
                    frame.args.addProperty("direction", "PLAYER_TO_CONTAINER");
                } else if (TAKE_VERB.matcher(lower).find()) {
                    frame.args.addProperty("action", "take");
                    frame.args.addProperty("direction", "CONTAINER_TO_PLAYER");
                }
            }
            boolean pointed = frame.args.has("x") || frame.args.has("container");
            if (!pointed && (lower.contains("used last") || lower.contains("last chest") || lower.contains("last box") || lower.contains("that chest") || lower.contains("that box"))) {
                frame.args.addProperty("container", "last");
            }
        }
        if (frame.tool.equals("PLACE_BLOCK") || frame.tool.equals("FILL_OR_BUILD")) {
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

    /** BOBBY_COMMAND: {@code op} attack (nearest {@code type}) or rest (back to the bed). */
    private static String bobbyCommand(@Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player";
        }
        return switch (CoraWorldExecutor.text(args, "op").toLowerCase(Locale.ROOT)) {
            case "rest", "bed", "sleep" -> BobbyManager.sendToBed(player);
            case "attack", "kill", "fight" -> BobbyManager.attackTarget(player, CoraWorldExecutor.text(args, "type"));
            default -> "Blocked: Bobby can attack or rest";
        };
    }

    /** DEFEND_AREA: Bobby guards the Corner Marker square (post = its centre, radius covers it), else the player's own spot. */
    private static String defendArea(@Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player";
        }
        if ("stop".equalsIgnoreCase(CoraWorldExecutor.text(args, "op"))) {
            return BobbyManager.standDown(player);
        }
        BlockPos post = player.blockPosition();
        int radius = Math.max(4, Math.min(48, CoraWorldExecutor.intArg(args, "radius", 16)));
        BlockPos[] marked = com.nkaralus.airship.item.CornerMarkerItem.cornersOf(player);
        if (marked != null) {
            post = new BlockPos((marked[0].getX() + marked[1].getX()) / 2, Math.min(marked[0].getY(), marked[1].getY()) + 1, (marked[0].getZ() + marked[1].getZ()) / 2);
            radius = Math.max(4, Math.min(48, (int) Math.ceil(Math.hypot(Math.abs(marked[0].getX() - marked[1].getX()), Math.abs(marked[0].getZ() - marked[1].getZ())) / 2.0) + 2));
        }
        String line = BobbyManager.defendArea(player, post, radius);
        return marked == null && line.startsWith("Bobby is on guard") ? line + "; no Corner Markers are placed, so he guards where you stand (place two to mark the area)" : line;
    }

    /** SCAN_BUILDING: the box {@code pos1}/{@code pos2}, else {@code radius} (default 12) around the player, saved as a script and a structure. */
    private static String scanBuilding(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player";
        }
        String name = CoraWorldExecutor.text(args, "name");
        int r = Math.max(1, Math.min(48, CoraWorldExecutor.intArg(args, "radius", 12)));
        BlockPos center = player.blockPosition();
        BlockPos p1 = center.offset(-r, -r, -r);
        BlockPos p2 = center.offset(r, r, r);
        if (args.has("pos1") && args.has("pos2") && args.get("pos1").isJsonArray() && args.get("pos2").isJsonArray()
                && args.getAsJsonArray("pos1").size() >= 3 && args.getAsJsonArray("pos2").size() >= 3) {
            try {
                var a = args.getAsJsonArray("pos1");
                var b = args.getAsJsonArray("pos2");
                p1 = new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
                p2 = new BlockPos(b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt());
            } catch (RuntimeException e) {
                return "Blocked: pos1 and pos2 must be [x, y, z] numbers";
            }
        }
        boolean autoAnchored = false;
        if (args.has("corners") && args.get("corners").getAsBoolean()) {
            BlockPos[] marked = com.nkaralus.airship.item.CornerMarkerItem.cornersOf(player);
            if (marked == null) {                                 // no markers: copy the 24x24 square around the player, 20 tall, and say so
                BlockPos at = player.blockPosition();
                marked = new BlockPos[]{at.offset(-12, -1, -12), at.offset(12, -1, 12)};
                autoAnchored = true;
            }
            p1 = new BlockPos(Math.min(marked[0].getX(), marked[1].getX()), Math.min(marked[0].getY(), marked[1].getY()), Math.min(marked[0].getZ(), marked[1].getZ()));
            p2 = new BlockPos(Math.max(marked[0].getX(), marked[1].getX()), p1.getY() + CornerMarkerCapture.DEFAULT_HEIGHT - 1, Math.max(marked[0].getZ(), marked[1].getZ()));
        }
        try {
            CoraScripts.Scan scan = CoraScripts.scan(level, name.isEmpty() ? "building" : name, p1, p2);
            if (scan.blocks() == 0) {
                return "Blocked: there are no blocks within " + r + " blocks of you";
            }
            return "Scanned " + scan.blocks() + " blocks as " + scan.name() + " (" + CoraScripts.paletteSummary(scan.palette(), 4) + ") -> " + scan.script()
                    + (scan.structure() != null ? " and " + scan.structure() : "") + "; say \"build " + scan.name() + " here\" to rebuild it"
                    + (autoAnchored ? ". You had no Corner Markers placed, so I copied the 25x25 square around you, 20 tall; place two Corner Markers (right-click a block with each) to choose the exact corners" : "");
        } catch (IllegalArgumentException | java.io.IOException e) {
            return "Blocked: " + e.getMessage();
        }
    }

    /** DEMO_RECORD {@code op} start | stop, {@code name}: "watch me" records what the player does (open, place, break) until stopped, then saves {@code demo_<name>.json}. */
    private static String demoRecord(JsonObject args) {
        String op = CoraWorldExecutor.text(args, "op").toLowerCase(Locale.ROOT);
        CoraDemoRecorder rec = CoraDemoRecorder.shared();
        if (op.startsWith("stop") || op.equals("save") || op.equals("end")) {
            if (!rec.isRecording()) {
                return "Blocked: I am not recording a demonstration";
            }
            String name = CoraWorldExecutor.text(args, "name");
            int steps = rec.size();
            try {
                java.nio.file.Path out = rec.saveScript("demo_" + CoraScripts.safeName(name.isEmpty() ? "demo" : name), CoraScripts.scriptsDir());
                return "Saved the demonstration (" + steps + " steps) to " + out;
            } catch (java.io.IOException e) {
                return "Blocked: could not save the demonstration (" + e.getMessage() + ")";
            }
        }
        if (rec.isRecording()) {
            return "Blocked: already watching you (say stop recording to save it)";
        }
        rec.startRecording();
        return "Watching: do the task once (open chests, place and break blocks), then say stop recording";
    }

    // ------------------------------------------------------------------------------------------------ lessons (Mule RAG, source cora-lessons)

    /** The body saved to Mule: Cora's mind, channel house_rule, source cora-lessons, body "[cora-lessons] {json}". */
    public static String lessonPayload(CoraContextWindow.Lesson lesson) {
        JsonObject body = new JsonObject();
        body.addProperty("channel", "house_rule");
        body.addProperty("body", "[cora-lessons] " + GSON.toJson(lesson));
        body.addProperty("source", "cora-lessons");
        body.addProperty("importance", 2.0);
        return body.toString();
    }

    /** Saves a lesson to Mule RAG namespace cora-lessons (async; false when Mule is not there). */
    public static CompletableFuture<Boolean> saveLesson(CoraContextWindow.Lesson lesson) {
        return rag.save("[cora-lessons] " + GSON.toJson(lesson));
    }

    /** What Mule RAG remembers as lessons for this request: one sentence each, best keyword match first. Empty when Mule is offline. */
    public static CompletableFuture<List<String>> searchLessons(String request) {
        return rag.search("cora-lessons").handle((summary, err) -> err != null || summary == null ? List.<String>of() : lessonsFromSummary(summary, request));
    }

    /** Lessons carried in a RAG summary line ("[cora-lessons] {json}" fragments), ranked by shared words with the request. */
    static List<String> lessonsFromSummary(String summary, String request) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\[cora-lessons\\]\\s*(\\{.*?\\})").matcher(summary);
        while (m.find() && out.size() < CoraCorrection.LESSONS_PER_PROMPT) {
            try {
                CoraContextWindow.Lesson l = GSON.fromJson(m.group(1), CoraContextWindow.Lesson.class);
                if (l != null && l.corrected_rule != null && !l.corrected_rule.isBlank()) {
                    out.add(l.asSentence());
                }
            } catch (RuntimeException ignored) {
                // a lesson that does not parse is skipped
            }
        }
        return out;
    }

    /** LEARN_CORRECTION: the model records a rule itself ({"wrong_action":..., "corrected_rule":...}). */
    private static String learn(ToolFrame frame, CoraContextWindow ctx, @Nullable ServerPlayer player) {
        String rule = CoraWorldExecutor.text(frame.args, "corrected_rule");
        if (rule.isBlank()) {
            return "Blocked: a lesson needs a corrected_rule";
        }
        UUID key = player != null ? player.getUUID() : new UUID(0L, 0L);
        CoraContextWindow.Lesson lesson = new CoraContextWindow.Lesson(ctx.state(key).last_request, CoraWorldExecutor.text(frame.args, "wrong_action"), rule, 0);
        ctx.addLesson(lesson);
        saveLesson(lesson);
        return "Learned: " + lesson.asSentence();
    }

    /**
     * An obvious multi-step command without the model: "put the diamonds from my inventory in the box I used last" is two steps, fly to that box, then
     * transfer into it. Returns one frame (or none) for everything else: fallbackFrame covers those.
     */
    public static List<ToolFrame> fallbackPlan(String userText, ServerLevel level, @Nullable ServerPlayer player) {
        if (userText == null || userText.isBlank()) {
            return List.of();
        }
        String m = userText.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "");
        boolean last = m.contains("box i used") || m.contains("chest i used") || m.contains("used last") || m.contains("that chest") || m.contains("that box")
                || m.contains("last chest") || m.contains("last box") || m.contains("last container");
        Matcher mv = Pattern.compile("^(put|store|move|drop|deposit|take|get|grab|bring)\\s+(?:(\\d+|all)\\s+)?(?:of\\s+)?(?:the\\s+|my\\s+)?([a-z_ ]+?)\\s+(?:from|in|into|to|out of)\\b.*").matcher(m);
        if (!last || !mv.find()) {
            return List.of();
        }
        boolean take = Set.of("take", "get", "grab", "bring").contains(mv.group(1)) || m.contains("out of") || m.contains("from the box") || m.contains("from that");
        String item = mv.group(3).trim().replaceAll("\\b(items?|stuff|things|inventory)\\b", "").trim();
        String id = blockFromWords(item);
        String itemId = id != null ? id : (item.contains(":") ? item : "minecraft:" + item.replace(' ', '_').replaceAll("s$", ""));
        if (item.contains("diamond")) {
            itemId = "minecraft:diamond";
        }
        ToolFrame move = frame("MOVE_TO", "Going to the box you used.", "target", "container");
        ToolFrame transfer = frame("OPEN_AND_TRANSFER", "Done.", "action", take ? "take" : "deposit", "item", itemId, "container", "last");
        transfer.args.addProperty("count", mv.group(2) == null || mv.group(2).equals("all") ? "all" : mv.group(2));
        transfer.args.addProperty("direction", take ? "CONTAINER_TO_PLAYER" : "PLAYER_TO_CONTAINER");
        move.done = false;
        transfer.done = true;
        move.thought = "Fly to the container the player used last";
        transfer.thought = take ? "Take the items out of that container" : "Put the items into that container";
        return List.of(move, transfer);
    }

    // ------------------------------------------------------------------------------------------------ executing a frame

    /** Mule RAG: search and save, off the server thread. */
    public interface Rag {
        /** A one-line summary of what Mule RAG knows about the query. */
        CompletableFuture<String> search(String query);

        CompletableFuture<Boolean> save(String text);
    }

    private static final Rag HTTP_RAG = new Rag() {
        @Override
        public CompletableFuture<String> search(String query) {
            String base = System.getProperty("forge.cora.rag", "http://127.0.0.1:8765");
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/rag/query?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).handle((resp, err) -> {
                if (err != null || resp == null || resp.statusCode() / 100 != 2) {
                    return "Blocked: Mule RAG is offline at 127.0.0.1:8765";
                }
                return summarize(resp.body(), query);
            });
        }

        @Override
        public CompletableFuture<Boolean> save(String text) {
            return CoraMuleBridge.saveIdea(text);
        }
    };

    private static volatile Rag rag = HTTP_RAG;

    /** For tests: replaces Mule RAG (null restores the real one). */
    public static void setRagForTest(@Nullable Rag fake) {
        rag = fake == null ? HTTP_RAG : fake;
    }

    /** "2 docs (a.java, b.java); 1 note (...)" from a /api/rag/query answer. */
    static String summarize(String body, String query) {
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            JsonArray docs = root.has("docs") && root.get("docs").isJsonArray() ? root.getAsJsonArray("docs") : new JsonArray();
            JsonArray notes = root.has("notes") && root.get("notes").isJsonArray() ? root.getAsJsonArray("notes") : new JsonArray();
            StringBuilder sb = new StringBuilder("Mule RAG on \"" + query + "\": " + docs.size() + " docs");
            for (int i = 0; i < Math.min(3, docs.size()); i++) {
                JsonElement d = docs.get(i);
                String name = d.isJsonObject() ? asText(d.getAsJsonObject().has("path") ? d.getAsJsonObject().get("path") : d.getAsJsonObject().get("title")) : asText(d);
                sb.append(i == 0 ? " (" : ", ").append(name);
            }
            sb.append(docs.size() > 0 ? ")" : "").append(", ").append(notes.size()).append(" notes");
            if (notes.size() > 0 && notes.get(0).isJsonObject()) {
                String note = asText(notes.get(0).getAsJsonObject().get("body"));
                sb.append(": ").append(note.length() > 120 ? note.substring(0, 120) + "..." : note);
            }
            return sb.toString();
        } catch (RuntimeException e) {
            return "Blocked: Mule RAG answered something I could not read";
        }
    }

    /** Runs a tool and answers at once (RAG searches and saves finish later: use {@link #executeToolAsync}). */
    public static String executeTool(ToolFrame frame, ServerLevel level, ServerPlayer player, CoraBotEntity bot, CoraContextWindow ctx) {
        return executeTool(frame, level, player, bot, ctx, new CoraWorldExecutor.Budget());
    }

    public static String executeTool(ToolFrame frame, ServerLevel level, ServerPlayer player, CoraBotEntity bot, CoraContextWindow ctx, CoraWorldExecutor.Budget budget) {
        CompletableFuture<String> f = executeToolAsync(frame, level, player, bot, ctx, budget);
        String result = f.isDone() ? f.join() : "Queued: Mule RAG answers asynchronously";
        ctx.recordAction(frame.tool, frame.args.toString(), result);
        return result;
    }

    /** Runs a tool on the server thread. Everything finishes at once except Mule RAG calls, whose future completes on a network thread. */
    public static CompletableFuture<String> executeToolAsync(
            ToolFrame frame,
            ServerLevel level,
            ServerPlayer player,
            CoraBotEntity bot,
            CoraContextWindow ctx,
            CoraWorldExecutor.Budget budget) {
        JsonObject args = frame.args;
        try {
            return switch (frame.tool) {
                case "RAG_AND_TASKS", "TASK_MANAGE", "SAVE_OR_SEARCH_RAG" -> ragAndTasks(frame, bot, ctx, player);
                default -> CompletableFuture.completedFuture(executeNow(frame, args, level, player, bot, ctx, budget));
            };
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("Cora tool {} failed", frame.tool, e);
            return CompletableFuture.completedFuture("Blocked: " + frame.tool + " failed (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static String executeNow(ToolFrame frame, JsonObject args, ServerLevel level, @Nullable ServerPlayer player, @Nullable CoraBotEntity bot,
                                     CoraContextWindow ctx, CoraWorldExecutor.Budget budget) {
        return switch (frame.tool) {
            case "PLACE_BLOCK" -> {
                String blockId = CoraWorldExecutor.text(args, "block_id");
                if (blockId.isEmpty()) {
                    blockId = CoraWorldExecutor.text(args, "block");
                }
                BlockPos pos = CoraWorldExecutor.explicitPos(args, player);
                if (pos == null && player != null) {
                    pos = CoraWorldExecutor.placeTarget(player, 8.0);
                }
                yield pos == null ? "Blocked: no target to build at"
                        : CoraWorldExecutor.placeBlock(level, player, pos, blockId.isEmpty() ? "minecraft:oak_planks" : blockId, budget);
            }
            case "BREAK_BLOCK" -> {
                BlockPos pos = CoraWorldExecutor.explicitPos(args, player);
                if (pos == null && player != null) {
                    pos = CoraWorldExecutor.crosshairTarget(player, 8.0);
                }
                yield pos == null ? "Blocked: no target to break" : CoraWorldExecutor.breakBlock(level, player, pos, budget);
            }
            case "FILL_OR_BUILD" -> CoraWorldExecutor.fillOrBuild(level, player, args, budget);
            case "USE_BLOCK_OR_ITEM", "USE_OR_OPEN_TARGET" -> CoraWorldExecutor.useBlockOrItem(level, player, args);
            case "OPEN_AND_TRANSFER" -> CoraWorldExecutor.openAndTransfer(level, player, args);
            case "MOVE_TO" -> CoraWorldExecutor.moveTo(level, player, args);
            case "FOLLOW_PLAYER" -> CoraWorldExecutor.followPlayer(level, player);
            case "SWITCH_FORM" -> CoraActionRouter.routeAction("SWITCH_FORM", CoraWorldExecutor.text(args, "form"), bot, ctx, player);
            case "HELM_SET", "HELM_COMMAND" -> {
                yield CoraWorldExecutor.helmSet(level, CoraWorldExecutor.nearestShip(level, player), player, args);
            }
            case "FIRE_BROADSIDE" -> CoraWorldExecutor.fireBroadside(CoraWorldExecutor.nearestShip(level, player), player, CoraWorldExecutor.text(args, "side"));
            case "REPAIR_SHIP_HULL" -> CoraWorldExecutor.repairHull(CoraWorldExecutor.nearestShip(level, player));
            case "INTERACT_ENTITY" -> CoraWorldExecutor.interactEntity(level, player, args);
            case "CRAFT_ITEM" -> CoraInventoryTools.craft(level, player, args);
            case "SMELT_ITEM" -> CoraInventoryTools.smelt(level, player, args);
            case "EQUIP_ITEM" -> {
                JsonObject eq = args.deepCopy();
                if (!eq.has("action")) {
                    eq.addProperty("action", "equip");
                }
                yield CoraWorldExecutor.openAndTransfer(level, player, eq);
            }
            case "SORT_CONTAINER" -> CoraWorldExecutor.sortContainer(level, player, args);
            case "FILL_STRUCTURE" -> CoraWorldExecutor.fillOrBuild(level, player, args, budget);
            case "COLLECT_DROPS" -> CoraInventoryTools.collectDrops(level, player, args);
            case "DOCK_HOLOGRAM" -> CoraWorldExecutor.dockHologram(level, player);
            case "SCAN_BUILDING" -> scanBuilding(level, player, args);
            case "DEFEND_AREA" -> defendArea(player, args);
            case "BOBBY_COMMAND" -> bobbyCommand(player, args);
            case "RUN_SCRIPT" -> {
                BlockPos origin = CoraWorldExecutor.explicitPos(args, player);
                if (origin == null && player != null) {
                    origin = CoraWorldExecutor.placeTarget(player, 8.0);
                }
                yield origin == null ? "Blocked: no place to build (give x, y, z or look at a block)"
                        : CoraScripts.replay(level, player, CoraWorldExecutor.text(args, "name"), origin);
            }
            case "DEMO_RECORD" -> demoRecord(args);
            case "UNDO_LAST_STEP" -> player == null ? "Blocked: there is no player" : CoraStepHarness.undoLast(player.getUUID(), level, player).text();
            case "LEARN_CORRECTION" -> learn(frame, ctx, player);
            case "DONE" -> "Loop complete: " + frame.reply;
            case "NONE" -> "No action";
            default -> CoraActionRouter.routeAction(frame.tool, looseText(args), bot, ctx, player);
        };
    }

    /** RAG_AND_TASKS (and the older TASK_MANAGE / SAVE_OR_SEARCH_RAG): tasks are the context window, search and save are Mule RAG. */
    private static CompletableFuture<String> ragAndTasks(ToolFrame frame, @Nullable CoraBotEntity bot, CoraContextWindow ctx, @Nullable ServerPlayer player) {
        JsonObject args = frame.args;
        String op = CoraWorldExecutor.text(args, "op").trim().toUpperCase(Locale.ROOT);
        if (op.isEmpty()) {
            op = CoraWorldExecutor.text(args, "action").trim().toUpperCase(Locale.ROOT);
        }
        String text = CoraWorldExecutor.text(args, "text");
        String goal = CoraWorldExecutor.text(args, "goal");
        String query = CoraWorldExecutor.text(args, "query");
        if (op.isEmpty()) {
            op = frame.tool.equals("SAVE_OR_SEARCH_RAG") ? (query.isEmpty() ? "SAVE" : "SEARCH") : frame.tool.equals("TASK_MANAGE") ? "LIST" : "TASK_LIST";
        }
        switch (op) {
            case "SEARCH", "READ", "QUERY", "RECALL" -> {
                String q = !query.isEmpty() ? query : !text.isEmpty() ? text : goal;
                return q.isEmpty() ? CompletableFuture.completedFuture("Blocked: nothing to search for") : rag.search(q);
            }
            case "SAVE", "WRITE", "REMEMBER" -> {
                String t = !text.isEmpty() ? text : goal;
                return t.isEmpty() ? CompletableFuture.completedFuture("Blocked: nothing to save")
                        : rag.save(t).thenApply(ok -> ok ? "Saved to Mule RAG (Cora's section)" : "Blocked: Mule RAG is offline at 127.0.0.1:8765, nothing was saved");
            }
            case "ADD", "TASK_ADD" -> {
                return CompletableFuture.completedFuture(CoraActionRouter.routeAction("TASK_ADD", !goal.isEmpty() ? goal : text, bot, ctx, player));
            }
            case "DONE", "COMPLETE", "TASK_DONE" -> {
                return CompletableFuture.completedFuture(CoraActionRouter.routeAction("TASK_DONE", !goal.isEmpty() ? goal : text, bot, ctx, player));
            }
            case "LIST", "TASK_LIST" -> {
                return CompletableFuture.completedFuture(CoraActionRouter.routeAction("TASK_LIST", "", bot, ctx, player));
            }
            default -> {
                return CompletableFuture.completedFuture("Blocked: unknown RAG_AND_TASKS op " + op + " (SEARCH, SAVE, TASK_ADD, TASK_DONE, TASK_LIST)");
            }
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
        CoraWorldExecutor.Budget budget = new CoraWorldExecutor.Budget();
        int steps = Math.min(MAX_AGENT_STEPS, modelJsonSteps.size());
        for (int i = 0; i < steps; i++) {
            ToolFrame frame = parseToolFrame(modelJsonSteps.get(i));
            lastReply = frame.reply;
            executeTool(frame, level, player, bot, ctx, budget);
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
        final CoraWorldExecutor.Budget budget = new CoraWorldExecutor.Budget();
        int steps;
        String lastReply = "";
        String lastSignature = "";
        /** Gemma's plan (or the keyword parser's), when there is one: its steps are carried out one at a time, in order. */
        @Nullable
        Plan plan;
        int planIndex;
        /** What the player taught Cora about requests like this one (see CoraCorrection). */
        List<String> lessons = List.of();
        String lastWorldView = "";
        /** The player corrected Cora: nothing this run still has in flight may act. */
        volatile boolean cancelled;
        /** A step did not achieve its goal: the run stopped there. */
        boolean failed;
        boolean planBegun;
        /** The server tick the last step ran at: the next one waits CoraStepHarness.STEP_INTERVAL_TICKS after it. */
        long lastStepTick = Long.MIN_VALUE / 2;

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

    private static final java.util.Map<UUID, Run> ACTIVE = new ConcurrentHashMap<>();

    /** Whether Cora has a request running (or a plan step waiting) for this player. */
    public static boolean isWorking(UUID player) {
        return ACTIVE.containsKey(player) || CoraStepHarness.isWorking(player);
    }

    /** Halts whatever Cora is doing for this player right now: model answers still in flight are ignored, no scheduled step runs. Returns whether something was running. */
    public static boolean cancelActive(UUID player, String reason) {
        Run run = ACTIVE.remove(player);
        BUSY.remove(player);
        if (run != null) {
            run.cancelled = true;
        }
        CoraStepHarness.cancel(player, reason);
        return run != null;
    }

    /** Starts one turn of the loop for whoever ran the command. Server thread; returns at once, the rest follows the models' answers. */
    public static void start(CommandSourceStack src, String userText, boolean speak) {
        if (CoraHelp.isHelpRequest(userText)) {
            CoraHelp.show(src, speak);                                                   // "help" / "what can you do": the cheat sheet, no model needed
            return;
        }
        Run run = new Run(src, userText, speak);
        CoraCorrection.Parsed correction = CoraCorrection.parse(userText, isWorking(run.key));
        if (correction.correction()) {
            CoraCorrection.handle(src, run.player, userText, correction, speak);       // halts at once: no model is consulted about a correction
            return;
        }
        if (!BUSY.add(run.key)) {
            src.sendSuccess(() -> Component.literal("[Cora] One moment, I am still working on your last request."), false);
            return;
        }
        ACTIVE.put(run.key, run);
        CompletableFuture<List<String>> lessons = CoraCorrection.lessonsFor(userText);   // how the player likes things done, before anything is planned
        if (lessons.isDone()) {
            begin(run, lessons.join());
        } else {
            lessons.whenComplete((list, err) -> run.server.execute(() -> begin(run, err != null ? List.of() : list)));
        }
    }

    private static void begin(Run run, List<String> lessons) {
        if (run.cancelled) {
            return;
        }
        run.lessons = lessons;
        if (needsPlanning(run.userText) && gemmaWanted()) {
            askGemma(run);
        } else {
            ask(run);
        }
    }

    private static void say(Run run, String line) {
        run.src.sendSuccess(() -> Component.literal(line), false);
    }

    /** The first real step of a request starts its plan record (so an undo request still finds the previous plan until then). */
    private static void ensurePlanBegun(Run run) {
        if (!run.planBegun) {
            run.planBegun = true;
            CoraStepHarness.beginPlan(run.key, CoraMuleBridge.context(), run.userText);
        }
    }

    /** Records a plan's steps (PENDING) in the context window, Step 1..N, before any of them runs. */
    private static void registerPlan(Run run, Plan plan) {
        ensurePlanBegun(run);
        for (ToolFrame f : plan.steps) {
            f.step = CoraStepHarness.addStep(run.key, CoraMuleBridge.context(), f.tool, f.args, f.thought);
        }
    }

    private static void announcePlan(Run run, Plan plan) {
        StringBuilder line = new StringBuilder("[Cora Plan] ");
        for (int i = 0; i < plan.steps.size(); i++) {
            line.append(i == 0 ? "" : " -> ").append(i + 1).append(". ").append(plan.steps.get(i).tool);
        }
        say(run, line.toString());
    }

    // ---- tier 1: Gemma plans

    private static void askGemma(Run run) {
        try {
            say(run, "[Cora] Thinking it through with Gemma...");
            String worldView = CoraPerceptionScanner.scanWorldView(run.player, CoraMuleBridge.context(), run.lessons);
            run.lastWorldView = worldView;
            String request = buildPlanRequest(worldView, run.userText, true);          // fold_system: Gemma has no system role
            CoraMuleBridge.gemmaTransport().send(request).handle((resp, err) -> {
                run.server.execute(() -> onGemma(run, resp, err));
                return null;
            });
        } catch (RuntimeException e) {
            run.server.execute(() -> onGemma(run, null, e));
        }
    }

    private static void onGemma(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        if (run.cancelled) {
            return;
        }
        try {
            if (err != null || resp == null || resp.status() / 100 != 2) {
                gemmaUnavailable(run);
                return;
            }
            String content = CoraMuleBridge.completionText(resp.body());
            Plan plan = content == null ? null : parsePlan(content);
            if (plan == null) {
                say(run, "[Cora] (Gemma's answer was not a plan; thinking with Qwen on :8082.)");
                ask(run);
                return;
            }
            if (plan.steps.isEmpty()) {
                if (plan.reply.isBlank()) {
                    ask(run);                                                           // nothing to do and nothing to say: let the fast driver have a go
                    return;
                }
                if (run.player != null) {
                    CoraMuleBridge.showMood(run.player, CoraActionRouter.normalizeMood(plan.mood));
                }
                say(run, "[Cora] " + plan.reply);                                      // Gemma answered by itself: a look, an explanation
                run.lastReply = plan.reply;
                finish(run);
                return;
            }
            run.plan = plan;
            registerPlan(run, plan);
            announcePlan(run, plan);
            ask(run);                                                                   // tier 2: Qwen drives the plan
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("/cora planning failed", e);
            ask(run);
        }
    }

    /** Gemma is not loaded (the normal state while Minecraft runs): say so once per backoff window and carry on with Qwen alone, same loop. */
    private static void gemmaUnavailable(Run run) {
        boolean first = System.currentTimeMillis() >= gemmaDownUntilMs;
        gemmaDownUntilMs = System.currentTimeMillis() + GEMMA_BACKOFF_MS;
        if (first) {
            say(run, "[Cora] (Gemma on :8081 is not loaded; thinking with Qwen on :8082.)");
        }
        AirshipMod.LOGGER.info("Cora: Gemma at {} did not answer; using Qwen alone for {} s", GEMMA_HOST, GEMMA_BACKOFF_MS / 1000);
        ask(run);
    }

    // ---- tier 2: Qwen drives (alone for simple requests, or carrying out a plan)

    private static void ask(Run run) {
        if (run.cancelled) {
            return;
        }
        try {
            CoraContextWindow ctx = CoraMuleBridge.context();
            String worldView = CoraPerceptionScanner.scanWorldView(run.player, ctx, run.lessons);
            run.lastWorldView = worldView;
            JsonArray plan = run.plan != null && run.steps == 0 ? run.plan.toJson() : null;
            String request = buildRequest(worldView, run.userText, run.history, plan);
            CoraMuleBridge.brainTransport().send(request).handle((resp, err) -> {
                run.server.execute(() -> onModel(run, resp, err));
                return null;
            });
        } catch (RuntimeException e) {
            run.server.execute(() -> onModel(run, null, e));
        }
    }

    private static void onModel(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        if (run.cancelled) {
            return;
        }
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
            ACTIVE.remove(run.key, run);
            BUSY.remove(run.key);
        }
    }

    /** Qwen did not answer: carry on with the plan directly when there is one, else say so by name and still act on an obvious command. */
    private static void offline(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        if (run.cancelled) {
            return;
        }
        if (run.plan == null && run.steps == 0) {
            List<ToolFrame> fallback = fallbackPlan(run.userText, run.level(), run.player);
            if (fallback.size() > 1) {                                                  // an obvious multi-step command: the keyword parser's plan
                Plan plan = new Plan();
                plan.steps.addAll(fallback);
                plan.reply = "Done.";
                run.plan = plan;
                registerPlan(run, plan);
                say(run, offlineLine(run, resp, err) + " I will act on your words directly.");
                announcePlan(run, plan);
            }
        }
        if (run.plan != null && run.planIndex < run.plan.steps.size()) {
            if (run.planIndex == 0 && run.lessons != null && !run.plan.reply.equals("Done.")) {
                say(run, "[Cora] (Qwen on :8082 is not answering; running Gemma's plan directly.)");
            }
            ToolFrame step = run.plan.steps.get(run.planIndex);
            step.done = false;
            process(run, step);
            return;
        }
        String line = offlineLine(run, resp, err);
        ToolFrame fallback = run.steps == 0 && run.plan == null ? fallbackFrame(run.userText) : null;
        if (fallback == null) {
            say(run, line);
            if (run.plan != null && !run.lastReply.isBlank()) {
                finish(run);
            } else {
                ACTIVE.remove(run.key, run);
                BUSY.remove(run.key);
            }
            return;
        }
        say(run, line + " I will act on your words directly.");
        process(run, fallback);
    }

    private static String offlineLine(Run run, @Nullable CoraMuleBridge.BrainResponse resp, @Nullable Throwable err) {
        boolean warming = resp != null && resp.status() == 503 || CoraMuleBridge.brainWarmingUp();
        return resp != null && resp.status() != 503
                ? "[Cora] My brain at " + CoraMuleBridge.BRAIN_HOST + " answered HTTP " + resp.status() + "."
                : CoraMuleBridge.offlineLine(warming, err);
    }

    /** The step record this frame runs as: its plan step when it has one, else a new step of the request's plan. */
    private static CoraStepHarness.Step stepFor(Run run, ToolFrame frame) {
        CoraContextWindow ctx = CoraMuleBridge.context();
        CoraStepHarness.Step step = frame.step;
        if (step == null && run.plan != null && run.planIndex < run.plan.steps.size()) {
            step = run.plan.steps.get(run.planIndex).step;                              // Qwen's frame carries out the plan's next step
        }
        if (step == null) {
            ensurePlanBegun(run);
            step = CoraStepHarness.addStep(run.key, ctx, frame.tool, frame.args, frame.thought);
        } else {
            step.record.tool = frame.tool;                                              // the record says what was really done
            step.record.args = frame.args.deepCopy();
        }
        frame.step = step;
        return step;
    }

    private static void process(Run run, ToolFrame frame) {
        if (run.cancelled) {
            return;
        }
        run.steps++;
        if (run.player != null) {
            CoraMuleBridge.showMood(run.player, CoraActionRouter.normalizeMood(frame.mood));
        }
        sanitize(frame, run.userText);
        if (run.plan == null) {
            reconcile(frame, run.userText);          // not under a plan: Gemma has already read the whole request, and a plan names several blocks and places
        }
        boolean acts = !frame.tool.equals("NONE") && !frame.tool.equals("DONE");
        if (!acts) {
            afterTool(run, frame, null);
            return;
        }
        if (META_TOOLS.contains(frame.tool)) {                                          // undo / learn work on the plan, they are not steps of it
            ServerLevel level = run.level();
            String result = executeTool(frame, level, run.player, run.player != null ? CoraCompanions.findDrone(level, run.player) : null, CoraMuleBridge.context(), run.budget);
            afterTool(run, frame, result);
            return;
        }
        CoraStepHarness.Step step = stepFor(run, frame);
        // never more than one step a second: this one waits until STEP_INTERVAL_TICKS after the last one began
        long wait = Math.max(0L, run.lastStepTick + CoraStepHarness.STEP_INTERVAL_TICKS - run.server.getTickCount());
        CoraStepHarness.schedule(run.server, run.key, step, wait, () -> runTool(run, frame), result -> {
            run.lastStepTick = step.record.ran_at_tick;
            afterTool(run, frame, result);
        });
    }

    /** Runs a step's tool; a flight is not finished until Cora has really arrived (that is its physical outcome). */
    private static CompletableFuture<String> runTool(Run run, ToolFrame frame) {
        ServerLevel level = run.level();
        CoraBotEntity bot = run.player != null ? CoraCompanions.findDrone(level, run.player) : null;
        CompletableFuture<String> result = executeToolAsync(frame, level, run.player, bot, CoraMuleBridge.context(), run.budget);
        if (frame.tool.equals("MOVE_TO") && bot != null && result.isDone() && result.join().startsWith("Flying to") && bot.getGoal() != null) {
            String where = result.join().substring("Flying to ".length());
            return CoraStepHarness.awaitArrival(run.server, bot, bot.position().distanceTo(bot.getGoal()), "Moved to " + where);
        }
        return result;
    }

    /** On the server thread, once a step has finished (or there was none): log it, show the reply, and go on, stop, or finish. */
    private static void afterTool(Run run, ToolFrame frame, @Nullable String result) {
        if (run.cancelled) {
            return;
        }
        try {
            boolean acts = result != null;
            if (acts) {
                CoraMuleBridge.context().recordAction(frame.tool, frame.args.toString(), result);
                say(run, "[Cora Action] " + frame.tool + ": " + result);
                CoraSessions.action(frame.tool, frame.args.toString(), CoraStepHarness.failed(result) ? "FAILED" : "VERIFIED", result);
                if (run.plan != null) {
                    run.planIndex++;
                }
                if (CoraStepHarness.failed(result)) {                                   // a step that did not achieve its goal stops the plan: no blind carrying on
                    run.failed = true;
                    CoraStepHarness.cancel(run.key, "the previous step failed");
                    run.lastReply = "I had to stop at step " + run.steps + ": " + result.replaceFirst("^Blocked: ?", "");
                    say(run, "[Cora] " + run.lastReply);
                    finish(run);
                    return;
                }
            }
            if (!frame.reply.isBlank()) {
                say(run, "[Cora] " + frame.reply);
                run.lastReply = frame.reply;
            }
            String signature = frame.tool + frame.args;
            boolean planDone = run.plan == null || run.planIndex >= run.plan.steps.size();
            boolean finished = !acts || run.steps >= MAX_AGENT_STEPS || signature.equals(run.lastSignature)
                    || (run.plan == null ? frame.done : planDone);
            run.lastSignature = signature;
            if (finished) {
                finish(run);
                return;
            }
            run.history.add(message("assistant", GSON.toJson(frame)));
            String next = run.plan != null && run.planIndex < run.plan.steps.size()
                    ? "\nNEXT PLAN STEP: " + GSON.toJson(run.plan.toJson().get(run.planIndex))
                    : "";
            run.history.add(message("user", "TOOL_RESULT: " + result + next + "\nContinue with another tool (done=false), or answer DONE if the request is complete."));
            ask(run);
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("/cora agent loop failed after a tool", e);
            run.src.sendFailure(Component.literal("[Cora] I lost my train of thought (" + e.getClass().getSimpleName() + "); details are in the log."));
            ACTIVE.remove(run.key, run);
            BUSY.remove(run.key);
        }
    }

    private static void finish(Run run) {
        ACTIVE.remove(run.key, run);
        BUSY.remove(run.key);
        String reply = !run.lastReply.isBlank() ? run.lastReply : run.plan != null ? run.plan.reply : "";
        boolean planFinished = !run.failed && run.plan != null && run.planIndex >= run.plan.steps.size() && !run.plan.reply.isBlank();
        if (planFinished) {
            reply = run.plan.reply;                                   // the planner's own summary closes a plan; the step replies were progress narration
        }
        if (!reply.isBlank() && !reply.equals(run.lastReply)) {
            say(run, "[Cora] " + reply);
        }
        CoraContextWindow ctx = CoraMuleBridge.context();
        ctx.recordTurn(run.userText, reply);
        CoraSessions.conversation(run.userText, run.lastWorldView.length() > 1500 ? run.lastWorldView.substring(0, 1500) : run.lastWorldView, run.lastReply, run.speak ? reply : "");
        CoraMuleBridge.saveContext(ctx);
        if (run.speak && !reply.isBlank()) {
            String mood = run.player != null ? CoraMuleBridge.companion().getMood().name() : "IDLE_SMILE";
            speak(reply, mood, problem -> run.server.execute(() -> say(run, "[Cora] (I could not speak aloud: " + problem + ")")));
        }
    }

    // ------------------------------------------------------------------------------------------------ speaking

    /** For tests: replaces the HTTP call to :8085/speak with {@code (text, mood)}. */
    public static void setSpeakerForTest(@Nullable BiConsumer<String, String> speaker) {
        speakerForTest = speaker;
    }

    /** Speaks a line through the voice server; a refusal or an unreachable server is reported to {@code onProblem}, never swallowed. */
    public static void speak(String reply, String mood, Consumer<String> onProblem) {
        BiConsumer<String, String> override = speakerForTest;
        if (override != null) {
            override.accept(reply, mood);
            return;
        }
        if ("off".equals(System.getProperty("forge.cora.voice"))) {
            return;                                   // the GameTest server: a test that forgot its fake speaker must never talk through the player's real :8085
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
