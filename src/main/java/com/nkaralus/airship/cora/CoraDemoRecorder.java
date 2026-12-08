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
 * "Watch & Learn From Me" demonstration recorder -> `run/cora_scripts/<name>.json`.
 * Records player events (OPEN_CONTAINER, TRANSFER_ITEM, PLACE_BLOCK, BREAK_BLOCK, USE_HELM)
 * and compiles them into parameterized, replayable JSON scripts.
 */
public final class CoraDemoRecorder {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class DemoStep {
        public String event;
        public String target;
        public String itemOrBlock;
        public int count;

        public DemoStep(String event, String target, String itemOrBlock, int count) {
            this.event = event;
            this.target = target;
            this.itemOrBlock = itemOrBlock;
            this.count = count;
        }
    }

    public static final class DemoScript {
        public String name;
        public List<DemoStep> steps = new ArrayList<>();
    }

    private static final CoraDemoRecorder SHARED = new CoraDemoRecorder();

    /** The one recorder the game uses (PlayerInteractionMemory feeds it while it records). */
    public static CoraDemoRecorder shared() {
        return SHARED;
    }

    public synchronized int size() {
        return buffer.size();
    }

    private boolean recording = false;
    private final List<DemoStep> buffer = new ArrayList<>();

    public void startRecording() {
        recording = true;
        buffer.clear();
    }

    public boolean isRecording() {
        return recording;
    }

    public synchronized void recordEvent(String event, String target, String itemOrBlock, int count) {
        if (!recording) return;
        buffer.add(new DemoStep(event, target, itemOrBlock, count));
    }

    public Path saveScript(String scriptName, Path scriptsDir) throws IOException {
        recording = false;
        Files.createDirectories(scriptsDir);
        DemoScript script = new DemoScript();
        script.name = scriptName;
        script.steps.addAll(buffer);
        Path out = scriptsDir.resolve(scriptName.replaceAll("[^A-Za-z0-9_-]", "_") + ".json");
        Files.writeString(out, GSON.toJson(script), StandardCharsets.UTF_8);
        return out;
    }

    public static DemoScript loadScript(Path path) throws IOException {
        return GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), DemoScript.class);
    }
}
