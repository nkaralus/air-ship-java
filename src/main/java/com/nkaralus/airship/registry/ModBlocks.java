package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.block.CrewSeatBlock;
import com.nkaralus.airship.block.HelmBlock;
import com.nkaralus.airship.block.LandingClampBlock;
import com.nkaralus.airship.block.LandingSlabBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The blocks of the Bedrock Airship add-on, ported with the same ids: helm, airship_cannon, crew_seat, landing_slab and landing_clamp. */
public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(AirshipMod.MOD_ID);

    public static final DeferredBlock<Block> HELM = BLOCKS.registerBlock(
            "helm",
            HelmBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.WOOD).strength(2.5f).sound(SoundType.WOOD).noOcclusion()
    );

    public static final DeferredBlock<Block> AIRSHIP_CANNON = BLOCKS.registerBlock(
            "airship_cannon",
            CannonBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(4.0f).requiresCorrectToolForDrops().sound(SoundType.METAL).noOcclusion()
    );

    public static final DeferredBlock<Block> CREW_SEAT = BLOCKS.registerBlock(
            "crew_seat",
            CrewSeatBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.WOOD).strength(1.5f).sound(SoundType.WOOD).noOcclusion()
    );

    public static final DeferredBlock<Block> LANDING_SLAB = BLOCKS.registerBlock(
            "landing_slab",
            LandingSlabBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(2.0f, 6.0f).requiresCorrectToolForDrops().sound(SoundType.METAL).noOcclusion()
    );

    public static final DeferredBlock<Block> LANDING_CLAMP = BLOCKS.registerBlock(
            "landing_clamp",
            LandingClampBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(2.0f, 6.0f).requiresCorrectToolForDrops().sound(SoundType.METAL)
    );

    private ModBlocks() {}
}
