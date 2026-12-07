package com.nkaralus.airship.ship;

import com.nkaralus.airship.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * The hull scan: a flood fill from the helm over every connected block that is not terrain, with the same rules as the Bedrock add-on's floodHull.
 * Terrain (dirt, stone, sand, water, leaves, ores...) is never taken, so a docked ship does not carry the ground it rests on. A Landing Slab or Landing
 * Clamp is taken only from the block directly under the hull's own block above it and the scan never spreads out of one.
 */
public final class ShipAssemblyCore {
    /** A captured block with its block entity data (chest / barrel / furnace contents travel with the ship), or null. */
    public record CapturedBlock(int dx, int dy, int dz, BlockState state, @Nullable CompoundTag blockEntity) {
        public CapturedBlock(int dx, int dy, int dz, BlockState state) {
            this(dx, dy, dz, state, null);
        }
    }

    public record AssemblyResult(
            List<CapturedBlock> blocks,
            int balloonBlocks,
            int thrusterBlocks,
            int cannonBlocks,
            boolean tooBig
    ) {
        public AssemblyResult(List<CapturedBlock> blocks, int balloonBlocks, int thrusterBlocks, int cannonBlocks) {
            this(blocks, balloonBlocks, thrusterBlocks, cannonBlocks, false);
        }
    }

    private static final Set<Block> TERRAIN = Set.of(
            Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.COARSE_DIRT, Blocks.PODZOL, Blocks.MYCELIUM, Blocks.ROOTED_DIRT, Blocks.MUD,
            Blocks.STONE, Blocks.DEEPSLATE, Blocks.TUFF, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.CALCITE,
            Blocks.SAND, Blocks.RED_SAND, Blocks.SANDSTONE, Blocks.RED_SANDSTONE, Blocks.GRAVEL, Blocks.CLAY, Blocks.BEDROCK,
            Blocks.WATER, Blocks.LAVA, Blocks.NETHERRACK, Blocks.END_STONE, Blocks.SNOW, Blocks.SNOW_BLOCK, Blocks.ICE, Blocks.PACKED_ICE,
            Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN, Blocks.DEAD_BUSH
    );

    private ShipAssemblyCore() {}

    /** Natural ground and decoration: never part of a hull. */
    public static boolean isTerrain(BlockState state) {
        if (TERRAIN.contains(state.getBlock())) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return path.endsWith("_ore") || state.is(BlockTags.LEAVES);
    }

    private static boolean isBoundary(BlockState state) {
        return state.is(ModBlocks.LANDING_SLAB.get()) || state.is(ModBlocks.LANDING_CLAMP.get());
    }

    /** True when a horizontal neighbour is a Landing Slab or Clamp: that block belongs to the pad / dock the hull rests on. */
    private static boolean besideLandingBlock(Level level, BlockPos pos) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (isBoundary(level.getBlockState(pos.relative(side)))) {
                return true;
            }
        }
        return false;
    }

    /** No neighbour shape updates and no drops: a lantern or torch must not pop off while the hull around it is lifted out. */
    public static final int QUIET_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    public static AssemblyResult captureStructure(Level level, BlockPos origin, int maxBlocks) {
        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        List<CapturedBlock> captured = new ArrayList<>();
        queue.add(origin);
        visited.add(origin);

        int balloons = 0;
        int thrusters = 0;
        int cannons = 0;

        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            BlockState state = level.getBlockState(current);
            if (captured.size() >= maxBlocks) {
                return new AssemblyResult(captured, balloons, thrusters, cannons, true);
            }
            captured.add(new CapturedBlock(
                    current.getX() - origin.getX(),
                    current.getY() - origin.getY(),
                    current.getZ() - origin.getZ(),
                    state,
                    blockEntityTag(level, current)
            ));

            if (state.is(BlockTags.WOOL)) {
                balloons++;
            } else if (state.is(Blocks.REDSTONE_BLOCK) || state.is(Blocks.MAGMA_BLOCK)) {
                thrusters++;
            } else if (state.is(ModBlocks.AIRSHIP_CANNON.get())) {
                cannons++;
            }

            if (isBoundary(state)) {
                continue;                                          // taken, never spread from
            }
            for (Direction dir : Direction.values()) {
                BlockPos next = current.relative(dir);
                if (visited.contains(next)) {
                    continue;
                }
                BlockState nextState = level.getBlockState(next);
                if (nextState.isAir() || nextState.getDestroySpeed(level, next) < 0) {
                    continue;
                }
                if (isBoundary(nextState)) {
                    if (dir == Direction.UP) {                     // a slab or clamp is part of this hull only when it sits on top of it
                        visited.add(next);
                        queue.add(next);
                    }
                    continue;
                }
                if (isTerrain(nextState)) {
                    continue;
                }
                if (dir == Direction.DOWN && besideLandingBlock(level, next)) {
                    continue;                                      // the dock around a landing pad under the belly: never entered from above
                }
                visited.add(next);
                queue.add(next);
            }
        }

        return new AssemblyResult(captured, balloons, thrusters, cannons, false);
    }

    /** Saves a block entity (and empties it, so removing the block drops nothing). */
    @Nullable
    private static CompoundTag blockEntityTag(Level level, BlockPos pos) {
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity == null) {
            return null;
        }
        return entity.saveWithFullMetadata(level.registryAccess());
    }

    /** Removes a captured block from the world without dropping its contents (they stay in the ship's grid). */
    public static void removeCaptured(Level level, BlockPos pos) {
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity != null) {
            Clearable.tryClear(entity);
        }
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), QUIET_FLAGS);
    }
}
