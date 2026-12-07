package com.nkaralus.airship.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.network.FireCannonsPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Cannon firing input for a seated pilot: the "Fire Ship Cannons" key (default R) or a left-click while riding an airship.
 * The client only sends the (empty) request; the server checks the seat and the cooldown.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID, value = Dist.CLIENT)
public final class ClientInput {
    public static final KeyMapping FIRE_CANNONS = new KeyMapping("key.airship.fire_cannons", InputConstants.KEY_R, "key.categories.airship");

    private ClientInput() {}

    private static boolean seatedOnAirship() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getVehicle() instanceof AirshipEntity;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        while (FIRE_CANNONS.consumeClick()) {
            if (seatedOnAirship()) {
                PacketDistributor.sendToServer(new FireCannonsPayload());
            }
        }
    }

    @SubscribeEvent
    public static void onLeftClick(InputEvent.InteractionKeyMappingTriggered event) {
        if (event.isAttack() && seatedOnAirship()) {
            PacketDistributor.sendToServer(new FireCannonsPayload());
            event.setSwingHand(true);
            event.setCanceled(true);          // the click fires the guns instead of punching the air
        }
    }
}
