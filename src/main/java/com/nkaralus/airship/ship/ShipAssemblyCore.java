package com.nkaralus.airship.ship;

import com.nkaralus.airship.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;

/**
 * Standalone ship-assembly core that scans connected non-air blocks
 * starting from an airship helm.
 */
public final class ShipAssemblyCore {
    public record AssemblySummary(int totalBlocks, int balloonBlocks, int thrusterBlocks) {}

    private ShipAssemblyCore() {}

    public static AssemblySummary scanStructure(Level level, BlockPos origin, int maxBlocks) {
        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        queue.add(origin);
        visited.add(origin);

        int balloons = 0;
        int thrusters = 0;

        while (!queue.isEmpty() && visited.size() < maxBlocks) {
            BlockPos current = queue.poll();
            BlockState state = level.getBlockState(current);
            if (state.is(ModBlocks.BALLOON_BLOCK.get())) {
                balloons++;
            } else if (state.is(ModBlocks.STEAM_THRUSTER.get())) {
                thrusters++;
            }

            for (Direction dir : Direction.values()) {
                BlockPos next = current.relative(dir);
                if (visited.contains(next)) {
                    continue;
                }
                BlockState nextState = level.getBlockState(next);
                if (!nextState.isAir() && nextState.getDestroySpeed(level, next) >= 0) {
                    visited.add(next);
                    queue.add(next);
                }
            }
        }

        return new AssemblySummary(visited.size(), balloons, thrusters);
    }
}
