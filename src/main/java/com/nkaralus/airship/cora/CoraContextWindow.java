package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent rolling JSON context window (`run/cora_context_window.json`):
 * - active_tasks[] (OPEN | IN_PROGRESS | DONE)
 * - recent_actions[] (last 10 executed action_op calls)
 * - rolling_turns[] (last 12 user/Cora exchanges)
 */
public final class CoraContextWindow {
    public static final int MAX_RECENT_ACTIONS = 10;
    public static final int MAX_ROLLING_TURNS = 12;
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

    public List<TaskItem> active_tasks = new ArrayList<>();
    public List<ActionRecord> recent_actions = new ArrayList<>();
    public List<TurnRecord> rolling_turns = new ArrayList<>();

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
