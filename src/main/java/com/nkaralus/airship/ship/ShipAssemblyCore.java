package com.nkaralus.airship.ship;

import com.nkaralus.airship.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * Standalone ship-assembly core that flood-fills connected non-air blocks
 * starting from an airship helm.
 */
public final class ShipAssemblyCore {
    public record CapturedBlock(int dx, int dy, int dz, BlockState state) {}

    public record AssemblyResult(
            List<CapturedBlock> blocks,
            int balloonBlocks,
            int thrusterBlocks,
            int cannonBlocks
    ) {}

    private ShipAssemblyCore() {}

    public static AssemblyResult captureStructure(Level level, BlockPos origin, int maxBlocks) {
        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        List<CapturedBlock> captured = new ArrayList<>();
        queue.add(origin);
        visited.add(origin);

        int balloons = 0;
        int thrusters = 0;
        int cannons = 0;

        while (!queue.isEmpty() && visited.size() <= maxBlocks) {
            BlockPos current = queue.poll();
            BlockState state = level.getBlockState(current);
            captured.add(new CapturedBlock(
                    current.getX() - origin.getX(),
                    current.getY() - origin.getY(),
                    current.getZ() - origin.getZ(),
                    state
            ));

            if (state.is(ModBlocks.BALLOON_BLOCK.get())) {
                balloons++;
            } else if (state.is(ModBlocks.STEAM_THRUSTER.get())) {
                thrusters++;
            } else if (state.is(ModBlocks.CANNON.get())) {
                cannons++;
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

        return new AssemblyResult(captured, balloons, thrusters, cannons);
    }
}
