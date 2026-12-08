package com.nkaralus.airship.cora;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where Cora's two local services come from, read from the shared model manifest ({@code ~/.forge_models.json}, or {@code FORGE_MODELS_JSON}).
 * <ul>
 *   <li>brain {@code :8082}: {@code llama_server.path} running the brain GGUF ({@code workers.brain.gguf_path}, else the first Qwen 3B / 4B GGUF the
 *       manifest lists, e.g. InvokeAI's Qwen3 4B text encoder), served under the model name Cora asks for.</li>
 *   <li>voice {@code :8085}: the java-forge-mcp CPU voice sidecar, {@code python -m java_forge_mcp.vision.cora_voice_server} (0 GB VRAM).</li>
 * </ul>
 * Env overrides win: {@code CORA_LLAMA_SERVER}, {@code CORA_BRAIN_GGUF}, {@code CORA_PYTHON}. A service whose pieces are missing comes back with a
 * {@link Service#problem()} and is never launched.
 */
public final class CoraServiceConfig {
    public static final int BRAIN_PORT = 8082;
    public static final int VOICE_PORT = 8085;
    /** The planner / co-worker port (Gemma's, when a Gemma GGUF is installed). Without Gemma a 3B Qwen may serve it; without either Cora runs single-brain. */
    public static final int COWORKER_PORT = 8081;
    public static final String BRAIN_MODEL_NAME = "qwen2.5-3b-instruct";
    private static final Pattern QWEN_3B = Pattern.compile("(?i).*qwen[^\\\\/]*?3b[^\\\\/]*\\.gguf$");
    private static final Pattern SMALL_QWEN = Pattern.compile("(?i).*qwen[^\\\\/]*?(3b|4b)[^\\\\/]*\\.gguf$");

    /** One service: its argv (empty when it cannot be launched), log file, and why not when {@code problem} is set. */
    public record Service(String name, int port, List<String> argv, Path log, @Nullable String problem) {
        public boolean launchable() {
            return problem == null && !argv.isEmpty();
        }
    }

    private CoraServiceConfig() {}

    public static Path manifestPath(Map<String, String> env) {
        String override = env.get("FORGE_MODELS_JSON");
        return override != null && !override.isBlank() ? Path.of(override) : Path.of(System.getProperty("user.home"), ".forge_models.json");
    }

    /** Both services, in launch order (brain first: it takes ~10 s to load, voice ~2 s). */
    public static List<Service> load(Path manifest, Map<String, String> env, Path logDir) {
        JsonObject root = null;
        String readProblem = null;
        try (Reader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            readProblem = "cannot read " + manifest + " (" + e.getClass().getSimpleName() + ")";
        }
        List<Service> services = new ArrayList<>();
        services.add(brain(root, readProblem, env, logDir.resolve("cora_brain.log")));
        services.add(voice(root, env, logDir.resolve("cora_voice.log")));
        Service coworker = coworker(root, env, logDir.resolve("cora_coworker.log"), services.get(0));
        if (coworker != null) {                                  // only when a 3B GGUF really is on disk: no Gemma file, no 3B file = no :8081 service, no error
            services.add(coworker);
        }
        return services;
    }

    private static Service brain(@Nullable JsonObject root, @Nullable String readProblem, Map<String, String> env, Path log) {
        String exe = firstExisting(env.get("CORA_LLAMA_SERVER"), root == null ? null : str(root, "llama_server", "path"));
        if (exe == null) {
            return new Service("brain", BRAIN_PORT, List.of(), log, readProblem != null ? readProblem : "llama-server not found (llama_server.path in the manifest)");
        }
        String gguf = firstExisting(env.get("CORA_BRAIN_GGUF"), root == null ? null : str(root, "workers", "brain", "gguf_path"));
        if (gguf == null && root != null) {
            gguf = smallQwen(root);
        }
        if (gguf == null && root != null) {
            gguf = scanDisk(root, SMALL_QWEN, null);             // the manifest names no file: look in the directories it scans
        }
        if (gguf == null) {
            return new Service("brain", BRAIN_PORT, List.of(), log, "no Qwen 3B / 4B GGUF (workers.brain.gguf_path or a listed text encoder)");
        }
        return new Service("brain", BRAIN_PORT, List.of(exe, "-m", gguf, "--alias", BRAIN_MODEL_NAME, "--port", String.valueOf(BRAIN_PORT),
                "-ngl", "99", "-c", "4096"), log, null);
    }

    /** A 3B Qwen GGUF (never the brain's own file) served on :8081 with {@code --no-mmap -c 2048} as a light planner, or null when there is none. */
    @Nullable
    private static Service coworker(@Nullable JsonObject root, Map<String, String> env, Path log, Service brain) {
        if (root == null || !brain.launchable()) {
            return null;
        }
        String exe = brain.argv().get(0);
        String brainGguf = brain.argv().get(2);
        String gemma = firstExisting(env.get("CORA_COWORKER_GGUF"), str(root, "workers", "eyes", "gguf_path"));
        if (gemma != null && !gemma.equals(brainGguf)) {                      // the manifest's :8081 model (Gemma 4 E2B): planner and teacher, no system role (the loop folds it)
            List<String> argv = new ArrayList<>(List.of(exe, "-m", gemma, "--alias", "gemma-coworker", "--port", String.valueOf(COWORKER_PORT), "-c", "2048", "-ngl", "99"));
            argv.addAll(loadModeArgs(exe));
            String mmproj = firstExisting(str(root, "workers", "eyes", "mmproj_path"));
            if (mmproj != null) {
                argv.addAll(List.of("--mmproj", mmproj));                       // with the vision projector Gemma can also read screenshots
            }
            return new Service("coworker", COWORKER_PORT, argv, log, null);
        }
        String gguf = null;
        if (gguf == null) {
            gguf = scanDisk(root, QWEN_3B, brainGguf);
        }
        if (gguf == null || gguf.equals(brainGguf)) {
            return null;
        }
        List<String> argv = new ArrayList<>(List.of(exe, "-m", gguf, "--alias", "qwen2.5-3b-coworker", "--port", String.valueOf(COWORKER_PORT), "-c", "2048", "-ngl", "99"));
        argv.addAll(loadModeArgs(exe));
        return new Service("coworker", COWORKER_PORT, argv, log, null);
    }

    /** "No mmap" for THIS llama-server build: {@code --no-mmap} on older builds, {@code -lm none} on newer ones (which reject --no-mmap and exit during startup). */
    static List<String> loadModeArgs(String exe) {
        try {
            Process p = new ProcessBuilder(exe, "--help").redirectErrorStream(true).start();
            String help = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
            if (help.contains("--no-mmap")) {
                return List.of("--no-mmap");
            }
            return help.contains("--load-mode") ? List.of("-lm", "none") : List.of();
        } catch (java.io.IOException | InterruptedException e) {
            return List.of("--no-mmap");
        }
    }

    /** The first file in the manifest's scan directories (three levels deep) whose name matches, except {@code skip}. */
    @Nullable
    private static String scanDisk(JsonObject root, Pattern wanted, @Nullable String skip) {
        if (!root.has("scan") || !root.get("scan").isJsonObject() || !root.getAsJsonObject("scan").has("dirs")) {
            return null;
        }
        for (JsonElement dir : root.getAsJsonObject("scan").getAsJsonArray("dirs")) {
            Path base = Path.of(dir.getAsString());
            if (!Files.isDirectory(base)) {
                continue;
            }
            try (var walk = Files.walk(base, 3)) {
                var hit = walk.filter(f -> Files.isRegularFile(f) && wanted.matcher(f.toString()).matches() && !f.toString().equals(skip))
                        .min(java.util.Comparator.<Path, Boolean>comparing(f -> !f.getFileName().toString().toLowerCase().contains("4b")).thenComparing(Path::toString));   // the 4B first, then by name: the same file every launch
                if (hit.isPresent()) {
                    return hit.get().toString();
                }
            } catch (IOException | RuntimeException ignored) {
                // an unreadable directory is skipped
            }
        }
        return null;
    }

    private static Service voice(@Nullable JsonObject root, Map<String, String> env, Path log) {
        if (root != null && root.has("voice")) {
            for (String part : new String[]{"stt", "tts"}) {
                String status = str(root, "voice", part, "status");
                if (status != null && !"READY".equals(status)) {
                    return new Service("voice", VOICE_PORT, List.of(), log, "voice." + part + " is " + status + " in the manifest");
                }
            }
        }
        String python = firstExisting(env.get("CORA_PYTHON"), root == null ? null : pythonFromBindings(root));
        if (python == null) {
            python = "python";                                   // on PATH; a failed spawn is reported, never thrown into the game
        }
        return new Service("voice", VOICE_PORT, List.of(python, "-m", "java_forge_mcp.vision.cora_voice_server"), log, null);
    }

    /** {@code ...\Python312\Lib\site-packages\llama_cpp} -> {@code ...\Python312\python.exe}. */
    @Nullable
    private static String pythonFromBindings(JsonObject root) {
        String pkg = str(root, "python_bindings", "llama_cpp_python", "path");
        if (pkg == null) {
            return null;
        }
        Path home = Path.of(pkg).getParent();                    // site-packages
        home = home == null ? null : home.getParent();           // Lib
        home = home == null ? null : home.getParent();           // the interpreter's home
        if (home == null) {
            return null;
        }
        Path exe = home.resolve(System.getProperty("os.name", "").toLowerCase().contains("win") ? "python.exe" : "bin/python3");
        return Files.isRegularFile(exe) ? exe.toString() : null;
    }

    @Nullable
    private static String smallQwen(JsonObject root) {
        List<String> candidates = new ArrayList<>();
        JsonObject workers = root.has("workers") && root.get("workers").isJsonObject() ? root.getAsJsonObject("workers") : new JsonObject();
        for (Map.Entry<String, JsonElement> w : workers.entrySet()) {
            if (w.getValue().isJsonObject() && w.getValue().getAsJsonObject().has("text_encoders")) {
                w.getValue().getAsJsonObject().getAsJsonArray("text_encoders").forEach(e -> candidates.add(e.getAsString()));
            }
        }
        for (String c : candidates) {
            if (SMALL_QWEN.matcher(c).matches() && Files.isRegularFile(Path.of(c))) {
                return c;
            }
        }
        return null;
    }

    @Nullable
    private static String firstExisting(@Nullable String... paths) {
        for (String p : paths) {
            if (p != null && !p.isBlank() && Files.isRegularFile(Path.of(p))) {
                return p;
            }
        }
        return null;
    }

    @Nullable
    private static String str(JsonObject root, String... keys) {
        JsonElement cur = root;
        for (String k : keys) {
            if (cur == null || !cur.isJsonObject() || !cur.getAsJsonObject().has(k)) {
                return null;
            }
            cur = cur.getAsJsonObject().get(k);
        }
        return cur != null && cur.isJsonPrimitive() ? cur.getAsString() : null;
    }
}
