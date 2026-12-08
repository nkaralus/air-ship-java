package com.nkaralus.airship.cora;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Continuous learning & training dataset logger -> `run/cora_training_pairs.jsonl`.
 * Records verified plans and player corrections (`cora-lessons`).
 */
public final class CoraTrainingLogger {
    private static final Gson GSON = new Gson();

    private CoraTrainingLogger() {}

    public static void logPair(
            Path jsonlPath,
            String worldViewSummary,
            String playerGoal,
            List<String> verifiedSteps,
            String correctionRule) throws IOException {
        if (jsonlPath.getParent() != null) {
            Files.createDirectories(jsonlPath.getParent());
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("ts", Instant.now().toString());
        rec.put("world_view_summary", worldViewSummary);
        rec.put("player_goal", playerGoal);
        rec.put("verified_steps", verifiedSteps);
        rec.put("correction_rule", correctionRule == null ? "" : correctionRule);
        Files.writeString(
                jsonlPath,
                GSON.toJson(rec) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }
}
