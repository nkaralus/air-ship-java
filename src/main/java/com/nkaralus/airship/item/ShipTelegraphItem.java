package com.nkaralus.airship.item;

import com.nkaralus.airship.client.ClientHooks;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** The Ship Telegraph (an item, as in the Bedrock add-on): use it aboard a flying ship to open the Flight Controls screen. */
public class ShipTelegraphItem extends Item {
    public ShipTelegraphItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.getVehicle() instanceof AirshipEntity) {
            if (level.isClientSide) {
                ClientHooks.openFlightControls();
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        return InteractionResultHolder.pass(stack);
    }
}
