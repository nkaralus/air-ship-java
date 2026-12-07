package com.nkaralus.airship.item;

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

public class ShipAssemblerWrenchItem extends Item {
    public ShipAssemblerWrenchItem(Properties properties) {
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
            ShipAssemblyCore.AssemblySummary summary = ShipAssemblyCore.scanStructure(level, pos, 512);
            player.displayClientMessage(
                    Component.translatable(
                            "message.airship.assembly_scan",
                            summary.totalBlocks(),
                            summary.balloonBlocks(),
                            summary.thrusterBlocks()
                    ),
                    true
            );
        }

        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
