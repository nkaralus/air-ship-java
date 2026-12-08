package com.nkaralus.airship.item;

import com.nkaralus.airship.client.ClientHooks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** Pop-up Area Navigator Map: use it to open the radar, click a waypoint and send the ship there on autopilot (only the pilot's order is obeyed). */
public class NavigatorMapItem extends Item {
    public NavigatorMapItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide) {
            ClientHooks.openNavigatorScreen();
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }
}
