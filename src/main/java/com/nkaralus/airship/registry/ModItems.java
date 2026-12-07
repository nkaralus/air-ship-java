package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.item.AssemblerWrenchItem;
import com.nkaralus.airship.item.ShipKitItem;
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

    public static final DeferredItem<Item> FIGHTER_KIT =
            ITEMS.register("fighter_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.FIGHTER, new Item.Properties().stacksTo(16)));

    public static final DeferredItem<Item> CORVETTE_KIT =
            ITEMS.register("corvette_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.CORVETTE, new Item.Properties().stacksTo(16)));

    public static final DeferredItem<Item> FRIGATE_KIT =
            ITEMS.register("frigate_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.FRIGATE, new Item.Properties().stacksTo(16)));

    private ModItems() {}
}
