package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModCreativeTabs {
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, AirshipMod.MOD_ID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> AIRSHIPS_TAB =
            CREATIVE_MODE_TABS.register("airships_tab", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.airship"))
                    .withTabsBefore(CreativeModeTabs.COMBAT)
                    .icon(() -> ModItems.HELM.get().getDefaultInstance())
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.HELM.get());
                        output.accept(ModItems.AIRSHIP_CANNON.get());
                        output.accept(ModItems.CREW_SEAT.get());
                        output.accept(ModItems.LANDING_SLAB.get());
                        output.accept(ModItems.LANDING_CLAMP.get());
                        output.accept(ModItems.SHIP_TELEGRAPH.get());
                        output.accept(ModItems.ASSEMBLER_WRENCH.get());
                        output.accept(ModItems.NAVIGATOR_MAP.get());
                        output.accept(ModItems.HOLO_HELM.get());
                        output.accept(ModItems.CORNER_MARKER.get());
                        output.accept(ModItems.FIGHTER_KIT.get());
                        output.accept(ModItems.CORVETTE_KIT.get());
                        output.accept(ModItems.FRIGATE_KIT.get());
                        output.accept(com.nkaralus.airship.cora.CoraRegistry.CORA_DRONE.get());
                        output.accept(com.nkaralus.airship.cora.CoraRegistry.HOLO_EMITTER_ITEM.get());
                        output.accept(com.nkaralus.airship.cora.CoraRegistry.HOLO_DOG_BED_ITEM.get());
                        output.accept(com.nkaralus.airship.cora.CoraRegistry.HOLO_BALL.get());
                    })
                    .build());

    private ModCreativeTabs() {}
}
