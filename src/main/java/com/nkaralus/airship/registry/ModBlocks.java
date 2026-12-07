package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.block.HelmBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(AirshipMod.MOD_ID);

    public static final DeferredBlock<Block> HELM = BLOCKS.registerBlock(
            "helm",
            HelmBlock::new,
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.WOOD)
                    .strength(2.5f)
                    .sound(SoundType.WOOD)
    );

    public static final DeferredBlock<Block> BALLOON_BLOCK = BLOCKS.registerSimpleBlock(
            "balloon_block",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.WOOL)
                    .strength(0.8f)
                    .sound(SoundType.WOOL)
    );

    public static final DeferredBlock<Block> STEAM_THRUSTER = BLOCKS.registerSimpleBlock(
            "steam_thruster",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(3.5f)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
    );

    public static final DeferredBlock<Block> CANNON = BLOCKS.registerBlock(
            "cannon",
            CannonBlock::new,
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(4.0f)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
    );

    private ModBlocks() {}
}
