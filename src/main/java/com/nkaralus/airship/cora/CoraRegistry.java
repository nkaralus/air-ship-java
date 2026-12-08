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

    /** Bobby: the little Papillon (and Guardian Robot Wolf) Cora carries, deployed from the Holo Dog Bed. */
    public static final DeferredHolder<EntityType<?>, EntityType<BobbyHoloEntity>> BOBBY =
            ModEntities.ENTITIES.register("bobby_holo", () -> EntityType.Builder.<BobbyHoloEntity>of(BobbyHoloEntity::new, MobCategory.MISC)
                    .sized(0.6f, 0.8f)
                    .clientTrackingRange(10)
                    .updateInterval(2)
                    .fireImmune()
                    .build("bobby_holo"));

    public static final DeferredHolder<EntityType<?>, EntityType<HoloBallEntity>> HOLO_BALL_ENTITY =
            ModEntities.ENTITIES.register("holo_ball", () -> EntityType.Builder.<HoloBallEntity>of(HoloBallEntity::new, MobCategory.MISC)
                    .sized(0.25f, 0.25f)
                    .clientTrackingRange(8)
                    .updateInterval(2)
                    .build("holo_ball"));

    public static final DeferredBlock<com.nkaralus.airship.block.HoloDogBedBlock> HOLO_DOG_BED = ModBlocks.BLOCKS.registerBlock(
            "holo_dog_bed",
            com.nkaralus.airship.block.HoloDogBedBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_CYAN).strength(0.8f).sound(SoundType.WOOL).noOcclusion().lightLevel(state -> 6)
    );

    public static final DeferredItem<BlockItem> HOLO_DOG_BED_ITEM = ModItems.ITEMS.registerSimpleBlockItem("holo_dog_bed", HOLO_DOG_BED);

    public static final DeferredItem<Item> HOLO_BALL = ModItems.ITEMS.register("holo_ball", () -> new com.nkaralus.airship.item.HoloBallItem(new Item.Properties().stacksTo(16)));

    public static final DeferredItem<Item> CORA_DRONE = ModItems.ITEMS.register("cora_drone", () -> new CoraDroneItem(new Item.Properties().stacksTo(1)));

    private CoraRegistry() {}

    /** Loads the entries above into the mod's registers and hooks the attribute event; call before the registers are added to the bus. */
    public static void init(IEventBus modEventBus) {
        modEventBus.addListener(CoraRegistry::onAttributes);
    }

    private static void onAttributes(EntityAttributeCreationEvent event) {
        event.put(CORA_BOT.get(), CoraBotEntity.createAttributes().build());
        event.put(CORA_HOLOGRAM.get(), CoraHologramEntity.createAttributes().build());
        event.put(BOBBY.get(), BobbyHoloEntity.createAttributes().build());
    }
}
