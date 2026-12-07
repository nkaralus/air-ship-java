package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.item.AssemblerWrenchItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(AirshipMod.MOD_ID);

    public static final DeferredItem<BlockItem> HELM =
            ITEMS.registerSimpleBlockItem("helm", ModBlocks.HELM);

    public static final DeferredItem<BlockItem> BALLOON_BLOCK =
            ITEMS.registerSimpleBlockItem("balloon_block", ModBlocks.BALLOON_BLOCK);

    public static final DeferredItem<BlockItem> STEAM_THRUSTER =
            ITEMS.registerSimpleBlockItem("steam_thruster", ModBlocks.STEAM_THRUSTER);

    public static final DeferredItem<BlockItem> CANNON =
            ITEMS.registerSimpleBlockItem("cannon", ModBlocks.CANNON);

    public static final DeferredItem<Item> ASSEMBLER_WRENCH =
            ITEMS.register("assembler_wrench", () -> new AssemblerWrenchItem(new Item.Properties().stacksTo(1)));

    private ModItems() {}
}
