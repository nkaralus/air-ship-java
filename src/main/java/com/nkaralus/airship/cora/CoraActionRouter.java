package com.nkaralus.airship.cora;

import net.minecraft.world.entity.player.Player;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic mood normalizer & action_op router for Cora's mule-protocol slot replies. Nothing here throws on model output: an unknown mood
 * becomes the closest {@link CoraStateMachine.Mood} (IDLE_SMILE when nothing matches) and an unknown action becomes {@code NONE}.
 */
public final class CoraActionRouter {
    public static final Set<String> ALLOWED_OPS = Set.of(
            "NONE", "TASK_ADD", "TASK_DONE", "TASK_LIST",
            "SAVE_IDEA_TO_RAG", "RUN_BLUEPRINT", "INSPECT_SHIP", "SWITCH_FORM", "HELM_ASSIST",
            "PLACE_BLOCK", "BREAK_BLOCK", "MOVE_TO", "FOLLOW_PLAYER", "DOCK_HOLOGRAM",
            "HELM_COMMAND", "FIRE_BROADSIDE"
    );

    private CoraActionRouter() {}

    /** Exact names and synonyms first, then the closest match by keyword ("a bit worried" -> ALERT_WARNING), else IDLE_SMILE. */
    public static CoraStateMachine.Mood normalizeMood(String rawMood) {
        if (rawMood == null || rawMood.isBlank()) return CoraStateMachine.Mood.IDLE_SMILE;
        String m = rawMood.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z]+", "_").replaceAll("^_|_$", "");
        CoraStateMachine.Mood exact = switch (m) {
            case "CONCERNED", "ALERT", "WARNING", "ALERT_WARNING" -> CoraStateMachine.Mood.ALERT_WARNING;
            case "THINKING", "SCANNING", "FOCUSED", "FOCUSED_SCAN" -> CoraStateMachine.Mood.FOCUSED_SCAN;
            case "HAPPY", "SMILE", "IDLE", "IDLE_SMILE" -> CoraStateMachine.Mood.IDLE_SMILE;
            case "CURIOUS" -> CoraStateMachine.Mood.CURIOUS;
            case "BUILDING", "HYPED", "BUILDING_HYPED" -> CoraStateMachine.Mood.BUILDING_HYPED;
            case "PROUD" -> CoraStateMachine.Mood.PROUD;
            default -> null;
        };
        if (exact != null) return exact;
        if (containsAny(m, "WORR", "ANXI", "AFRAID", "SCARED", "NERV", "DANGER", "ALARM", "URGENT", "CONCERN", "UPSET", "ANGRY", "SAD")) {
            return CoraStateMachine.Mood.ALERT_WARNING;
        }
        if (containsAny(m, "THINK", "THOUGHT", "PONDER", "ANALY", "CONCENTR", "SCAN", "FOCUS", "SERIOUS", "CALCUL", "CAREFUL")) return CoraStateMachine.Mood.FOCUSED_SCAN;
        if (containsAny(m, "CURIO", "INTEREST", "WONDER", "INQUISIT", "PUZZL", "INTRIGU", "QUESTION")) return CoraStateMachine.Mood.CURIOUS;
        if (containsAny(m, "EXCIT", "HYPE", "ENERG", "EAGER", "BUILD", "THRILL", "ENTHUS", "MOTIVAT")) return CoraStateMachine.Mood.BUILDING_HYPED;
        if (containsAny(m, "PROUD", "ACCOMPL", "TRIUMPH", "SATISF", "CONFIDEN", "PLEASED")) return CoraStateMachine.Mood.PROUD;
        return CoraStateMachine.Mood.IDLE_SMILE;
    }

    /** {@code " switch form"} -> {@code SWITCH_FORM}; anything not in {@link #ALLOWED_OPS} -> {@code NONE}. */
    public static String normalizeOp(String rawOp) {
        if (rawOp == null || rawOp.isBlank()) return "NONE";
        String op = rawOp.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
        return ALLOWED_OPS.contains(op) ? op : "NONE";
    }

    public static String routeAction(String actionOp, String payload, @Nullable CoraBotEntity bot, CoraContextWindow ctx) {
        return routeAction(actionOp, payload, bot, ctx, null);
    }

    /**
     * Runs one action. {@code bot} may be null (Cora is docked or asleep): mood-only actions then just record. With a {@code player},
     * SWITCH_FORM really docks her on the nearest emitter or brings her back as the drone.
     */
    public static String routeAction(String actionOp, String payload, @Nullable CoraBotEntity bot, CoraContextWindow ctx, @Nullable Player player) {
        String op = normalizeOp(actionOp);
        String arg = payload == null ? "" : payload.strip();
        String result = switch (op) {
            case "TASK_ADD" -> "Added task " + ctx.addTask(arg.isEmpty() ? "Untitled" : arg);
            case "TASK_DONE" -> ctx.completeTask(arg)
                    ? "Completed task " + arg
                    : "Task not found: " + arg;
            case "TASK_LIST" -> "Open tasks: " + ctx.active_tasks.stream()
                    .filter(t -> !"DONE".equals(t.status)).count();
            case "SWITCH_FORM" -> {
                boolean toHologram = arg.toUpperCase(Locale.ROOT).contains("HOLO") || arg.toUpperCase(Locale.ROOT).contains("DOCK");
                if (player != null) {
                    yield (toHologram ? CoraCompanions.dock(player) : CoraCompanions.follow(player)).message();
                }
                if (bot != null) {
                    bot.getState().onEvent(toHologram ? "cora_dock" : "cora_follow");
                }
                yield toHologram ? "Switched to HOLOGRAM" : "Switched to DRONE";
            }
            case "INSPECT_SHIP" -> {
                if (bot != null) bot.getState().onEvent("inspect_ship");
                yield "Ship inspection queued";
            }
            case "RUN_BLUEPRINT" -> {
                if (bot != null) bot.getState().onEvent("run_blueprint");
                yield "Blueprint execution queued";
            }
            case "SAVE_IDEA_TO_RAG" -> {
                if (!arg.isEmpty()) CoraMuleBridge.saveIdea(arg);
                yield "Saved idea to cora-mind";
            }
            case "HELM_ASSIST" -> "Helm assist engaged";
            default -> "No action";
        };
        ctx.recordAction(op, arg, result);
        return result;
    }

    private static boolean containsAny(String s, String... keys) {
        for (String k : keys) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    /** Zero-latency deterministic intent matcher for direct action phrases. Returns null if no fast-path matches. */
    public static String tryFastPath(String userMsg) {
        if (userMsg == null || userMsg.isBlank()) return null;
        String m = userMsg.trim().toLowerCase(Locale.ROOT);
        if (m.startsWith("place ")) return "PLACE_BLOCK";
        if (m.startsWith("break ")) return "BREAK_BLOCK";
        if (m.contains("come here") || m.equals("follow")) return "FOLLOW_PLAYER";
        if (m.equals("dock")) return "DOCK_HOLOGRAM";
        if (m.startsWith("cruise") || m.contains("turn left") || m.contains("turn right")) return "HELM_COMMAND";
        if (m.contains("fire port") || m.contains("fire starboard")) return "FIRE_BROADSIDE";
        return null;
    }
}
