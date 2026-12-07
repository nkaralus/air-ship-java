package com.nkaralus.airship.cora;

import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.registry.ModItems;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;

/** Cora's real registry entries: the drone and hologram entity types, the Forge Holo Emitter block and item, and the Cora Drone Core item. */
public final class CoraRegistry {
    public static final DeferredHolder<EntityType<?>, EntityType<CoraBotEntity>> CORA_BOT =
            ModEntities.ENTITIES.register("cora_bot", () -> EntityType.Builder.<CoraBotEntity>of(CoraBotEntity::new, MobCategory.MISC)
                    .sized(0.7f, 0.7f)
                    .eyeHeight(0.35f)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .build("cora_bot"));

    public static final DeferredHolder<EntityType<?>, EntityType<CoraHologramEntity>> CORA_HOLOGRAM =
            ModEntities.ENTITIES.register("cora_hologram", () -> EntityType.Builder.<CoraHologramEntity>of(CoraHologramEntity::new, MobCategory.MISC)
                    .sized(0.6f, 1.8f)
                    .clientTrackingRange(10)
                    .updateInterval(2)
                    .fireImmune()
                    .build("cora_hologram"));

    public static final DeferredBlock<ForgeHoloEmitterBlock> HOLO_EMITTER = ModBlocks.BLOCKS.registerBlock(
            "forge_holo_emitter",
            ForgeHoloEmitterBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(2.0f, 6.0f).sound(SoundType.METAL).noOcclusion()
                    .lightLevel(ForgeHoloEmitterBlock::lightLevel)
    );

    public static final DeferredItem<BlockItem> HOLO_EMITTER_ITEM = ModItems.ITEMS.registerSimpleBlockItem("forge_holo_emitter", HOLO_EMITTER);

    public static final DeferredItem<Item> CORA_DRONE = ModItems.ITEMS.register("cora_drone", () -> new CoraDroneItem(new Item.Properties().stacksTo(1)));

    private CoraRegistry() {}

    /** Loads the entries above into the mod's registers and hooks the attribute event; call before the registers are added to the bus. */
    public static void init(IEventBus modEventBus) {
        modEventBus.addListener(CoraRegistry::onAttributes);
    }

    private static void onAttributes(EntityAttributeCreationEvent event) {
        event.put(CORA_BOT.get(), CoraBotEntity.createAttributes().build());
        event.put(CORA_HOLOGRAM.get(), CoraHologramEntity.createAttributes().build());
    }
}
