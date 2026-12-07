package com.nkaralus.airship.block;

import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

public class HelmBlock extends Block {
    public HelmBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (!level.isClientSide) {
            ShipAssemblyCore.AssemblyResult result = ShipAssemblyCore.captureStructure(level, pos, 3000);
            AirshipEntity ship = AirshipEntity.assembleFromWorld(level, pos, result);
            player.startRiding(ship);
            player.displayClientMessage(
                    Component.translatable(
                            "message.airship.assembled",
                            result.blocks().size(),
                            result.balloonBlocks(),
                            result.thrusterBlocks(),
                            result.cannonBlocks()
                    ),
                    true
            );
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
