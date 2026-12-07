package com.nkaralus.airship.ship;

import com.nkaralus.airship.block.HelmBlock;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;

/** Launching a docked ship: scan the hull from the helm, turn it into one flying AirshipEntity and seat the player at the wheel. */
public final class ShipLauncher {
    private ShipLauncher() {}

    /** Server side. Returns the new ship, or null when the hull is too big (the player is told) or the block is not a helm. */
    @Nullable
    public static AirshipEntity launch(Level level, BlockPos helm, @Nullable Player player) {
        BlockState state = level.getBlockState(helm);
        if (!(state.getBlock() instanceof HelmBlock)) {
            return null;
        }
        ShipAssemblyCore.AssemblyResult result = ShipAssemblyCore.captureStructure(level, helm, ShipTuning.MAX_HULL_BLOCKS);
        if (result.tooBig()) {
            if (player != null) {
                player.displayClientMessage(Component.translatable("message.airship.too_big", ShipTuning.MAX_HULL_BLOCKS), true);
            }
            return null;
        }
        Direction heading = state.getValue(HelmBlock.FACING);
        AirshipEntity ship = AirshipEntity.assembleFromWorld(level, helm, result, heading);
        if (player != null) {
            ship.boardAsPilot(player);
            player.displayClientMessage(
                    Component.translatable("message.airship.assembled", ship.getTier().label(), result.blocks().size(), result.balloonBlocks(), result.thrusterBlocks(), result.cannonBlocks()),
                    true
            );
        }
        return ship;
    }
}
