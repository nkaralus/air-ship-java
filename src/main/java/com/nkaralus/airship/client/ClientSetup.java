package com.nkaralus.airship.client;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.registry.ModEntities;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;

@EventBusSubscriber(modid = AirshipMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() {}

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.AIRSHIP.get(), AirshipEntityRenderer::new);
        event.registerEntityRenderer(ModEntities.CANNONBALL.get(), NoopRenderer::new);
        event.registerEntityRenderer(com.nkaralus.airship.cora.CoraRegistry.CORA_BOT.get(), CoraBotRenderer::new);
        event.registerEntityRenderer(com.nkaralus.airship.cora.CoraRegistry.CORA_HOLOGRAM.get(), CoraHologramRenderer::new);
        event.registerEntityRenderer(com.nkaralus.airship.cora.CoraRegistry.BOBBY.get(), BobbyHoloRenderer::new);
        event.registerEntityRenderer(com.nkaralus.airship.cora.CoraRegistry.HOLO_BALL_ENTITY.get(), ctx -> new net.minecraft.client.renderer.entity.ThrownItemRenderer<>(ctx, 1.0f, true));
    }

    @SubscribeEvent
    public static void registerLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        event.registerLayerDefinition(CoraBotModel.LAYER, CoraBotModel::createLayer);
        event.registerLayerDefinition(BobbyHoloModel.LAYER, BobbyHoloModel::createLayer);
    }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        for (var key : ClientInput.KEYS) {
            event.register(key);
        }
    }
}
