package com.nkaralus.airship.item;

import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.ship.ShipLauncher;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;

/** Launches the ship joined to a helm without boarding it (the pilot can then sit at the helm later). */
public class AssemblerWrenchItem extends Item {
    public AssemblerWrenchItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (!context.getLevel().getBlockState(context.getClickedPos()).is(ModBlocks.HELM.get())) {
            return InteractionResult.PASS;
        }
        if (!context.getLevel().isClientSide) {
            ShipLauncher.launch(context.getLevel(), context.getClickedPos(), null);
        }
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }
}
