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
        /** Registry id, e.g. {@code minecraft:oak_stairs}. */
        public String block;
        /** Every block-state property as {@code facing=north,half=bottom,shape=straight}; empty for a stateless block (and for old files, which restore the default state). */
        public String state = "";

        public SavedBlock(int dx, int dy, int dz, String block) {
            this.dx = dx; this.dy = dy; this.dz = dz; this.block = block;
        }

        public SavedBlock(int dx, int dy, int dz, BlockState st) {
            this(dx, dy, dz, BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
            this.state = propertiesOf(st);
        }

        /** The exact saved state (stairs, slabs, facing, trapdoors, fences...), or the block's default state when the id is unknown. */
        public BlockState toBlockState() {
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(block);
            if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }
            BlockState st = BuiltInRegistries.BLOCK.get(id).defaultBlockState();
            if (state == null || state.isEmpty()) {
                return st;
            }
            for (String pair : state.split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                var prop = st.getBlock().getStateDefinition().getProperty(pair.substring(0, eq));
                if (prop != null) {
                    st = withProperty(st, prop, pair.substring(eq + 1));
                }
            }
            return st;
        }

        private static <T extends Comparable<T>> BlockState withProperty(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop, String value) {
            return prop.getValue(value).map(v -> st.setValue(prop, v)).orElse(st);
        }
    }

    static String propertiesOf(BlockState st) {
        StringBuilder sb = new StringBuilder();
        for (var prop : st.getProperties()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(prop.getName()).append('=').append(propertyName(st, prop));
        }
        return sb.toString();
    }

    private static <T extends Comparable<T>> String propertyName(BlockState st, net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return prop.getName(st.getValue(prop));
    }

    public static final class SavedAirshipBlueprint {
        public String shipId;
        public int blockCount;
        /** True when the hull had more than {@link #MAX_FLOOD_BLOCKS} blocks and the rest was not saved. */
        public boolean truncated;
        public List<SavedBlock> blocks = new ArrayList<>();
    }

    private HoloHelmBlueprintStore() {}

    /**
     * The hull around {@code helmPos}, scanned with the assembler's own rules ({@link com.nkaralus.airship.ship.ShipAssemblyCore#captureStructure}):
     * terrain (dirt, stone, sand, water, leaves, ores...) and the dock a Landing Slab / Clamp belongs to are never taken, so a docked ship does not
     * grab the ground. Every block keeps its full block state.
     */
    public static SavedAirshipBlueprint captureConnectedShip(ServerLevel level, BlockPos helmPos, String shipId) {
        SavedAirshipBlueprint bp = new SavedAirshipBlueprint();
        bp.shipId = shipId;
        var result = com.nkaralus.airship.ship.ShipAssemblyCore.captureStructure(level, helmPos, MAX_FLOOD_BLOCKS);
        for (var c : result.blocks()) {
            bp.blocks.add(new SavedBlock(c.dx(), c.dy(), c.dz(), c.state()));
        }
        bp.truncated = result.tooBig();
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
