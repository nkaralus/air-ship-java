package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Persistent rolling JSON context window (`run/cora_context_window.json`):
 * - active_tasks[] (OPEN | IN_PROGRESS | DONE)
 * - recent_actions[] (last 10 executed action_op calls)
 * - rolling_turns[] (last 12 user/Cora exchanges)
 * - players{ <uuid>: what that player physically did and what Cora is doing for them } : last opened container, last placed / broken block,
 *   the last 10 player interactions, the request being worked on and its step-by-step plan (see {@link PlayerState})
 * - lessons[] what the player taught Cora by correcting her (also kept in Mule RAG under cora-lessons)
 */
public final class CoraContextWindow {
    public static final int MAX_RECENT_ACTIONS = 10;
    public static final int MAX_ROLLING_TURNS = 12;
    /** The last this-many player interactions are kept (so Cora can observe and imitate what the player just did). */
    public static final int MAX_PLAYER_ACTIONS = 10;
    public static final int MAX_LESSONS = 50;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class TaskItem {
        public String id;
        public String goal;
        public String status;
        public TaskItem(String id, String goal, String status) {
            this.id = id; this.goal = goal; this.status = status;
        }
    }

    public static final class ActionRecord {
        public String action_op;
        public String target;
        public String result;
        public ActionRecord(String action_op, String target, String result) {
            this.action_op = action_op; this.target = target; this.result = result;
        }
    }

    public static final class TurnRecord {
        public String user;
        public String cora;
        public TurnRecord(String user, String cora) {
            this.user = user; this.cora = cora;
        }
    }

    /** A block somewhere in a dimension: {@code {"block": "minecraft:chest", "pos": [12, 68, -4]}} plus its dimension and (for placed / broken blocks) its full state. */
    public static final class BlockRef {
        public String block;
        public int[] pos;
        public String dimension;
        public String state;

        public BlockRef(String block, int[] pos, String dimension, String state) {
            this.block = block; this.pos = pos; this.dimension = dimension; this.state = state;
        }
    }

    /** One thing a player physically did: opened a container, placed or broke a block, used something. */
    public static final class PlayerAction {
        public String action;
        public String detail;
        public long tick;

        public PlayerAction(String action, String detail, long tick) {
            this.action = action; this.detail = detail; this.tick = tick;
        }
    }

    /**
     * One step of Cora's plan. status: PENDING (waiting) | RUNNING | VERIFIED (it ran and its physical outcome checks out) | FAILED (it was blocked, or
     * halted before it ran) | ROLLED_BACK (undone after a correction). {@code outcome} says what physically happened.
     */
    public static final class PlanStep {
        public String id;
        public String tool;
        public JsonObject args = new JsonObject();
        public String why = "";
        public String status = "PENDING";
        public String outcome = "";
        /** Server tick the step ran at (the harness spaces steps at least 20 ticks apart). */
        public long ran_at_tick = -1;
        /** Whether the step changed the world in a way that can be undone. */
        public boolean reversible;
    }

    /** What the player taught Cora by correcting her. */
    public static final class Lesson {
        public String request;
        public String wrong_action;
        public String corrected_rule;
        public long at;

        public Lesson(String request, String wrongAction, String correctedRule, long at) {
            this.request = request; this.wrong_action = wrongAction; this.corrected_rule = correctedRule; this.at = at;
        }

        /** The lesson as one sentence for a prompt. */
        public String asSentence() {
            return "When asked \"" + request + "\" you did \"" + wrong_action + "\" and the player corrected you: \"" + corrected_rule + "\"";
        }
    }

    /** Everything Cora knows about one player's physical history and her own current work for them. */
    public static final class PlayerState {
        public BlockRef last_opened_container;
        public BlockRef last_placed_block;
        public BlockRef last_broken_block;
        public List<PlayerAction> recent_player_actions = new ArrayList<>();
        public String last_request = "";
        public List<PlanStep> current_plan = new ArrayList<>();
    }

    public List<TaskItem> active_tasks = new ArrayList<>();
    public List<ActionRecord> recent_actions = new ArrayList<>();
    public List<TurnRecord> rolling_turns = new ArrayList<>();
    public Map<String, PlayerState> players = new LinkedHashMap<>();
    public List<Lesson> lessons = new ArrayList<>();

    // ------------------------------------------------------------------------------------------------ per player

    public PlayerState state(UUID player) {
        return players.computeIfAbsent(player.toString(), k -> new PlayerState());
    }

    public void recordPlayerAction(UUID player, String action, String detail, long tick) {
        PlayerState st = state(player);
        st.recent_player_actions.add(new PlayerAction(action, detail, tick));
        while (st.recent_player_actions.size() > MAX_PLAYER_ACTIONS) {
            st.recent_player_actions.remove(0);
        }
    }

    public void addLesson(Lesson lesson) {
        lessons.add(lesson);
        while (lessons.size() > MAX_LESSONS) {
            lessons.remove(0);
        }
    }

    /** The lessons most relevant to a request (shared words), best first, at most {@code limit}. */
    public List<Lesson> lessonsFor(String request, int limit) {
        List<String> words = significantWords(request);
        List<Lesson> scored = new ArrayList<>();
        Map<Lesson, Integer> score = new LinkedHashMap<>();
        for (Lesson l : lessons) {
            int s = 0;
            String hay = (l.request + " " + l.wrong_action + " " + l.corrected_rule).toLowerCase(Locale.ROOT);
            for (String w : words) {
                if (hay.contains(w)) {
                    s++;
                }
            }
            if (s > 0) {
                score.put(l, s);
                scored.add(l);
            }
        }
        scored.sort((a, b) -> Integer.compare(score.get(b), score.get(a)));
        return scored.size() > limit ? new ArrayList<>(scored.subList(0, limit)) : scored;
    }

    /** Lower-case words of four letters or more: enough to tell "diamonds into the chest" from "turn the ship". */
    public static List<String> significantWords(String text) {
        List<String> out = new ArrayList<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z0-9_]+")) {
            if (w.length() >= 4 && !out.contains(w)) {
                out.add(w);
            }
        }
        return out;
    }

    /** What goes into a model prompt as "context": tasks, recent actions and turns (not the whole file: other players' history stays out). */
    public Map<String, Object> promptView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("active_tasks", active_tasks);
        view.put("recent_actions", recent_actions);
        view.put("rolling_turns", rolling_turns);
        String bobby = BobbyLore.shortMemory();
        if (!bobby.isEmpty()) {
            view.put("bobby_memory", bobby);
        }
        return view;
    }

    // ------------------------------------------------------------------------------------------------ tasks, actions, turns

    public String addTask(String goal) {
        String id = "T" + (active_tasks.size() + 1);
        active_tasks.add(new TaskItem(id, goal, "OPEN"));
        return id;
    }

    public boolean completeTask(String id) {
        for (TaskItem t : active_tasks) {
            if (t.id.equalsIgnoreCase(id)) {
                t.status = "DONE";
                return true;
            }
        }
        return false;
    }

    public void recordAction(String op, String target, String result) {
        recent_actions.add(new ActionRecord(op, target, result));
        while (recent_actions.size() > MAX_RECENT_ACTIONS) {
            recent_actions.remove(0);
        }
    }

    public void recordTurn(String userMsg, String coraReply) {
        rolling_turns.add(new TurnRecord(userMsg, coraReply));
        while (rolling_turns.size() > MAX_ROLLING_TURNS) {
            rolling_turns.remove(0);
        }
    }

    public String toCompactJson() {
        return new Gson().toJson(this);
    }

    public void save(Path path) throws IOException {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(this), StandardCharsets.UTF_8);
    }

    public static CoraContextWindow load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) return new CoraContextWindow();
        String raw = Files.readString(path, StandardCharsets.UTF_8);
        CoraContextWindow loaded = GSON.fromJson(raw, CoraContextWindow.class);
        return loaded != null ? loaded : new CoraContextWindow();
    }
}
