package com.nkaralus.airship.item;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Right-click a block to set an area corner (first click = corner A, second = corner B, third starts over). "Cora, copy this area" / "defend this area" use them. */
public class CornerMarkerItem extends Item {
    /** Per player: {A, B}; B is null until the second corner is set. Not persisted. */
    private static final Map<UUID, BlockPos[]> CORNERS = new ConcurrentHashMap<>();

    public CornerMarkerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Player player = ctx.getPlayer();
        if (player == null || ctx.getLevel().isClientSide) {
            return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
        }
        BlockPos pos = ctx.getClickedPos().immutable();
        BlockPos[] c = CORNERS.get(player.getUUID());
        if (c == null || c[1] != null) {
            CORNERS.put(player.getUUID(), new BlockPos[]{pos, null});
            player.displayClientMessage(Component.literal("Corner A set at " + pos.toShortString()), true);
        } else {
            c[1] = pos;
            player.displayClientMessage(Component.literal("Corner B set at " + pos.toShortString() + " - say \"Cora, copy this area\""), true);
        }
        return InteractionResult.CONSUME;
    }

    /** The two marked corners, or null until both are set. */
    public static BlockPos[] cornersOf(Player player) {
        BlockPos[] c = CORNERS.get(player.getUUID());
        return c != null && c[1] != null ? new BlockPos[]{c[0], c[1]} : null;
    }

    public static void setCornersForTest(Player player, BlockPos a, BlockPos b) {
        CORNERS.put(player.getUUID(), new BlockPos[]{a, b});
    }
}
