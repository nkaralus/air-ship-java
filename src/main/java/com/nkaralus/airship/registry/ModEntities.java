package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, AirshipMod.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<AirshipEntity>> AIRSHIP =
            ENTITIES.register("airship", () -> EntityType.Builder.<AirshipEntity>of(AirshipEntity::new, MobCategory.MISC)
                    .sized(2.0f, 2.0f)
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .build("airship"));

    private ModEntities() {}
}
