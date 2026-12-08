package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Holo Helm (`airship:holo_helm`) automatic ship blueprint & block-layout store:
 * flood-fills connected non-air blocks and persists to `run/cora_blueprints/<ship_id>.json`.
 */
public final class HoloHelmBlueprintStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final int MAX_FLOOD_BLOCKS = 4500;

    public static final class SavedBlock {
        public int dx, dy, dz;
        public String block;
        public SavedBlock(int dx, int dy, int dz, String block) {
            this.dx = dx; this.dy = dy; this.dz = dz; this.block = block;
        }
    }

    public static final class SavedAirshipBlueprint {
        public String shipId;
        public int blockCount;
        public List<SavedBlock> blocks = new ArrayList<>();
    }

    private HoloHelmBlueprintStore() {}

    public static SavedAirshipBlueprint captureConnectedShip(ServerLevel level, BlockPos helmPos, String shipId) {
        SavedAirshipBlueprint bp = new SavedAirshipBlueprint();
        bp.shipId = shipId;
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(helmPos);
        visited.add(helmPos);

        while (!queue.isEmpty() && bp.blocks.size() < MAX_FLOOD_BLOCKS) {
            BlockPos cur = queue.poll();
            BlockState st = level.getBlockState(cur);
            if (st.isAir()) continue;
            bp.blocks.add(new SavedBlock(
                    cur.getX() - helmPos.getX(),
                    cur.getY() - helmPos.getY(),
                    cur.getZ() - helmPos.getZ(),
                    BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString()));

            for (BlockPos nb : new BlockPos[]{
                    cur.above(), cur.below(), cur.north(), cur.south(), cur.east(), cur.west()}) {
                if (visited.add(nb) && !level.getBlockState(nb).isAir()) {
                    queue.add(nb);
                }
            }
        }
        bp.blockCount = bp.blocks.size();
        return bp;
    }

    public static Path save(SavedAirshipBlueprint bp, Path blueprintsDir) throws IOException {
        Files.createDirectories(blueprintsDir);
        Path out = blueprintsDir.resolve(bp.shipId.replaceAll("[^A-Za-z0-9_-]", "_") + ".json");
        Files.writeString(out, GSON.toJson(bp), StandardCharsets.UTF_8);
        return out;
    }

    public static SavedAirshipBlueprint load(Path path) throws IOException {
        return GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), SavedAirshipBlueprint.class);
    }
}
