package com.nkaralus.airship;

import com.mojang.logging.LogUtils;
import com.nkaralus.airship.cora.CoraMuleBridge;
import com.nkaralus.airship.cora.CoraRegistry;
import com.nkaralus.airship.cora.CoraServiceLauncher;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModCreativeTabs;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.registry.ModItems;
import com.nkaralus.airship.telemetry.ForgeTelemetryBridge;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

@Mod(AirshipMod.MOD_ID)
public class AirshipMod {
    public static final String MOD_ID = "airship";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AirshipMod(IEventBus modEventBus) {
        CoraRegistry.init(modEventBus);                       // loads Cora's entities, emitter and drone core into the registers below
        ModBlocks.BLOCKS.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModEntities.ENTITIES.register(modEventBus);
        ModCreativeTabs.CREATIVE_MODE_TABS.register(modEventBus);
        // Cora live telemetry: 1 s server-tick sampler + uncaught-exception reporter (dev environments only, see ForgeTelemetryBridge).
        ForgeTelemetryBridge.install(MOD_ID, AirshipEntity::activeShips);
        // The one /cora tree (chat, idea, voice, dock, follow, and the operator-only status / note of the telemetry bridge).
        NeoForge.EVENT_BUS.addListener(CoraMuleBridge::onRegisterCommands);
        // Cora's :8082 brain and :8085 voice: health-checked (and started if missing) on a virtual thread; stopped with the JVM if we started them.
        modEventBus.addListener((net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent e) ->
                CoraServiceLauncher.install(net.neoforged.fml.loading.FMLPaths.GAMEDIR.get()));
        LOGGER.info("Airship mod initialized.");
    }
}
