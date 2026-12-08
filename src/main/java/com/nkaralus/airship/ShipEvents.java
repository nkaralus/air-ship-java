package com.nkaralus.airship;

import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityMountEvent;

/**
 * Left Shift leaves the Helm (vanilla sneak-to-dismount, placed on the deck by {@link AirshipEntity#getDismountLocationForPassenger}). The one veto:
 * while the pilot is holding the descend key (Ctrl) a Shift that arrives with it must not throw them out of the seat mid-descent.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class ShipEvents {
    private ShipEvents() {}

    @SubscribeEvent
    public static void onDismount(EntityMountEvent event) {
        if (event.isDismounting() && event.getEntityMounting() instanceof Player player && event.getEntityBeingMounted() instanceof AirshipEntity ship
                && player.isShiftKeyDown() && ship.isPilot(player) && ship.isDescending() && !ship.isDismountAllowed()) {
            event.setCanceled(true);
        }
    }
}
