package com.nkaralus.airship.registry;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.item.AssemblerWrenchItem;
import com.nkaralus.airship.item.ShipKitItem;
import com.nkaralus.airship.item.ShipTelegraphItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(AirshipMod.MOD_ID);

    public static final DeferredItem<BlockItem> HELM = ITEMS.registerSimpleBlockItem("helm", ModBlocks.HELM);
    public static final DeferredItem<BlockItem> AIRSHIP_CANNON = ITEMS.registerSimpleBlockItem("airship_cannon", ModBlocks.AIRSHIP_CANNON);
    public static final DeferredItem<BlockItem> CREW_SEAT = ITEMS.registerSimpleBlockItem("crew_seat", ModBlocks.CREW_SEAT);
    public static final DeferredItem<BlockItem> LANDING_SLAB = ITEMS.registerSimpleBlockItem("landing_slab", ModBlocks.LANDING_SLAB);
    public static final DeferredItem<BlockItem> LANDING_CLAMP = ITEMS.registerSimpleBlockItem("landing_clamp", ModBlocks.LANDING_CLAMP);

    /** The Ship Telegraph (an item, as in the Bedrock add-on): use it while aboard to open the Flight Controls. */
    public static final DeferredItem<Item> SHIP_TELEGRAPH =
            ITEMS.register("ship_telegraph", () -> new ShipTelegraphItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> ASSEMBLER_WRENCH =
            ITEMS.register("assembler_wrench", () -> new AssemblerWrenchItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> FIGHTER_KIT =
            ITEMS.register("fighter_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.FIGHTER, new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> CORVETTE_KIT =
            ITEMS.register("corvette_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.CORVETTE, new Item.Properties().stacksTo(16)));
    public static final DeferredItem<Item> FRIGATE_KIT =
            ITEMS.register("frigate_kit", () -> new ShipKitItem(ShipKitItem.ShipClass.FRIGATE, new Item.Properties().stacksTo(16)));

    public static final DeferredItem<Item> NAVIGATOR_MAP =
            ITEMS.register("navigator_map", () -> new com.nkaralus.airship.item.NavigatorMapItem(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> HOLO_HELM =
            ITEMS.register("holo_helm", () -> new com.nkaralus.airship.item.HoloHelmItem(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> CORNER_MARKER =
            ITEMS.register("corner_marker", () -> new com.nkaralus.airship.item.CornerMarkerItem(new Item.Properties().stacksTo(2)));

    private ModItems() {}
}
