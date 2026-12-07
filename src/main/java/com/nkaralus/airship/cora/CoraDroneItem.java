package com.nkaralus.airship.cora;

import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** The Cora Drone Core: use it to wake Cora as a drone at your side, or to call her back if she is already awake. It is never used up. */
public class CoraDroneItem extends Item {
    public CoraDroneItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide) {
            CoraCompanions.Result result = CoraCompanions.summon(player);
            player.displayClientMessage(Component.literal("[Cora] " + result.message()), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }
}
