package com.nkaralus.airship.item;

import com.nkaralus.airship.cora.HoloHelmBlueprintStore;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.file.Path;

/** Right-click any block of a ship: flood-fills the connected hull and saves its exact block layout to {@code run/cora_blueprints/<id>.json}. */
public class HoloHelmItem extends Item {
    public HoloHelmItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (!(ctx.getLevel() instanceof ServerLevel level) || ctx.getPlayer() == null) {
            return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
        }
        String id = "ship_" + ctx.getClickedPos().getX() + "_" + ctx.getClickedPos().getY() + "_" + ctx.getClickedPos().getZ();
        var bp = HoloHelmBlueprintStore.captureConnectedShip(level, ctx.getClickedPos(), id);
        try {
            Path dir = FMLPaths.GAMEDIR.get().resolve("cora_blueprints");
            HoloHelmBlueprintStore.save(bp, dir);
            ctx.getPlayer().displayClientMessage(Component.literal("Holo Helm saved " + bp.blockCount + " hull blocks as " + id + (bp.truncated ? " (hull larger than " + HoloHelmBlueprintStore.MAX_FLOOD_BLOCKS + ", rest not saved)" : "")), true);
        } catch (Exception e) {
            ctx.getPlayer().displayClientMessage(Component.literal("Holo Helm could not save: " + e.getMessage()), true);
        }
        return InteractionResult.CONSUME;
    }
}
