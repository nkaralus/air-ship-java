package com.nkaralus.airship.cora;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-session autopsy bundle writer (`run/cora_sessions/<YYYY-MM-DD_HH-mm-ss>/` + `latest/`):
 * - conversations.jsonl
 * - action_trace.jsonl
 * - player_corrections.jsonl
 * - missing_capabilities.jsonl
 * - SESSION_SUMMARY.md
 */
public final class CoraSessionJournal {
    private static final Gson GSON = new Gson();
    private final Path sessionDir;
    private final Path latestDir;
    private int conversationCount = 0;
    private int actionCount = 0;
    private int correctionCount = 0;
    private int missingCapCount = 0;

    public CoraSessionJournal(Path baseSessionsDir) throws IOException {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        this.sessionDir = baseSessionsDir.resolve(stamp);
        this.latestDir = baseSessionsDir.resolve("latest");
        Files.createDirectories(this.sessionDir);
        Files.createDirectories(this.latestDir);
    }

    public Path getSessionDir() {
        return sessionDir;
    }

    private void appendJsonl(String filename, Map<String, Object> row) throws IOException {
        row.put("ts", Instant.now().toString());
        String line = GSON.toJson(row) + "\n";
        for (Path dir : new Path[]{sessionDir, latestDir}) {
            Files.writeString(dir.resolve(filename), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    public void logConversation(String prompt, String liveEyes, String modelReply, String spokenReply) throws IOException {
        conversationCount++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("prompt", prompt);
        m.put("live_eyes", liveEyes);
        m.put("model_reply", modelReply);
        m.put("spoken_reply", spokenReply);
        appendJsonl("conversations.jsonl", m);
    }

    public void logActionTrace(String tool, String args, String status, String reason) throws IOException {
        actionCount++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tool", tool);
        m.put("args", args);
        m.put("status", status);
        m.put("reason", reason);
        appendJsonl("action_trace.jsonl", m);
    }

    public void logPlayerCorrection(String correction, String recentEvents) throws IOException {
        correctionCount++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("correction", correction);
        m.put("recent_events", recentEvents);
        appendJsonl("player_corrections.jsonl", m);
    }

    public void logMissingCapability(String requestedAction, String detail) throws IOException {
        missingCapCount++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requested_action", requestedAction);
        m.put("detail", detail);
        appendJsonl("missing_capabilities.jsonl", m);
    }

    public Path writeSummary() throws IOException {
        String md = "# Cora Session Summary\n\n"
                + "- Conversations: " + conversationCount + "\n"
                + "- Actions traced: " + actionCount + "\n"
                + "- Player corrections: " + correctionCount + "\n"
                + "- Missing capabilities: " + missingCapCount + "\n";
        Path sum = sessionDir.resolve("SESSION_SUMMARY.md");
        Files.writeString(sum, md, StandardCharsets.UTF_8);
        Files.copy(sum, latestDir.resolve("SESSION_SUMMARY.md"), StandardCopyOption.REPLACE_EXISTING);
        return sum;
    }
}
