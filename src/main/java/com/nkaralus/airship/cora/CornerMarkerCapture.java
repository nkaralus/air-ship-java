package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Corner-Marker 20-block-tall area copy (`[minX..maxX, baseY..baseY+20, minZ..maxZ]`).
 */
public final class CornerMarkerCapture {
    public static final int DEFAULT_HEIGHT = 20;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class AreaStructure {
        public String name;
        public int width;
        public int height;
        public int length;
        public List<HoloHelmBlueprintStore.SavedBlock> blocks = new ArrayList<>();
    }

    private CornerMarkerCapture() {}

    public static AreaStructure capture20Tall(ServerLevel level, BlockPos cornerA, BlockPos cornerB, String name) {
        int minX = Math.min(cornerA.getX(), cornerB.getX());
        int maxX = Math.max(cornerA.getX(), cornerB.getX());
        int minZ = Math.min(cornerA.getZ(), cornerB.getZ());
        int maxZ = Math.max(cornerA.getZ(), cornerB.getZ());
        int baseY = Math.min(cornerA.getY(), cornerB.getY());
        int topY = baseY + DEFAULT_HEIGHT;

        AreaStructure st = new AreaStructure();
        st.name = name;
        st.width = maxX - minX + 1;
        st.height = DEFAULT_HEIGHT;
        st.length = maxZ - minZ + 1;

        for (int x = minX; x <= maxX; x++) {
            for (int y = baseY; y < topY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    BlockState bs = level.getBlockState(p);
                    if (!bs.isAir()) {
                        st.blocks.add(new HoloHelmBlueprintStore.SavedBlock(
                                x - minX, y - baseY, z - minZ,
                                BuiltInRegistries.BLOCK.getKey(bs.getBlock()).toString()));
                    }
                }
            }
        }
        level.sendParticles(ParticleTypes.END_ROD, minX + 0.5, baseY + 1.0, minZ + 0.5, 4, 0.1, 0.5, 0.1, 0.0);
        level.sendParticles(ParticleTypes.END_ROD, maxX + 0.5, baseY + 1.0, maxZ + 0.5, 4, 0.1, 0.5, 0.1, 0.0);
        return st;
    }

    public static Path save(AreaStructure st, Path scriptsDir) throws IOException {
        Files.createDirectories(scriptsDir);
        Path out = scriptsDir.resolve(st.name.replaceAll("[^A-Za-z0-9_-]", "_") + ".json");
        Files.writeString(out, GSON.toJson(st), StandardCharsets.UTF_8);
        return out;
    }
}
