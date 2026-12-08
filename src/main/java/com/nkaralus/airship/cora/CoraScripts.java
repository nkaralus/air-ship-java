package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.FMLPaths;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Captures a building as data and builds it again. {@link #scan} reads every non-air block state (with its properties) of a box, relative to the box's
 * lowest corner, and writes two files: a replayable Cora script ({@code run/cora_scripts/<name>.json}: ordered FILL_STRUCTURE steps of at most 64 blocks,
 * bottom layer first) and, when the project's source tree is next to the game folder, a structure file for the mod
 * ({@code src/main/resources/data/airship/structures/<name>.json}: size, palette, [x, y, z, palette index] blocks). {@link #replay} runs a script at an origin.
 * Contents of containers and other block-entity data are not captured, only the blocks.
 */
public final class CoraScripts {
    public static final int MAX_SCAN_VOLUME = 200_000;
    public static final int MAX_STEP_BLOCKS = CoraWorldExecutor.MAX_BLOCKS_PER_PLAN;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path scriptsDirOverride;
    private static Path structuresDirOverride;
    private static boolean structuresDisabled;

    /** What a scan wrote. */
    public record Scan(String name, BlockPos min, BlockPos max, int blocks, Map<String, Integer> palette, Path script, @Nullable Path structure) {}

    private CoraScripts() {}

    /** For tests: where the files go ({@code structures} null = none). */
    public static void setDirsForTest(@Nullable Path scripts, @Nullable Path structures) {
        scriptsDirOverride = scripts;
        structuresDirOverride = structures;
        structuresDisabled = scripts != null && structures == null;
    }

    public static Path scriptsDir() {
        return scriptsDirOverride != null ? scriptsDirOverride : FMLPaths.GAMEDIR.get().resolve("cora_scripts");
    }

    /** {@code <project>/src/main/resources/data/airship/structures} when running from the source tree (the game folder is {@code <project>/run}), else null. */
    @Nullable
    public static Path structuresDir() {
        if (structuresDirOverride != null) {
            return structuresDirOverride;
        }
        if (structuresDisabled) {
            return null;
        }
        Path project = FMLPaths.GAMEDIR.get().toAbsolutePath().getParent();
        Path resources = project == null ? null : project.resolve("src/main/resources");
        return resources != null && Files.isDirectory(resources) ? resources.resolve("data/airship/structures") : null;
    }

    public static String safeName(String name) {
        String n = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_-]", "_");
        return n.isEmpty() ? "building" : n;
    }

    /** Reads the box between two corners (any order) and writes the script and structure files. */
    public static Scan scan(ServerLevel level, String rawName, BlockPos a, BlockPos b) throws IOException {
        String name = safeName(rawName);
        BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        BlockPos max = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        long volume = (long) (max.getX() - min.getX() + 1) * (max.getY() - min.getY() + 1) * (max.getZ() - min.getZ() + 1);
        if (volume > MAX_SCAN_VOLUME) {
            throw new IllegalArgumentException("that box is " + volume + " blocks; the limit is " + MAX_SCAN_VOLUME);
        }
        Map<String, Integer> palette = new LinkedHashMap<>();
        List<int[]> blocks = new ArrayList<>();
        for (int y = min.getY(); y <= max.getY(); y++) {
            for (int x = min.getX(); x <= max.getX(); x++) {
                for (int z = min.getZ(); z <= max.getZ(); z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) {
                        continue;
                    }
                    String key = PlayerInteractionMemory.stateString(state);
                    palette.merge(key, 1, Integer::sum);
                    blocks.add(new int[]{x - min.getX(), y - min.getY(), z - min.getZ(), new ArrayList<>(palette.keySet()).indexOf(key)});
                }
            }
        }
        List<String> paletteList = new ArrayList<>(palette.keySet());
        int[] size = {max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1};

        // the replayable script: per layer (bottom first), per palette entry, at most 64 blocks a step
        JsonArray steps = new JsonArray();
        blocks.sort(Comparator.<int[]>comparingInt(v -> v[1]).thenComparingInt(v -> v[3]).thenComparingInt(v -> v[0]).thenComparingInt(v -> v[2]));
        int i = 0;
        while (i < blocks.size()) {
            int y = blocks.get(i)[1];
            int idx = blocks.get(i)[3];
            JsonArray positions = new JsonArray();
            while (i < blocks.size() && blocks.get(i)[1] == y && blocks.get(i)[3] == idx && positions.size() < MAX_STEP_BLOCKS) {
                int[] v = blocks.get(i++);
                JsonArray p = new JsonArray();
                p.add(v[0]);
                p.add(v[1]);
                p.add(v[2]);
                positions.add(p);
            }
            JsonObject args = new JsonObject();
            args.addProperty("shape", "blocks");
            args.addProperty("block_id", paletteList.get(idx));
            args.add("positions", positions);
            JsonObject step = new JsonObject();
            step.addProperty("tool", "FILL_STRUCTURE");
            step.add("args", args);
            steps.add(step);
        }
        JsonObject script = new JsonObject();
        script.addProperty("name", name);
        script.addProperty("format", "cora-script/1");
        script.add("size", intArray(size));
        script.addProperty("origin", "lowest corner: pass x, y, z to place it elsewhere");
        script.addProperty("blocks", blocks.size());
        script.add("steps", steps);
        Path scriptPath = scriptsDir().resolve(name + ".json");
        Files.createDirectories(scriptPath.getParent());
        Files.writeString(scriptPath, GSON.toJson(script), StandardCharsets.UTF_8);

        Path structurePath = null;
        Path structures = structuresDir();
        if (structures != null) {
            JsonObject structure = new JsonObject();
            structure.addProperty("name", name);
            structure.add("size", intArray(size));
            JsonArray pal = new JsonArray();
            paletteList.forEach(pal::add);
            structure.add("palette", pal);
            JsonArray list = new JsonArray();
            blocks.stream().sorted(Comparator.<int[]>comparingInt(v -> v[1]).thenComparingInt(v -> v[0]).thenComparingInt(v -> v[2])).forEach(v -> list.add(intArray(v)));
            structure.add("blocks", list);
            structurePath = structures.resolve(name + ".json");
            Files.createDirectories(structures);
            Files.writeString(structurePath, GSON.toJson(structure), StandardCharsets.UTF_8);
        }
        return new Scan(name, min, max, blocks.size(), palette, scriptPath, structurePath);
    }

    private static JsonArray intArray(int[] v) {
        JsonArray a = new JsonArray();
        for (int n : v) {
            a.add(n);
        }
        return a;
    }

    /** {@code 12x minecraft:stone, 4x minecraft:oak_stairs[facing=north,...]} (at most the first {@code limit} entries). */
    public static String paletteSummary(Map<String, Integer> palette, int limit) {
        List<String> parts = new ArrayList<>();
        palette.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(limit).forEach(e -> parts.add(e.getValue() + "x " + e.getKey()));
        return String.join(", ", parts) + (palette.size() > limit ? ", +" + (palette.size() - limit) + " more" : "");
    }

    /** Builds a saved script with its lowest corner at {@code origin}; each step has its own 64-block budget. Returns what was built, or "Blocked: why". */
    public static String replay(ServerLevel level, @Nullable ServerPlayer actor, String rawName, BlockPos origin) {
        Path file = scriptsDir().resolve(safeName(rawName) + ".json");
        if (!Files.isRegularFile(file)) {
            return "Blocked: there is no script called " + safeName(rawName) + " (looked in " + scriptsDir() + ")";
        }
        JsonObject script;
        try {
            script = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            return "Blocked: could not read the script " + file.getFileName() + " (" + e.getClass().getSimpleName() + ")";
        }
        if (!script.has("steps") || !script.get("steps").isJsonArray()) {
            return "Blocked: " + file.getFileName() + " is not a Cora building script (it has no steps)";
        }
        int placed = 0;
        int steps = 0;
        String firstProblem = null;
        for (var e : script.getAsJsonArray("steps")) {
            JsonObject step = e.getAsJsonObject();
            JsonObject args = step.getAsJsonObject("args").deepCopy();
            args.addProperty("x", origin.getX());
            args.addProperty("y", origin.getY());
            args.addProperty("z", origin.getZ());
            String result = CoraWorldExecutor.fillOrBuild(level, actor, args, new CoraWorldExecutor.Budget());
            steps++;
            if (result.startsWith("Placed ")) {
                placed += Integer.parseInt(result.split(" ")[1]);
            } else if (firstProblem == null) {
                firstProblem = result.replaceFirst("^Blocked: ?", "");
            }
        }
        if (placed == 0) {
            return "Blocked: placed nothing from " + file.getFileName() + (firstProblem == null ? "" : " (" + firstProblem + ")");
        }
        return "Built " + placed + " blocks from " + safeName(rawName) + " in " + steps + " steps at [" + origin.getX() + "," + origin.getY() + "," + origin.getZ() + "]"
                + (firstProblem == null ? "" : " (some blocks skipped: " + firstProblem + ")");
    }
}
