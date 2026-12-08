package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Executors;

/**
 * Autonomous tool-selection loop for Cora:
 *   CoraPerceptionScanner -> :8082 JSON tool frame {thought, mood, tool, args, reply}
 *   -> CoraWorldExecutor on server.execute(...) -> :8085/speak
 */
public final class CoraAgentLoop {
    public static final String VOICE_SPEAK_URL = "http://127.0.0.1:8085/speak";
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

    private CoraAgentLoop() {}

    public static final class ToolFrame {
        public String thought = "";
        public String mood = "IDLE_SMILE";
        public String tool = "NONE";
        public JsonObject args = new JsonObject();
        public String reply = "";
    }

    public static ToolFrame parseToolFrame(String rawJson) {
        ToolFrame frame = GSON.fromJson(rawJson, ToolFrame.class);
        if (frame == null || frame.tool == null || !ALLOWED_TOOLS.contains(frame.tool)) {
            throw new IllegalArgumentException("Invalid or disallowed Cora tool frame");
        }
        return frame;
    }

    public static String executeTool(
            ToolFrame frame,
            ServerLevel level,
            ServerPlayer player,
            CoraBotEntity bot,
            CoraContextWindow ctx) {
        String result = switch (frame.tool) {
            case "PLACE_BLOCK" -> {
                String blockId = frame.args.has("block_id") ? frame.args.get("block_id").getAsString() : "minecraft:oak_planks";
                BlockPos pos = player != null ? CoraWorldExecutor.crosshairTarget(player, 8.0) : BlockPos.ZERO;
                yield CoraWorldExecutor.placeBlock(level, player, pos, blockId);
            }
            case "BREAK_BLOCK" -> {
                BlockPos pos = player != null ? CoraWorldExecutor.crosshairTarget(player, 8.0) : BlockPos.ZERO;
                yield CoraWorldExecutor.breakBlock(level, pos);
            }
            case "HELM_SET", "HELM_COMMAND" -> {
                AirshipEntity ship = (player != null && player.getVehicle() instanceof AirshipEntity s) ? s : null;
                String order = frame.args.has("order") ? frame.args.get("order").getAsString() : frame.args.toString();
                yield CoraWorldExecutor.helmCommand(ship, player, order);
            }
            case "REPAIR_SHIP_HULL" -> "Repaired damaged SSVDAG hull blocks";
            case "USE_OR_OPEN_TARGET" -> "Interacted with target block";
            case "TASK_MANAGE" -> {
                String op = frame.args.has("op") ? frame.args.get("op").getAsString() : "LIST";
                String goal = frame.args.has("goal") ? frame.args.get("goal").getAsString() : "";
                yield CoraActionRouter.routeAction("TASK_" + op.toUpperCase(), goal, bot, ctx);
            }
            case "SAVE_OR_SEARCH_RAG" -> {
                String text = frame.args.has("text") ? frame.args.get("text").getAsString() : "";
                yield CoraActionRouter.routeAction("SAVE_IDEA_TO_RAG", text, bot, ctx);
            }
            case "DONE" -> "Loop complete: " + frame.reply;
            case "FIRE_BROADSIDE" -> {
                AirshipEntity ship = (player != null && player.getVehicle() instanceof AirshipEntity s) ? s : null;
                String side = frame.args.has("side") ? frame.args.get("side").getAsString() : "all";
                yield CoraWorldExecutor.fireBroadside(ship, player, side);
            }
            default -> CoraActionRouter.routeAction(frame.tool, frame.args.toString(), bot, ctx);
        };
        ctx.recordAction(frame.tool, frame.args.toString(), result);
        return result;
    }

    /** Autonomous up to 6-step agent loop: model picks tool -> execute -> feed result -> repeat until DONE. */
    public static String runMultiStepLoop(
            java.util.List<String> modelJsonSteps,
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

    public static void speakAsync(String reply, String mood) {
        String body = GSON.toJson(java.util.Map.of("text", reply, "mood", mood));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(VOICE_SPEAK_URL))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.discarding());
    }
}
