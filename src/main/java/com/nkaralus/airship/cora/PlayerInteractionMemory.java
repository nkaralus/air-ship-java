package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Watches what a player physically does in the world and keeps it in Cora's context window ({@code cora_context_window.json}, under that player's state):
 * the last container they opened (exact position, dimension, block id), the last block they placed and the last they broke, and their last
 * {@link CoraContextWindow#MAX_PLAYER_ACTIONS} interactions. It all reaches Cora's world view every turn, so "put diamonds in the box I used last" has a
 * place to resolve to. Only real players count: Cora's own FakePlayer placing and breaking is not "what the player did".
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class PlayerInteractionMemory {
    /** A container menu opens a moment after the right-click that caused it; a click older than this did not open it. */
    private static final int CLICK_TO_OPEN_TICKS = 10;
    /** The file is written at most this often while the player keeps acting (mining a wall is hundreds of events). */
    private static final int SAVE_EVERY_TICKS = 100;

    private record Click(BlockPos pos, String dimension, long tick) {}

    private static final Map<UUID, Click> LAST_CLICK = new ConcurrentHashMap<>();
    private static volatile boolean dirty;

    private PlayerInteractionMemory() {}

    /** A real, connected player (not Cora's FakePlayer), or null. */
    @Nullable
    private static ServerPlayer realPlayer(@Nullable Entity entity) {
        return entity instanceof ServerPlayer sp && !(sp instanceof FakePlayer) ? sp : null;
    }

    private static String dimension(Level level) {
        return level.dimension().location().toString();
    }

    /** {@code minecraft:chest[facing=north,type=single]}: the block id and its properties, in the format commands use. */
    public static String stateString(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (state.getValues().isEmpty()) {
            return id;
        }
        return id + state.getValues().entrySet().stream()
                .map(e -> e.getKey().getName() + "=" + ((Property) e.getKey()).getName(e.getValue()))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static CoraContextWindow.BlockRef ref(Level level, BlockPos pos, BlockState state) {
        return new CoraContextWindow.BlockRef(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), new int[]{pos.getX(), pos.getY(), pos.getZ()},
                dimension(level), stateString(state));
    }

    private static String at(BlockPos pos) {
        return "[" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + "]";
    }

    private static void remember(ServerPlayer player, String action, String detail) {
        if (CoraDemoRecorder.shared().isRecording()) {                              // "watch me": what the player does becomes the demonstration
            int space = detail.indexOf(' ');
            CoraDemoRecorder.shared().recordEvent(action.toUpperCase(java.util.Locale.ROOT), space < 0 ? "" : detail.substring(space + 1), space < 0 ? detail : detail.substring(0, space), 1);
        }
        CoraMuleBridge.context().recordPlayerAction(player.getUUID(), action, detail, player.serverLevel().getServer().getTickCount());
        dirty = true;
    }

    // ------------------------------------------------------------------------------------------------ the events

    /** Remembers what was clicked; the container menu that follows is matched to it in {@link #onContainerOpen}. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        ServerPlayer player = realPlayer(event.getEntity());
        if (player == null || event.getLevel().isClientSide()) {
            return;
        }
        BlockPos pos = event.getPos();
        LAST_CLICK.put(player.getUUID(), new Click(pos.immutable(), dimension(event.getLevel()), player.serverLevel().getServer().getTickCount()));
        if (!(event.getItemStack().getItem() instanceof BlockItem)) {            // a block item right-click is a placement: that is recorded as one
            BlockState state = event.getLevel().getBlockState(pos);
            remember(player, "right_click", BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " " + at(pos));
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onContainerOpen(PlayerContainerEvent.Open event) {
        ServerPlayer player = realPlayer(event.getEntity());
        if (player == null) {
            return;
        }
        Click click = LAST_CLICK.get(player.getUUID());
        ServerLevel level = player.serverLevel();
        long now = level.getServer().getTickCount();
        if (click == null || now - click.tick() > CLICK_TO_OPEN_TICKS || !click.dimension().equals(dimension(level))) {
            return;                                                                   // opened without a block (a villager, a command): nothing to remember
        }
        if (!level.hasChunkAt(click.pos()) || HopperBlockEntity.getContainerAt(level, click.pos()) == null) {
            return;                                                                   // the menu is not a block's container (a crafting table, an anvil)
        }
        BlockState state = level.getBlockState(click.pos());
        CoraMuleBridge.context().state(player.getUUID()).last_opened_container = ref(level, click.pos(), state);
        remember(player, "opened_container", BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " " + at(click.pos()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlace(BlockEvent.EntityPlaceEvent event) {
        ServerPlayer player = realPlayer(event.getEntity());
        if (player == null || !(event.getLevel() instanceof Level level) || level.isClientSide()) {
            return;
        }
        BlockState placed = event.getPlacedBlock();
        CoraMuleBridge.context().state(player.getUUID()).last_placed_block = ref(level, event.getPos(), placed);
        remember(player, "placed_block", BuiltInRegistries.BLOCK.getKey(placed.getBlock()) + " " + at(event.getPos()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBreak(BlockEvent.BreakEvent event) {
        ServerPlayer player = realPlayer(event.getPlayer());
        if (player == null || !(event.getLevel() instanceof Level level) || level.isClientSide()) {
            return;
        }
        BlockState broken = event.getState();
        CoraMuleBridge.context().state(player.getUUID()).last_broken_block = ref(level, event.getPos(), broken);
        remember(player, "broke_block", BuiltInRegistries.BLOCK.getKey(broken.getBlock()) + " " + at(event.getPos()));
    }

    /** Writes the context window every few seconds while players keep acting. */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (dirty && event.getServer().getTickCount() % SAVE_EVERY_TICKS == 0) {
            dirty = false;
            CoraMuleBridge.saveContext(CoraMuleBridge.context());
        }
    }

    /** For tests: forget the clicks. */
    public static void resetForTest() {
        LAST_CLICK.clear();
        dirty = false;
    }

    /** Whether this player's last click was on {@code pos} within the window in which it could have opened a menu (exposed for tests). */
    public static boolean clickedRecently(Player player, BlockPos pos, long nowTick) {
        Click c = LAST_CLICK.get(player.getUUID());
        return c != null && c.pos().equals(pos) && nowTick - c.tick() <= CLICK_TO_OPEN_TICKS;
    }
}
