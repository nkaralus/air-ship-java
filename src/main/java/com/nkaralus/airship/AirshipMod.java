package com.nkaralus.airship;

import com.mojang.logging.LogUtils;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.registry.ModItems;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

@Mod(AirshipMod.MOD_ID)
public class AirshipMod {
    public static final String MOD_ID = "airship";
    public static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> AIRSHIP_TAB =
            CREATIVE_MODE_TABS.register("airship_tab", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.airship"))
                    .withTabsBefore(CreativeModeTabs.COMBAT)
                    .icon(() -> ModItems.ASSEMBLER_WRENCH.get().getDefaultInstance())
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.HELM.get());
                        output.accept(ModItems.BALLOON_BLOCK.get());
                        output.accept(ModItems.STEAM_THRUSTER.get());
                        output.accept(ModItems.CANNON.get());
                        output.accept(ModItems.ASSEMBLER_WRENCH.get());
                    })
                    .build());

    public AirshipMod(IEventBus modEventBus) {
        ModBlocks.BLOCKS.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModEntities.ENTITIES.register(modEventBus);
        CREATIVE_MODE_TABS.register(modEventBus);
        LOGGER.info("Airship mod initialized.");
    }
}
