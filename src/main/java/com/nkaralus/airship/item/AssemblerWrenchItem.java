package com.nkaralus.airship.item;

import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

public class AssemblerWrenchItem extends Item {
    public AssemblerWrenchItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        Player player = context.getPlayer();
        BlockState state = level.getBlockState(pos);

        if (!state.is(ModBlocks.HELM.get())) {
            return InteractionResult.PASS;
        }

        if (!level.isClientSide && player != null) {
            ShipAssemblyCore.AssemblyResult result = ShipAssemblyCore.captureStructure(level, pos, 3000);
            AirshipEntity.assembleFromWorld(level, pos, result);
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
