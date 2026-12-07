package com.nkaralus.airship.cora;

import java.util.Locale;
import java.util.Set;

/**
 * Deterministic mood normalizer & action_op router for Cora's mule-protocol slot replies.
 */
public final class CoraActionRouter {
    public static final Set<String> ALLOWED_OPS = Set.of(
            "NONE", "TASK_ADD", "TASK_DONE", "TASK_LIST",
            "SAVE_IDEA_TO_RAG", "RUN_BLUEPRINT", "INSPECT_SHIP", "SWITCH_FORM", "HELM_ASSIST"
    );

    private CoraActionRouter() {}

    public static CoraStateMachine.Mood normalizeMood(String rawMood) {
        if (rawMood == null || rawMood.isBlank()) return CoraStateMachine.Mood.IDLE_SMILE;
        String m = rawMood.trim().toUpperCase(Locale.ROOT);
        return switch (m) {
            case "CONCERNED", "ALERT", "WARNING", "ALERT_WARNING" -> CoraStateMachine.Mood.ALERT_WARNING;
            case "THINKING", "SCANNING", "FOCUSED", "FOCUSED_SCAN" -> CoraStateMachine.Mood.FOCUSED_SCAN;
            case "HAPPY", "SMILE", "IDLE", "IDLE_SMILE" -> CoraStateMachine.Mood.IDLE_SMILE;
            case "CURIOUS" -> CoraStateMachine.Mood.CURIOUS;
            case "BUILDING", "HYPED", "BUILDING_HYPED" -> CoraStateMachine.Mood.BUILDING_HYPED;
            case "PROUD" -> CoraStateMachine.Mood.PROUD;
            default -> CoraStateMachine.Mood.IDLE_SMILE;
        };
    }

    public static String routeAction(
            String actionOp,
            String payload,
            CoraBotEntity bot,
            CoraContextWindow ctx) {
        String op = (actionOp == null || !ALLOWED_OPS.contains(actionOp)) ? "NONE" : actionOp;
        String result = switch (op) {
            case "TASK_ADD" -> "Added task " + ctx.addTask(payload == null ? "Untitled" : payload);
            case "TASK_DONE" -> ctx.completeTask(payload == null ? "" : payload)
                    ? "Completed task " + payload
                    : "Task not found: " + payload;
            case "TASK_LIST" -> "Open tasks: " + ctx.active_tasks.stream()
                    .filter(t -> !"DONE".equals(t.status)).count();
            case "SWITCH_FORM" -> {
                if ("HOLOGRAM".equalsIgnoreCase(payload)) {
                    bot.getState().onEvent("cora_dock");
                    yield "Switched to HOLOGRAM";
                }
                bot.getState().onEvent("cora_follow");
                yield "Switched to DRONE";
            }
            case "INSPECT_SHIP" -> {
                bot.getState().onEvent("inspect_ship");
                yield "Ship inspection queued";
            }
            case "RUN_BLUEPRINT" -> {
                bot.getState().onEvent("run_blueprint");
                yield "Blueprint execution queued";
            }
            case "SAVE_IDEA_TO_RAG" -> "Saved idea to cora-mind";
            case "HELM_ASSIST" -> "Helm assist engaged";
            default -> "No action";
        };
        ctx.recordAction(op, payload == null ? "" : payload, result);
        return result;
    }
}
