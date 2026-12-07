package com.nkaralus.airship;

import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityMountEvent;

/** Sneak is "descend" for a pilot, so the vanilla sneak-to-dismount is vetoed; a pilot leaves by docking or the Leave Helm order. */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class ShipEvents {
    private ShipEvents() {}

    @SubscribeEvent
    public static void onDismount(EntityMountEvent event) {
        if (event.isDismounting() && event.getEntityMounting() instanceof Player player && event.getEntityBeingMounted() instanceof AirshipEntity ship
                && player.isShiftKeyDown() && ship.isPilot(player) && !ship.isDismountAllowed()) {
            event.setCanceled(true);
        }
    }
}
