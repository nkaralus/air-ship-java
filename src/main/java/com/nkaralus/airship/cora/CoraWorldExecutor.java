package com.nkaralus.airship.cora;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Real in-world actuator for Cora on the 20 TPS server thread (`server.execute(...)`).
 * Uses NeoForge `FakePlayerFactory.getMinecraft(serverLevel)` for block placement/breaking and the real player for everything a player would do with
 * their own hands (right-clicking, containers, entities), plus direct entity/ship hooks for movement, helm orders, broadsides and hull repair.
 * <p>
 * Every method returns one honest line: what happened, or "Blocked: why". Nothing here reports success it did not achieve.
 * <p>
 * In-game safety limits (these, not the code-generation harness's file-path gates, are what bounds Cora in the world):
 * <ul>
 *   <li>every block she touches is within {@link #BUILD_REACH} blocks of the player, inside the world border and a loaded chunk, and passes spawn
 *       protection / adventure-mode rules ({@code mayInteract}); bedrock and other unbreakable blocks are never broken; a block is never overwritten;</li>
 *   <li>at most {@link #MAX_BLOCKS_PER_PLAN} blocks are placed or broken per request ({@link Budget});</li>
 *   <li>containers within {@link #CONTAINER_REACH}, entities within {@link #ENTITY_REACH}; other players are never interacted with, and she never attacks.</li>
 * </ul>
 */
public final class CoraWorldExecutor {
    /** Default length of a timed helm order, in ticks: a quarter turn, a few seconds of thrust, a short back-off. */
    public static final int TURN_TICKS = 20;
    public static final int FORWARD_TICKS = 60;
    public static final int REVERSE_TICKS = 30;
    /** How long a MOVE_TO errand hovers at its destination. */
    public static final int ERRAND_HOLD_TICKS = 120;
    /** Blocks around the player within which Cora may place, break or use blocks. */
    public static final int BUILD_REACH = 24;
    /** The most blocks one request (one agent turn, all its steps) may place or break. */
    public static final int MAX_BLOCKS_PER_PLAN = 64;
    public static final int CONTAINER_REACH = 6;
    public static final double ENTITY_REACH = 6.0;
    /** The most items one take / deposit moves. */
    public static final int MAX_ITEMS_PER_TRANSFER = 256;
    /** How far from the player MOVE_TO "emitter" looks for a Forge Holo Emitter. */
    public static final int EMITTER_SEARCH_RADIUS = 24;
    /** How far from the player a ship may be and still take Cora's repairs. */
    public static final double SHIP_REACH = 48.0;

    private CoraWorldExecutor() {}

    /** The blocks one request may still place or break. */
    public static final class Budget {
        private int left;

        public Budget() {
            this(MAX_BLOCKS_PER_PLAN);
        }

        public Budget(int blocks) {
            this.left = blocks;
        }

        public int left() {
            return left;
        }

        boolean take() {
            if (left <= 0) {
                return false;
            }
            left--;
            return true;
        }
    }

    // ------------------------------------------------------------------------------------------------ undo

    /** One reversible effect of a step. {@code run} undoes it and says what it did, or throws {@link IllegalStateException} with the reason it cannot. */
    public interface Undo {
        String run(ServerLevel level, @Nullable ServerPlayer player);
    }

    /** What the tools of one step registered while it ran (see {@link #recording}). The harness keeps it so a correction can undo the step. */
    public static final class UndoLog {
        public final List<Undo> undos = new ArrayList<>();
    }

    private static final ThreadLocal<UndoLog> UNDO_LOG = new ThreadLocal<>();

    /** Runs a step's tool with an undo log attached: everything reversible it does registers its inverse. Server thread only. */
    public static <T> T recording(UndoLog log, java.util.function.Supplier<T> action) {
        UndoLog previous = UNDO_LOG.get();
        UNDO_LOG.set(log);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                UNDO_LOG.remove();
            } else {
                UNDO_LOG.set(previous);
            }
        }
    }

    static void recordUndo(Undo undo) {
        UndoLog log = UNDO_LOG.get();
        if (log != null) {
            log.undos.add(undo);
        }
    }

    // ------------------------------------------------------------------------------------------------ small helpers

    private static String at(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** A JSON number or string as text ("" when absent). */
    public static String text(JsonObject args, String key) {
        JsonElement e = args.get(key);
        return e == null || e.isJsonNull() ? "" : e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    static int intArg(JsonObject args, String key, int fallback) {
        String t = text(args, key).trim();
        try {
            return t.isEmpty() ? fallback : (int) Math.round(Double.parseDouble(t));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Nullable
    private static Boolean boolArg(JsonObject args, String key) {
        String t = text(args, key).trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return null;
        }
        if (t.equals("true") || t.equals("on") || t.equals("yes") || t.equals("1") || t.equals("engage")) {
            return Boolean.TRUE;
        }
        if (t.equals("false") || t.equals("off") || t.equals("no") || t.equals("0") || t.equals("disengage")) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** x / y / z (absolute) or dx / dy / dz (relative to the player's feet), or null when the args name no position. */
    @Nullable
    static BlockPos explicitPos(JsonObject args, @Nullable ServerPlayer player) {
        try {
            if (args.has("x") && args.has("y") && args.has("z")) {
                return BlockPos.containing(args.get("x").getAsDouble(), args.get("y").getAsDouble(), args.get("z").getAsDouble());
            }
            if (player != null && (args.has("dx") || args.has("dy") || args.has("dz"))) {
                return player.blockPosition().offset(intArg(args, "dx", 0), intArg(args, "dy", 0), intArg(args, "dz", 0));
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    @Nullable
    private static Block blockById(String blockId) {
        ResourceLocation rl = ResourceLocation.tryParse(blockId.contains(":") ? blockId : "minecraft:" + blockId);
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return null;
        }
        Block block = BuiltInRegistries.BLOCK.get(rl);
        return block == Blocks.AIR ? null : block;
    }

    /** Why a block position is off limits, or null when Cora may work there. */
    @Nullable
    private static String denied(ServerLevel level, @Nullable ServerPlayer actor, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return "outside the world";
        }
        if (!level.hasChunkAt(pos)) {
            return "that chunk is not loaded";
        }
        if (actor != null) {
            if (actor.blockPosition().distSqr(pos) > (double) BUILD_REACH * BUILD_REACH) {
                return "more than " + BUILD_REACH + " blocks from you";
            }
            if (!level.mayInteract(actor, pos)) {
                return "protected by spawn protection";
            }
            if (actor.blockActionRestricted(level, pos, actor.gameMode.getGameModeForPlayer())) {
                return "you cannot change blocks in this game mode";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ blocks

    /** Places one block, or returns why not (null = placed). Never overwrites a block that is not air or replaceable. Registers its undo. */
    @Nullable
    private static String tryPlace(ServerLevel level, @Nullable ServerPlayer actor, BlockPos pos, Block block) {
        return tryPlace(level, actor, pos, block.defaultBlockState());
    }

    /** The block state a name means: {@code minecraft:oak_stairs[facing=north,half=top]} with its properties, or the plain block's default state; null when unknown. */
    @Nullable
    public static BlockState stateOf(String blockId) {
        if (blockId.contains("[")) {
            try {
                String id = blockId.contains(":") ? blockId : "minecraft:" + blockId;
                BlockState parsed = net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), id, false).blockState();
                return parsed.isAir() ? null : parsed;
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException | RuntimeException e) {
                return null;
            }
        }
        Block block = blockById(blockId);
        return block == null ? null : block.defaultBlockState();
    }

    @Nullable
    private static String tryPlace(ServerLevel level, @Nullable ServerPlayer actor, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        String why = denied(level, actor, pos);
        if (why != null) {
            return why;
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.isAir() && !existing.canBeReplaced()) {
            return BuiltInRegistries.BLOCK.getKey(existing.getBlock()) + " is in the way";
        }
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        fp.setPos(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        if (!level.setBlockAndUpdate(pos, state)) {
            return "the world refused the block";
        }
        BlockPos at = pos.immutable();
        recordUndo((lvl, pl) -> {
            if (!lvl.getBlockState(at).is(block)) {
                throw new IllegalStateException("the placed block at " + at(at) + " was changed since");
            }
            lvl.setBlock(at, existing, 3);                                     // no drops: the block came from nothing, it goes back to nothing
            return "removed the " + BuiltInRegistries.BLOCK.getKey(block) + " I placed at " + at(at);
        });
        return null;
    }

    public static String placeBlock(ServerLevel level, ServerPlayer actor, BlockPos pos, String blockId) {
        BlockState state = stateOf(blockId);
        if (state == null) {
            return "Blocked: unknown block " + blockId;
        }
        Block block = state.getBlock();
        String why = tryPlace(level, actor, pos, state);
        return why == null ? "Placed " + BuiltInRegistries.BLOCK.getKey(block) + " at " + at(pos) : "Blocked: " + why + " (" + at(pos) + ")";
    }

    public static String breakBlock(ServerLevel level, BlockPos pos) {
        return breakBlock(level, null, pos);
    }

    public static String breakBlock(ServerLevel level, ServerPlayer actor, BlockPos pos) {
        if (level.isEmptyBlock(pos)) {
            return "Nothing to break at " + at(pos);
        }
        if (level.getBlockState(pos).getDestroySpeed(level, pos) < 0) {
            return "Blocked: that block cannot be broken at " + at(pos);
        }
        String why = denied(level, actor, pos);
        if (why != null) {
            return "Blocked: " + why + " (" + at(pos) + ")";
        }
        BlockState previous = level.getBlockState(pos);
        BlockEntity entity = level.getBlockEntity(pos);
        CompoundTag entityTag = entity != null ? entity.saveWithFullMetadata(level.registryAccess()) : null;     // a chest's contents come back with the chest
        AABB around = new AABB(pos).inflate(3.0);
        Set<UUID> droppedBefore = level.getEntitiesOfClass(ItemEntity.class, around).stream().map(Entity::getUUID).collect(Collectors.toSet());
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        boolean ok = fp.gameMode.destroyBlock(pos);
        if (!ok) {
            return "Blocked: could not break at " + at(pos);
        }
        List<UUID> drops = level.getEntitiesOfClass(ItemEntity.class, around).stream().map(Entity::getUUID).filter(id -> !droppedBefore.contains(id)).toList();
        BlockPos at = pos.immutable();
        recordUndo((lvl, pl) -> {
            List<ItemEntity> alive = new ArrayList<>();
            for (UUID id : drops) {
                if (lvl.getEntity(id) instanceof ItemEntity item && item.isAlive()) {
                    alive.add(item);
                } else {
                    throw new IllegalStateException("what the " + BuiltInRegistries.BLOCK.getKey(previous.getBlock()) + " dropped was picked up, so it cannot be restored without duplicating items");
                }
            }
            if (!lvl.getBlockState(at).isAir()) {
                throw new IllegalStateException("something has been built at " + at(at) + " since");
            }
            alive.forEach(Entity::discard);                                      // the drops go back into the block, not into the world twice
            lvl.setBlock(at, previous, 3);
            BlockEntity restored = lvl.getBlockEntity(at);
            if (restored != null && entityTag != null) {
                restored.loadWithComponents(entityTag, lvl.registryAccess());
            }
            return "restored the " + BuiltInRegistries.BLOCK.getKey(previous.getBlock()) + " at " + at(at);
        });
        return "Broke block at " + at(pos);
    }

    /** PLACE_BLOCK with the request's block budget. */
    public static String placeBlock(ServerLevel level, ServerPlayer actor, BlockPos pos, String blockId, Budget budget) {
        if (budget.left() <= 0) {
            return "Blocked: this request has already used its " + MAX_BLOCKS_PER_PLAN + "-block budget";
        }
        String result = placeBlock(level, actor, pos, blockId);
        if (result.startsWith("Placed ")) {
            budget.take();
        }
        return result;
    }

    /** BREAK_BLOCK with the request's block budget. */
    public static String breakBlock(ServerLevel level, ServerPlayer actor, BlockPos pos, Budget budget) {
        if (budget.left() <= 0) {
            return "Blocked: this request has already used its " + MAX_BLOCKS_PER_PLAN + "-block budget";
        }
        String result = breakBlock(level, actor, pos);
        if (result.startsWith("Broke ")) {
            budget.take();
        }
        return result;
    }

    /** The block the player is looking at (what BREAK_BLOCK and USE act on), or a point 3 blocks ahead of the eyes when nothing is in reach. */
    public static BlockPos crosshairTarget(ServerPlayer player, double range) {
        HitResult hit = player.pick(range, 0.0f, false);
        if (hit instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            return bhr.getBlockPos();
        }
        return BlockPos.containing(ahead(player, 3.0));
    }

    /** Where PLACE_BLOCK builds: against the face the player is looking at (a block is never overwritten), or 3 blocks ahead of the eyes in open air. */
    public static BlockPos placeTarget(ServerPlayer player, double range) {
        HitResult hit = player.pick(range, 0.0f, false);
        if (hit instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            return bhr.getBlockPos().relative(bhr.getDirection());
        }
        return BlockPos.containing(ahead(player, 3.0));
    }

    private static Vec3 ahead(ServerPlayer player, double distance) {
        return player.getEyePosition().add(player.getLookAngle().scale(distance));
    }

    @Nullable
    private static Direction direction(String word, @Nullable ServerPlayer player) {
        return switch (word.trim().toLowerCase(Locale.ROOT)) {
            case "north", "n" -> Direction.NORTH;
            case "south", "s" -> Direction.SOUTH;
            case "east", "e" -> Direction.EAST;
            case "west", "w" -> Direction.WEST;
            case "up", "above" -> Direction.UP;
            case "down", "below" -> Direction.DOWN;
            default -> player != null ? player.getDirection() : null;      // "forward" / nothing: the way the player faces
        };
    }

    /**
     * FILL_OR_BUILD: a pattern of one block type, never more than {@link #MAX_BLOCKS_PER_PLAN} blocks per request. Shapes: {@code line} (length along
     * direction), {@code tower} (height), {@code wall} (length x height), {@code floor} (length x width), {@code box} (length x width x height, solid or
     * {@code hollow}) or {@code blocks} (explicit {@code positions} [[dx,dy,dz], ...] from the anchor). The anchor is x/y/z / dx/dy/dz, else the face the
     * player is looking at.
     */
    public static String fillOrBuild(ServerLevel level, @Nullable ServerPlayer actor, JsonObject args, Budget budget) {
        String blockId = text(args, "block_id");
        if (blockId.isEmpty()) {
            blockId = text(args, "block");
        }
        BlockState placeState = stateOf(blockId.isEmpty() ? "minecraft:oak_planks" : blockId);
        if (placeState == null) {
            return "Blocked: unknown block " + blockId;
        }
        Block block = placeState.getBlock();
        BlockPos anchor = explicitPos(args, actor);
        if (anchor == null && actor != null) {
            anchor = placeTarget(actor, 8.0);
        }
        if (anchor == null) {
            return "Blocked: no place to build (give x, y, z or look at a block)";
        }
        Direction dir = direction(text(args, "direction"), actor);
        if (dir == null) {
            dir = Direction.NORTH;
        }
        Direction flat = dir.getAxis().isVertical() ? Direction.NORTH : dir;
        Direction right = flat.getClockWise();
        int length = Math.max(1, Math.min(MAX_BLOCKS_PER_PLAN, intArg(args, "length", 1)));
        int width = Math.max(1, Math.min(MAX_BLOCKS_PER_PLAN, intArg(args, "width", 1)));
        int height = Math.max(1, Math.min(MAX_BLOCKS_PER_PLAN, intArg(args, "height", 3)));
        boolean hollow = Boolean.TRUE.equals(boolArg(args, "hollow"));
        String shape = text(args, "shape").trim().toLowerCase(Locale.ROOT);
        if (shape.isEmpty()) {
            shape = args.has("positions") ? "blocks" : "line";
        }
        shape = switch (shape) {
            case "platform", "deck", "pad" -> "floor";
            case "staircase", "steps", "ramp" -> "stairs";
            default -> shape;
        };
        int cap = MAX_BLOCKS_PER_PLAN + 1;                                          // one more than allowed, to know the request was too big
        List<BlockPos> cells = new ArrayList<>();
        switch (shape) {
            case "line" -> {
                for (int i = 0; i < length && cells.size() < cap; i++) {
                    cells.add(anchor.relative(dir, i));
                }
            }
            case "tower" -> {
                int h = args.has("height") ? height : length;
                for (int j = 0; j < h && cells.size() < cap; j++) {
                    cells.add(anchor.above(j));
                }
            }
            case "wall" -> {
                for (int j = 0; j < height && cells.size() < cap; j++) {
                    for (int i = 0; i < length && cells.size() < cap; i++) {
                        cells.add(anchor.relative(flat, i).above(j));
                    }
                }
            }
            case "floor" -> {
                for (int i = 0; i < length && cells.size() < cap; i++) {
                    for (int k = 0; k < width && cells.size() < cap; k++) {
                        cells.add(anchor.relative(flat, i).relative(right, k));
                    }
                }
            }
            case "stairs" -> {                                                       // a flight of full-block steps climbing one block per block of run
                for (int i = 0; i < length && cells.size() < cap; i++) {
                    for (int k = 0; k < width && cells.size() < cap; k++) {
                        cells.add(anchor.relative(flat, i).relative(right, k).above(i));
                    }
                }
            }
            case "box" -> {
                for (int j = 0; j < height && cells.size() < cap; j++) {
                    for (int i = 0; i < length && cells.size() < cap; i++) {
                        for (int k = 0; k < width && cells.size() < cap; k++) {
                            boolean shell = i == 0 || i == length - 1 || k == 0 || k == width - 1 || j == 0 || j == height - 1;
                            if (!hollow || shell) {
                                cells.add(anchor.relative(flat, i).relative(right, k).above(j));
                            }
                        }
                    }
                }
            }
            case "blocks" -> {
                JsonElement list = args.get("positions");
                if (list == null || !list.isJsonArray()) {
                    return "Blocked: shape blocks needs a positions list [[dx, dy, dz], ...]";
                }
                for (JsonElement e : list.getAsJsonArray()) {
                    if (cells.size() >= cap) {
                        break;
                    }
                    if (e.isJsonArray() && e.getAsJsonArray().size() >= 3) {
                        JsonArray a = e.getAsJsonArray();
                        try {
                            cells.add(anchor.offset(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()));
                        } catch (RuntimeException ignored) {
                            // a malformed entry is skipped, the rest of the plan still builds
                        }
                    }
                }
            }
            default -> {
                return "Blocked: unknown shape " + shape + " (line, tower, wall, floor, platform, stairs, box, blocks)";
            }
        }
        if (cells.isEmpty()) {
            return "Blocked: that shape has no blocks";
        }
        boolean tooBig = cells.size() > MAX_BLOCKS_PER_PLAN;
        if (tooBig) {
            cells = new ArrayList<>(cells.subList(0, MAX_BLOCKS_PER_PLAN));
        }
        int placed = 0;
        int skipped = 0;
        String firstWhy = null;
        for (BlockPos pos : cells) {
            if (budget.left() <= 0) {
                skipped++;
                firstWhy = firstWhy == null ? "the " + MAX_BLOCKS_PER_PLAN + "-block budget for this request ran out" : firstWhy;
                continue;
            }
            String why = tryPlace(level, actor, pos, placeState);
            if (why == null) {
                budget.take();
                placed++;
            } else {
                skipped++;
                firstWhy = firstWhy == null ? why : firstWhy;
            }
        }
        String name = BuiltInRegistries.BLOCK.getKey(block).toString();
        if (placed == 0) {
            return "Blocked: placed none of " + cells.size() + " " + name + " (" + firstWhy + ")";
        }
        return "Placed " + placed + " of " + cells.size() + " " + name + " from " + at(anchor) + (skipped > 0 ? " (" + skipped + " skipped: " + firstWhy + ")" : "")
                + (tooBig ? " (capped at " + MAX_BLOCKS_PER_PLAN + " blocks)" : "");
    }

    // ------------------------------------------------------------------------------------------------ using things

    /**
     * USE_BLOCK_OR_ITEM: what a right-click does. {@code target}: {@code block} (default: the one in the crosshair, or x/y/z), {@code item} (use what is in
     * hand), {@code helm} (take the Helm of the nearest ship) or {@code emitter} (dock / undock at the nearest Forge Holo Emitter).
     */
    public static String useBlockOrItem(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player to act through";
        }
        String target = text(args, "target").trim().toLowerCase(Locale.ROOT);
        InteractionHand hand = InteractionHand.MAIN_HAND;
        if (target.equals("item")) {
            ItemStack held = player.getItemInHand(hand);
            if (held.isEmpty()) {
                return "Blocked: nothing in your hand to use";
            }
            String name = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
            InteractionResult result = player.gameMode.useItem(player, level, held, hand);
            return result.consumesAction() ? "Used " + name : "Blocked: " + name + " did nothing";
        }
        if (target.equals("helm")) {
            AirshipEntity ship = nearestShip(level, player);
            if (ship == null) {
                return noShipMessage(level, player);
            }
            if (ship.getPilot() != null && !ship.isPilot(player)) {
                return "Blocked: someone else has the helm";
            }
            ship.boardAsPilot(player);
            return "You take the helm";
        }
        if (target.equals("emitter")) {
            return toggleEmitter(player);
        }
        BlockPos pos = explicitPos(args, player);
        BlockHitResult hit;
        if (pos != null) {
            hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        } else {
            HitResult picked = player.pick(8.0, 0.0f, false);
            if (!(picked instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
                return "Blocked: you are not looking at a block";
            }
            hit = bhr;
            pos = bhr.getBlockPos();
        }
        String why = denied(level, player, pos);
        if (why != null) {
            return "Blocked: " + why + " (" + at(pos) + ")";
        }
        BlockState state = level.getBlockState(pos);
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (state.is(CoraRegistry.HOLO_EMITTER.get())) {
            return toggleEmitter(player);
        }
        boolean sneaking = player.isShiftKeyDown();
        player.setShiftKeyDown(false);                                       // Cora clicks like a standing player: sneaking with a block in hand would place it next to the lever instead of using it
        InteractionResult result;
        try {
            result = player.gameMode.useItemOn(player, level, player.getItemInHand(hand), hand, hit);
        } finally {
            player.setShiftKeyDown(sneaking);
        }
        return result.consumesAction() ? "Used " + name + " at " + at(pos) : "Blocked: " + name + " at " + at(pos) + " did nothing";
    }

    private static String toggleEmitter(ServerPlayer player) {
        CoraCompanions.Result result = CoraCompanions.findHologram(player.level(), player) != null ? CoraCompanions.follow(player) : CoraCompanions.dock(player);
        return result.ok() ? result.message() : "Blocked: " + result.message();
    }

    // ------------------------------------------------------------------------------------------------ containers

    @Nullable
    private static Container containerAt(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos) ? HopperBlockEntity.getContainerAt(level, pos) : null;
    }

    /** The container the player opened last (remembered by PlayerInteractionMemory), if it is in this dimension and still holds items; else null. */
    @Nullable
    public static BlockPos lastOpenedContainer(ServerLevel level, @Nullable ServerPlayer player) {
        if (player == null) {
            return null;
        }
        CoraContextWindow.BlockRef ref = CoraMuleBridge.context().state(player.getUUID()).last_opened_container;
        if (ref == null || ref.pos == null || ref.pos.length < 3 || !level.dimension().location().toString().equals(ref.dimension)) {
            return null;
        }
        BlockPos pos = new BlockPos(ref.pos[0], ref.pos[1], ref.pos[2]);
        return containerAt(level, pos) != null ? pos : null;
    }

    private static boolean wantsLast(JsonObject args) {
        String which = text(args, "container").trim().toLowerCase(Locale.ROOT);
        return which.equals("last") || which.equals("last_opened") || which.equals("last_container") || which.equals("that");
    }

    /** {@code chest [12,68,-4]}: what a container is and where, as the step log and the player see it. */
    static String label(ServerLevel level, BlockPos pos) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath() + " [" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + "]";
    }

    /**
     * The container Cora works with: x/y/z; else {@code "container": "last"} (the one the player opened last, no guessing); else the one in the crosshair;
     * else the one the player opened last (what "that chest" means); else the nearest chest / barrel / furnace within {@link #CONTAINER_REACH}.
     */
    @Nullable
    private static BlockPos findContainer(ServerLevel level, ServerPlayer player, JsonObject args) {
        BlockPos explicit = explicitPos(args, player);
        if (explicit != null) {
            return containerAt(level, explicit) != null ? explicit : null;
        }
        if (wantsLast(args)) {
            return lastOpenedContainer(level, player);
        }
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK && containerAt(level, bhr.getBlockPos()) != null) {
            return bhr.getBlockPos();
        }
        BlockPos last = lastOpenedContainer(level, player);
        if (last != null) {
            return last;
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos center = player.blockPosition();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-CONTAINER_REACH, -CONTAINER_REACH, -CONTAINER_REACH), center.offset(CONTAINER_REACH, CONTAINER_REACH, CONTAINER_REACH))) {
            double d = pos.distSqr(center);
            if (d < bestDist && level.getBlockEntity(pos) != null && containerAt(level, pos) != null) {
                bestDist = d;
                best = pos.immutable();
            }
        }
        return best;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** "cobblestone" / "minecraft:cobblestone" / "" (anything) matches a stack. */
    private static boolean matches(ItemStack stack, String wanted) {
        if (stack.isEmpty()) {
            return false;
        }
        String w = wanted.trim().toLowerCase(Locale.ROOT);
        net.minecraft.world.item.Item fuzzy = CoraInventoryTools.resolveItem(w);              // "diamonds" -> minecraft:diamond
        if (fuzzy != null && !w.isEmpty()) {
            return stack.is(fuzzy);
        }
        return w.isEmpty() || itemId(stack).equals(w) || itemId(stack).equals("minecraft:" + w) || BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals(w);
    }

    private static void giveOrDrop(ServerPlayer player, ItemStack stack) {
        if (!stack.isEmpty() && !player.getInventory().add(stack)) {
            player.drop(stack, false);                                        // never lose an item: no room means it lands at the player's feet
        }
    }

    /** Puts a stack into a container or a player's inventory; returns what did NOT fit. */
    private static ItemStack insert(Container to, ItemStack stack) {
        if (to instanceof Inventory inventory) {
            ItemStack rest = stack.copy();
            inventory.add(rest);
            return rest;
        }
        return HopperBlockEntity.addItem(null, to, stack.copy(), null);
    }

    /**
     * Moves up to {@code count} items from one container to another: the stacks matching {@code wanted} (an id or name, "" = anything), or exactly
     * {@code exact} (same item and components, used to undo a transfer). Returns what really moved. What does not fit goes back where it came from, and
     * if even that fails it is dropped at the player's feet: nothing is ever deleted.
     */
    private static List<ItemStack> moveMatching(Container from, Container to, String wanted, int count, @Nullable ItemStack exact, @Nullable ServerPlayer spill) {
        List<ItemStack> moved = new ArrayList<>();
        int remaining = count;
        for (int i = 0; i < from.getContainerSize() && remaining > 0; i++) {
            ItemStack s = from.getItem(i);
            boolean wanted1 = exact != null ? !s.isEmpty() && ItemStack.isSameItemSameComponents(s, exact) : matches(s, wanted);
            if (!wanted1) {
                continue;
            }
            ItemStack part = from.removeItem(i, Math.min(remaining, s.getCount()));
            int before = part.getCount();
            ItemStack rest = insert(to, part);
            int placed = before - rest.getCount();
            if (placed > 0) {
                moved.add(part.copyWithCount(placed));
                remaining -= placed;
            }
            if (!rest.isEmpty()) {
                ItemStack back = insert(from, rest);                               // the destination was full: return the rest
                if (!back.isEmpty() && spill != null) {
                    spill.drop(back, false);
                }
                break;
            }
        }
        from.setChanged();
        to.setChanged();
        return moved;
    }

    private static int total(List<ItemStack> stacks) {
        return stacks.stream().mapToInt(ItemStack::getCount).sum();
    }

    /** {@code 16x minecraft:diamond} or {@code 16x minecraft:diamond, 4x minecraft:iron_ingot}. */
    private static String describe(List<ItemStack> stacks) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (ItemStack s : stacks) {
            totals.merge(itemId(s), s.getCount(), Integer::sum);
        }
        return totals.entrySet().stream().map(e -> e.getValue() + "x " + e.getKey()).collect(Collectors.joining(", "));
    }

    /**
     * OPEN_AND_TRANSFER: {@code action} inspect (default) / take / deposit / equip / unequip; a transfer can also be given as {@code direction}
     * PLAYER_TO_CONTAINER (= deposit) or CONTAINER_TO_PLAYER (= take). {@code item} is an id or name, {@code count} how many (default 1, "all" = as many as
     * there are, at most {@link #MAX_ITEMS_PER_TRANSFER}). The container is x/y/z, or {@code "container": "last"} (the one the player opened last), or by
     * default the crosshair's, then the player's last, then the nearest. equip puts an item from the player's inventory on the player ({@code to}: player)
     * or in Cora's hand ({@code to}: cora; she keeps it through form changes); unequip gives what Cora holds back. A transfer reports exactly what moved
     * ({@code Transferred 16x minecraft:diamond from player inventory into chest [12,68,-4]}) and registers its undo.
     */
    public static String openAndTransfer(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player whose inventory I can use";
        }
        String action = text(args, "action").trim().toLowerCase(Locale.ROOT);
        String direction = text(args, "direction").trim().toUpperCase(Locale.ROOT);
        if (action.equals("player_to_container") || direction.equals("PLAYER_TO_CONTAINER")) {
            action = "deposit";
        } else if (action.equals("container_to_player") || direction.equals("CONTAINER_TO_PLAYER")) {
            action = "take";
        }
        if (action.isEmpty()) {
            action = "inspect";
        }
        String item = text(args, "item");
        int count = Math.max(1, Math.min(MAX_ITEMS_PER_TRANSFER, text(args, "count").equalsIgnoreCase("all") ? MAX_ITEMS_PER_TRANSFER : intArg(args, "count", 1)));
        if (action.equals("equip") || action.equals("unequip")) {
            return equip(level, player, action.equals("unequip"), item, text(args, "to").trim().toLowerCase(Locale.ROOT));
        }
        BlockPos pos = findContainer(level, player, args);
        if (pos == null) {
            return wantsLast(args) ? "Blocked: I have not seen you open a container yet (open the chest first)"
                    : "Blocked: no chest, barrel or other container within " + CONTAINER_REACH + " blocks";
        }
        String why = denied(level, player, pos);
        if (why != null) {
            return "Blocked: " + why + " (" + at(pos) + ")";
        }
        Container container = containerAt(level, pos);
        if (container == null) {
            return "Blocked: nothing holds items at " + at(pos);
        }
        String where = label(level, pos);
        BlockPos fixed = pos.immutable();
        switch (action) {
            case "inspect" -> {
                Map<String, Integer> totals = new LinkedHashMap<>();
                int free = 0;
                for (int i = 0; i < container.getContainerSize(); i++) {
                    ItemStack s = container.getItem(i);
                    if (s.isEmpty()) {
                        free++;
                    } else {
                        totals.merge(itemId(s).replace("minecraft:", ""), s.getCount(), Integer::sum);
                    }
                }
                StringBuilder sb = new StringBuilder("The ").append(where).append(" holds ");
                if (totals.isEmpty()) {
                    sb.append("nothing");
                } else {
                    totals.forEach((k, v) -> sb.append(v).append("x ").append(k).append(", "));
                    sb.setLength(sb.length() - 2);
                }
                return sb.append(" (").append(free).append(" of ").append(container.getContainerSize()).append(" slots free)").toString();
            }
            case "take" -> {
                List<ItemStack> moved = moveMatching(container, player.getInventory(), item, count, null, player);
                if (moved.isEmpty()) {
                    return "Blocked: the " + where + " has no " + (item.isEmpty() ? "items" : item) + " (or your inventory is full)";
                }
                recordUndo((lvl, pl) -> returnStacks(lvl, pl, fixed, moved, false));
                return "Transferred " + describe(moved) + " from " + where + " into player inventory";
            }
            case "deposit" -> {
                String wanted = item.isEmpty() ? itemId(player.getMainHandItem()) : item;
                if (item.isEmpty() && player.getMainHandItem().isEmpty()) {
                    return "Blocked: name an item to deposit (your hand is empty)";
                }
                List<ItemStack> moved = moveMatching(player.getInventory(), container, wanted, count, null, player);
                if (moved.isEmpty()) {
                    return "Blocked: nothing deposited (you have no " + wanted + ", or the " + where + " is full)";
                }
                recordUndo((lvl, pl) -> returnStacks(lvl, pl, fixed, moved, true));
                return "Transferred " + describe(moved) + " from player inventory into " + where;
            }
            default -> {
                return "Blocked: unknown action " + action + " (inspect, take, deposit, equip, unequip)";
            }
        }
    }

    /**
     * SORT_CONTAINER: merges the stacks of a container and orders them by item id (the container is x/y/z, "last", the crosshair's, the last opened or the
     * nearest). Nothing is lost: only the layout changes, and the undo restores the old layout.
     */
    public static String sortContainer(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player";
        }
        BlockPos pos = findContainer(level, player, args);
        if (pos == null) {
            return wantsLast(args) ? "Blocked: I have not seen you open a container yet (open the chest first)" : "Blocked: no container within " + CONTAINER_REACH + " blocks";
        }
        String why = denied(level, player, pos);
        if (why != null) {
            return "Blocked: " + why + " (" + at(pos) + ")";
        }
        Container container = containerAt(level, pos);
        if (container == null) {
            return "Blocked: nothing holds items at " + at(pos);
        }
        List<ItemStack> before = new ArrayList<>();
        List<ItemStack> merged = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack s = container.getItem(i);
            before.add(s.copy());
            if (s.isEmpty()) {
                continue;
            }
            ItemStack rest = s.copy();
            for (ItemStack m : merged) {
                if (rest.isEmpty()) {
                    break;
                }
                if (ItemStack.isSameItemSameComponents(m, rest) && m.getCount() < m.getMaxStackSize()) {
                    int move = Math.min(rest.getCount(), m.getMaxStackSize() - m.getCount());
                    m.grow(move);
                    rest.shrink(move);
                }
            }
            if (!rest.isEmpty()) {
                merged.add(rest);
            }
        }
        merged.sort(Comparator.comparing((ItemStack s) -> itemId(s)).thenComparing(s -> -s.getCount()));
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, i < merged.size() ? merged.get(i) : ItemStack.EMPTY);
        }
        container.setChanged();
        BlockPos fixed = pos.immutable();
        long usedBefore = before.stream().filter(s -> !s.isEmpty()).count();
        recordUndo((lvl, pl) -> {
            Container c = containerAt(lvl, fixed);
            if (c == null || c.getContainerSize() != before.size()) {
                throw new IllegalStateException("the container at " + at(fixed) + " is gone");
            }
            for (int i = 0; i < before.size(); i++) {
                c.setItem(i, before.get(i).copy());
            }
            c.setChanged();
            return "put the " + label(lvl, fixed) + " back in its old order";
        });
        return "Sorted " + label(level, pos) + ": " + usedBefore + " stacks became " + merged.size();
    }

    /** DOCK_HOLOGRAM: wakes Cora as a drone if she is not (summon), then snaps her into the nearest Forge Holo Emitter (it lights up) as a hologram. */
    public static String dockHologram(ServerLevel level, @Nullable ServerPlayer player) {
        if (player == null) {
            return "Blocked: there is no player";
        }
        if (CoraCompanions.findHologram(level, player) != null) {
            return "Already docked in the emitter";
        }
        if (CoraCompanions.findDrone(level, player) == null) {
            CoraCompanions.summon(player);
        }
        CoraCompanions.Result result = CoraCompanions.dock(player);
        if (!result.ok()) {
            return "Blocked: " + result.message();
        }
        recordUndo((lvl, pl) -> {
            if (pl == null || CoraCompanions.findHologram(lvl, pl) == null) {
                throw new IllegalStateException("I am no longer docked");
            }
            return CoraCompanions.follow(pl).message().toLowerCase(Locale.ROOT);
        });
        return result.message();
    }

    /** Undo of a transfer: the same stacks go back. {@code wasDeposit}: they went player -> container, so they come back container -> player. */
    private static String returnStacks(ServerLevel level, @Nullable ServerPlayer player, BlockPos pos, List<ItemStack> moved, boolean wasDeposit) {
        Container container = containerAt(level, pos);
        if (container == null || player == null) {
            throw new IllegalStateException("the container at " + at(pos) + " or the player is gone");
        }
        Container from = wasDeposit ? container : player.getInventory();
        Container to = wasDeposit ? player.getInventory() : container;
        int returned = 0;
        for (ItemStack stack : moved) {
            returned += total(moveMatching(from, to, "", stack.getCount(), stack, player));
        }
        if (returned == 0) {
            throw new IllegalStateException("none of the " + describe(moved) + " are there any more");
        }
        return "returned " + returned + "x " + BuiltInRegistries.ITEM.getKey(moved.get(0).getItem())
                + (wasDeposit ? " from the " + label(level, pos) + " to the player" : " from the player into the " + label(level, pos));
    }

    private static String equip(ServerLevel level, ServerPlayer player, boolean unequip, String item, String to) {
        CoraBotEntity drone = CoraCompanions.findDrone(level, player);
        if (unequip) {
            if (drone == null || drone.getMainHandItem().isEmpty()) {
                return "Blocked: I am holding nothing";
            }
            ItemStack held = drone.getMainHandItem().copy();
            drone.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            giveOrDrop(player, held);
            return "Gave you back " + held.getCount() + "x " + itemId(held);
        }
        if (item.isEmpty()) {
            return "Blocked: name the item to equip";
        }
        int slotIndex = -1;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (matches(player.getInventory().getItem(i), item)) {
                slotIndex = i;
                break;
            }
        }
        if (slotIndex < 0) {
            return "Blocked: you have no " + item;
        }
        if (to.equals("cora") || to.equals("drone")) {
            if (drone == null) {
                return "Blocked: I am not awake as a drone, so I have no hand to hold it (use /cora spawn)";
            }
            ItemStack one = player.getInventory().removeItem(slotIndex, 1);
            ItemStack previous = drone.getMainHandItem().copy();
            drone.setItemSlot(EquipmentSlot.MAINHAND, one);
            giveOrDrop(player, previous);
            recordUndo((lvl, pl) -> {
                CoraBotEntity d = pl == null ? null : CoraCompanions.findDrone(lvl, pl);
                if (d == null || !ItemStack.isSameItemSameComponents(d.getMainHandItem(), one)) {
                    throw new IllegalStateException("Cora no longer holds that item");
                }
                d.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                giveOrDrop(pl, one.copy());
                return "took " + itemId(one) + " back from Cora's hand";
            });
            return "I am holding " + itemId(one) + " now (it stays with me through dock and follow; ask me to unequip)";
        }
        ItemStack one = player.getInventory().removeItem(slotIndex, 1);
        EquipmentSlot slot = player.getEquipmentSlotForItem(one);
        ItemStack previous = player.getItemBySlot(slot).copy();
        player.setItemSlot(slot, one);
        giveOrDrop(player, previous);
        recordUndo((lvl, pl) -> {
            if (pl == null || !ItemStack.isSameItemSameComponents(pl.getItemBySlot(slot), one)) {
                throw new IllegalStateException("the " + itemId(one) + " is no longer in your " + slot.getName() + " slot");
            }
            pl.setItemSlot(slot, ItemStack.EMPTY);
            giveOrDrop(pl, one.copy());
            return "took the " + itemId(one) + " off your " + slot.getName() + " slot";
        });
        return "Equipped " + itemId(one) + " on you (" + slot.getName() + ")";
    }

    // ------------------------------------------------------------------------------------------------ movement

    /**
     * MOVE_TO: sends the drone to {x, y, z}, or {@code target}: player (default: beside you), crosshair (the block you look at) or emitter (the nearest
     * Forge Holo Emitter). She hovers there for a while and then comes back.
     */
    public static String moveTo(ServerLevel level, ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player for me to fly with";
        }
        CoraBotEntity drone = CoraCompanions.findDrone(level, player);
        if (drone == null) {
            return "Blocked: I am not awake as a drone (use /cora spawn, or /cora follow if I am docked)";
        }
        Vec3 target;
        String label = null;
        String what = text(args, "target").trim().toLowerCase(Locale.ROOT);
        if (args.has("x") && args.has("y") && args.has("z")) {
            try {
                target = new Vec3(args.get("x").getAsDouble(), args.get("y").getAsDouble(), args.get("z").getAsDouble());
            } catch (RuntimeException e) {
                return "Blocked: x, y and z must be numbers";
            }
        } else if (what.equals("crosshair") || what.equals("block")) {
            BlockPos look = crosshairTarget(player, 24.0);
            target = Vec3.atCenterOf(look).add(0.0, 1.5, 0.0);
        } else if (what.equals("container") || what.equals("last_container") || what.equals("chest")) {
            BlockPos chest = lastOpenedContainer(level, player);
            if (chest == null) {
                return "Blocked: I have not seen you open a container yet";
            }
            target = Vec3.atCenterOf(chest).add(0.0, 1.6, 0.0);
            label = label(level, chest);
        } else if (what.equals("emitter") || what.equals("holo_emitter")) {
            BlockPos emitter = CoraCompanions.nearestEmitter(level, player.blockPosition(), EMITTER_SEARCH_RADIUS);
            if (emitter == null) {
                return "Blocked: no Forge Holo Emitter within " + EMITTER_SEARCH_RADIUS + " blocks";
            }
            target = Vec3.atCenterOf(emitter).add(0.0, 1.6, 0.0);
        } else {
            target = CoraBotEntity.orbitTarget(player.position(), 0.0f, 0);       // "come here": back beside the player
        }
        if (!level.getWorldBorder().isWithinBounds(BlockPos.containing(target))) {
            return "Blocked: that point is outside the world border";
        }
        if (drone.position().distanceTo(target) > 200.0) {
            return "Blocked: that is more than 200 blocks away";
        }
        Vec3 from = drone.position();
        drone.flyTo(target, ERRAND_HOLD_TICKS);
        recordUndo((lvl, pl) -> {
            CoraBotEntity d = pl == null ? null : CoraCompanions.findDrone(lvl, pl);
            if (d == null || !d.isOnErrand()) {
                throw new IllegalStateException("Cora is not on that errand any more");
            }
            d.clearGoal();                                                     // called back: she returns to circling her owner
            return "called Cora back from her errand";
        });
        return "Flying to " + (label != null ? label : Math.round(target.x) + "," + Math.round(target.y) + "," + Math.round(target.z));
    }

    /** FOLLOW_PLAYER: end any errand and come back to circle the player (waking from the hologram if need be). */
    public static String followPlayer(ServerLevel level, @Nullable ServerPlayer player) {
        if (player == null) {
            return "Blocked: there is no player to follow";
        }
        CoraBotEntity drone = CoraCompanions.findDrone(level, player);
        if (drone != null) {
            drone.clearGoal();
            drone.setOwner(player);
            return "Following you";
        }
        CoraCompanions.Result result = CoraCompanions.follow(player);
        return result.ok() ? result.message() : "Blocked: " + result.message();
    }

    // ------------------------------------------------------------------------------------------------ the airship

    /** REPAIR_SHIP_HULL: puts back every hull block the ship has lost. Says so when the hull is whole. */
    public static String repairHull(@Nullable AirshipEntity ship) {
        if (ship == null) {
            return "Blocked: no airship nearby";
        }
        if (ship.getDamagedCount() == 0) {
            return "The hull is whole: nothing to repair";
        }
        int restored = ship.repairHull();
        return "Repaired " + restored + " hull block" + (restored == 1 ? "" : "s") + " (" + ship.getBlockCount() + " blocks now)";
    }

    /** The ship this player is flying, if any. */
    @Nullable
    public static AirshipEntity shipOf(@Nullable ServerPlayer player) {
        return player != null && player.getVehicle() instanceof AirshipEntity s ? s : null;
    }

    /** The ship the player flies, else the nearest one within {@link #SHIP_REACH} (repairs and the helm do not need you in the seat). */
    @Nullable
    /** "No airship within 48 blocks", plus what to do when a Helm block is near: that ship is still docked as blocks in the world and has to be launched first. */
    public static String noShipMessage(ServerLevel level, @Nullable ServerPlayer player) {
        String base = "Blocked: no airship within " + (int) SHIP_REACH + " blocks";
        if (player == null) {
            return base;
        }
        BlockPos at = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-24, -12, -24), at.offset(24, 12, 24))) {
            if (level.getBlockState(p).is(com.nkaralus.airship.registry.ModBlocks.HELM.get())) {
                return base + "; the ship with the Helm at " + p.getX() + "," + p.getY() + "," + p.getZ() + " is still docked as blocks - right-click its Helm to launch it, then ask me again";
            }
        }
        return base;
    }

    public static AirshipEntity nearestShip(ServerLevel level, @Nullable ServerPlayer player) {
        if (player == null) {
            return null;
        }
        AirshipEntity flown = shipOf(player);
        if (flown != null) {
            return flown;
        }
        return level.getEntitiesOfClass(AirshipEntity.class, player.getBoundingBox().inflate(SHIP_REACH)).stream()
                .min(Comparator.comparingDouble(s -> s.distanceToSqr(player))).orElse(null);
    }

    /**
     * The names models really use for the helm keys (heading_deg, turn_deg, cruising, cruise_throttle, altitude_y, altitude_hold, dock_90) map onto the
     * canonical ones, and an {@code order} that is itself a JSON object ({"order":"{\"heading_deg\":90}"}) is unpacked. Canonical keys always win.
     */
    public static JsonObject normalizeHelmArgs(JsonObject in) {
        JsonObject out = new JsonObject();
        in.entrySet().forEach(e -> out.add(e.getKey().trim(), e.getValue()));
        String[][] aliases = {{"heading_deg", "heading"}, {"heading_degrees", "heading"}, {"turn_deg", "turn_degrees"}, {"turn", "turn_degrees"},
                {"cruising", "cruise"}, {"altitude_y", "altitude"}, {"altitude_hold", "level_hold"}, {"dock_90", "dock"}, {"dock90", "dock"},
                {"travel", "travel_blocks"}, {"distance", "travel_blocks"}, {"blocks", "travel_blocks"}, {"distance_blocks", "travel_blocks"}};
        for (String[] a : aliases) {
            if (out.has(a[0]) && !out.has(a[1]) && !out.get(a[0]).isJsonNull()) {
                out.add(a[1], out.get(a[0]));
            }
        }
        if (out.has("cruise_throttle") && !out.has("cruise")) {
            try {
                out.addProperty("cruise", out.get("cruise_throttle").getAsDouble() > 0.0);
            } catch (RuntimeException ignored) {
                // not a number: left out, the helm reports what it did do
            }
        }
        String order = text(out, "order").trim();
        if (order.startsWith("{")) {
            try {
                JsonObject inner = com.google.gson.JsonParser.parseString(order).getAsJsonObject();
                out.remove("order");
                JsonObject merged = normalizeHelmArgs(inner);
                merged.entrySet().forEach(e -> {
                    if (!out.has(e.getKey())) {
                        out.add(e.getKey(), e.getValue());
                    }
                });
            } catch (RuntimeException ignored) {
                // stays as text and is reported as an unknown order
            }
        }
        return out;
    }

    private static final Map<String, Float> COMPASS = Map.of(
            "north", 0.0f, "northeast", 45.0f, "east", 90.0f, "southeast", 135.0f,
            "south", 180.0f, "southwest", 225.0f, "west", 270.0f, "northwest", 315.0f);

    /**
     * HELM_SET with structured args (any combination): {@code altitude} (world Y to fly to and hold), {@code heading} (compass degrees or a compass
     * word), {@code turn_degrees} (positive = to starboard), {@code cruise} (on/off), {@code level_hold} (on/off), {@code dock} (true: 90-degree cardinal
     * dock) and the plain {@code order} text (turn left, forward, reverse, stop, ...). The player must be the pilot.
     */
    public static String helmSet(ServerLevel level, @Nullable AirshipEntity ship, @Nullable ServerPlayer pilot, JsonObject args) {
        if (ship == null) {
            return noShipMessage(level, pilot);
        }
        String seated = "";
        if (pilot != null && !ship.isPilot(pilot)) {
            if (ship.getPilot() != null) {
                return "Blocked: someone else has the helm";
            }
            ship.boardAsPilot(pilot);                              // nobody is at the wheel: Cora seats her player there first
            seated = "You take the helm. ";
        } else if (pilot == null) {
            return "Blocked: there is nobody to take the helm";
        }
        String r = applyHelm(level, ship, pilot, args);
        return r.startsWith("Blocked") || r.startsWith("Unknown") ? r : seated + r;
    }

    /** The helm orders themselves. {@code pilot} may be null (Cora crewing an unmanned ship): only the dock order needs someone at the helm. */
    private static String applyHelm(ServerLevel level, AirshipEntity ship, @Nullable ServerPlayer pilot, JsonObject args) {
        args = normalizeHelmArgs(args);
        List<String> done = new ArrayList<>();
        if (args.has("altitude")) {
            double y = Double.NaN;
            try {
                y = args.get("altitude").getAsDouble();
            } catch (RuntimeException ignored) {
                // reported below
            }
            if (Double.isNaN(y) || y < level.getMinBuildHeight() + 5 || y > level.getMaxBuildHeight() - 5) {
                return "Blocked: altitude must be a height between " + (level.getMinBuildHeight() + 5) + " and " + (level.getMaxBuildHeight() - 5);
            }
            ship.orderAltitude(y);
            done.add("flying to altitude " + Math.round(y));
        }
        String heading = text(args, "heading").trim().toLowerCase(Locale.ROOT);
        if (!heading.isEmpty()) {
            Float yaw = COMPASS.get(heading);
            if (yaw == null) {
                try {
                    yaw = (float) Double.parseDouble(heading);
                } catch (NumberFormatException e) {
                    return "Blocked: heading must be degrees or a compass word like north";
                }
            }
            ship.orderHeading(yaw);
            done.add("turning to heading " + Math.round(Math.floorMod(Math.round(yaw), 360)));
        }
        if (args.has("travel_blocks")) {
            int blocks = intArg(args, "travel_blocks", 0);
            if (blocks < 1 || blocks > 2000) {
                return "Blocked: travel_blocks must be between 1 and 2000";
            }
            ship.orderTravel(blocks);
            done.add("travelling " + blocks + " blocks");
        }
        if (args.has("turn_degrees")) {
            int degrees = intArg(args, "turn_degrees", 0);
            ship.orderTurnBy(degrees);
            done.add("turning " + Math.abs(degrees) + " degrees to " + (degrees >= 0 ? "starboard" : "port"));
        }
        Boolean cruise = boolArg(args, "cruise");
        if (cruise != null) {
            ship.setCruise(cruise);
            done.add("cruise " + (cruise ? "ON" : "OFF"));
        }
        Boolean hold = boolArg(args, "level_hold");
        if (hold != null) {
            ship.setLevelHold(hold);
            done.add("level hold " + (hold ? "ON" : "OFF"));
        }
        if (Boolean.TRUE.equals(boolArg(args, "dock"))) {
            if (pilot == null) {
                done.add("could not dock (docking needs someone at the helm)");
            } else {
                ship.handleCommand(pilot, ShipCommand.DOCK);
                done.add("docked at 90 degrees");
            }
        }
        String order = text(args, "order");
        if (!order.isEmpty()) {
            String r = pilot == null ? "Unknown helm order: " + order : helmCommand(ship, pilot, order);
            if (r.startsWith("Unknown helm order") && done.isEmpty()) {
                return r;
            }
            if (!r.startsWith("Unknown helm order")) {
                done.add(r.substring(0, 1).toLowerCase(Locale.ROOT) + r.substring(1));
            }
        }
        if (done.isEmpty()) {
            return "Unknown helm order: " + args;
        }
        String joined = String.join(", ", done);
        return joined.substring(0, 1).toUpperCase(Locale.ROOT) + joined.substring(1);
    }

    public static String helmCommand(AirshipEntity ship, ServerPlayer pilot, String order) {
        if (ship == null) return "Blocked: no airship nearby";
        if (order != null && order.trim().startsWith("{") && ship.level() instanceof ServerLevel serverLevel) {      // a structured order the model wrote as text
            JsonObject json;
            try {
                json = normalizeHelmArgs(com.google.gson.JsonParser.parseString(order.trim()).getAsJsonObject());
            } catch (RuntimeException e) {
                return "Unknown helm order: " + order;
            }
            String done = applyHelm(serverLevel, ship, pilot, json);
            List<String> facts = new ArrayList<>();
            for (String k : new String[]{"heading", "altitude", "turn_degrees", "travel_blocks", "cruise", "level_hold"}) {
                if (json.has(k)) {
                    String v = json.get(k).getAsString();
                    try {
                        v = Double.toString(Double.parseDouble(v));
                    } catch (NumberFormatException ignored) {
                        // a compass word or a boolean stays as written
                    }
                    facts.add(k + "=" + v);
                }
            }
            return done + (facts.isEmpty() ? "" : " [" + String.join(", ", facts) + "]");
        }
        if (pilot == null || !ship.isPilot(pilot)) return "Blocked: take the helm first";
        String o = order == null ? "" : order.trim().toLowerCase(Locale.ROOT);
        if (o.contains("cruise")) {
            ship.handleCommand(pilot, ShipCommand.TOGGLE_CRUISE);
            return "Toggled Airship Cruise " + (ship.isCruising() ? "ON" : "OFF");
        }
        if (o.contains("left") || o.contains("port")) {
            ship.orderAuto(0.0f, 1.0f, TURN_TICKS);
            return "Turning Airship left";
        }
        if (o.contains("right") || o.contains("starboard")) {
            ship.orderAuto(0.0f, -1.0f, TURN_TICKS);
            return "Turning Airship right";
        }
        if (o.contains("reverse") || o.contains("back")) {
            ship.orderAuto(-1.0f, 0.0f, REVERSE_TICKS);
            return "Reversing Airship";
        }
        if (o.contains("forward") || o.contains("ahead") || o.contains("full")) {
            ship.orderAuto(1.0f, 0.0f, FORWARD_TICKS);
            return "Airship ahead";
        }
        if (o.contains("stop") || o.contains("halt") || o.contains("brake")) {
            ship.clearAutopilot();
            ship.handleCommand(pilot, ShipCommand.LEVEL_HOLD);
            return "Airship stopping and holding level";
        }
        if (o.contains("dock")) {
            ship.handleCommand(pilot, ShipCommand.DOCK);
            return "Docked Airship";
        }
        if (o.contains("level") || o.contains("hold")) {
            ship.handleCommand(pilot, ShipCommand.LEVEL_HOLD);
            return "Engaged Level Hold";
        }
        return "Unknown helm order: " + order;
    }

    public static String fireBroadside(AirshipEntity ship, ServerPlayer pilot, String side) {
        if (ship == null) return "Blocked: no airship nearby";
        if (pilot == null || pilot.getVehicle() != ship) return "Blocked: take a seat on the ship first";
        String s = side == null ? "" : side.trim().toLowerCase(Locale.ROOT);
        boolean fired;
        String what;
        if (s.contains("port")) {
            fired = ship.handleCommand(pilot, ShipCommand.FIRE_PORT);
            what = "port";
        } else if (s.contains("starboard")) {
            fired = ship.handleCommand(pilot, ShipCommand.FIRE_STARBOARD);
            what = "starboard";
        } else {
            fired = ship.handleCommand(pilot, ShipCommand.FIRE_ALL);
            what = "all";
        }
        return fired ? "Fired " + what + " broadside" : "Blocked: the " + what + " guns are reloading or the ship has none there";
    }

    // ------------------------------------------------------------------------------------------------ entities

    private static boolean eligible(Entity e, ServerPlayer player, String type) {
        if (e == player || e instanceof Player || e instanceof FakePlayer || e instanceof CoraBotEntity || e instanceof CoraHologramEntity
                || e instanceof AirshipEntity || !e.isAlive() || e.isSpectator()) {
            return false;                                                    // never other players, never Cora herself, never a ship (that is the helm tool)
        }
        return type.isEmpty() || BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().contains(type);
    }

    @Nullable
    private static Entity targetEntity(ServerLevel level, ServerPlayer player, String type) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 end = eye.add(look.scale(ENTITY_REACH));
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, end, player.getBoundingBox().expandTowards(look.scale(ENTITY_REACH)).inflate(1.0),
                e -> eligible(e, player, type), ENTITY_REACH * ENTITY_REACH);
        if (hit != null) {
            return hit.getEntity();
        }
        AABB near = player.getBoundingBox().inflate(4.0);
        return level.getEntities(player, near, e -> eligible(e, player, type)).stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);
    }

    /**
     * INTERACT_ENTITY: {@code action} interact (right-click it: trade with a villager, sit a wolf, feed, saddle... exactly what your right-click does),
     * mount (you ride it), dismount, or info / talk (what it is and how it is). The target is the entity in the crosshair, else the nearest within 4
     * blocks, optionally filtered by {@code type} (villager, horse, boat...). Other players and ships are never targets and nothing is ever attacked.
     */
    public static String interactEntity(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player to act through";
        }
        String action = text(args, "action").trim().toLowerCase(Locale.ROOT);
        if (action.equals("dismount")) {
            if (!player.isPassenger()) {
                return "Blocked: you are not riding anything";
            }
            player.stopRiding();
            return "You dismount";
        }
        String type = text(args, "type").trim().toLowerCase(Locale.ROOT);
        Entity target = targetEntity(level, player, type);
        if (target == null) {
            return "Blocked: no " + (type.isEmpty() ? "creature" : type) + " within reach";
        }
        String name = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getPath();
        if (action.isEmpty() || action.equals("info") || action.equals("talk") || action.equals("look")) {
            String health = target instanceof net.minecraft.world.entity.LivingEntity le ? ", health " + Math.round(le.getHealth()) + "/" + Math.round(le.getMaxHealth()) : "";
            return "A " + name + (target.hasCustomName() ? " called " + target.getCustomName().getString() : "") + health + ", " + Math.round(target.distanceTo(player)) + " blocks away";
        }
        if (action.equals("mount") || action.equals("ride")) {
            return player.startRiding(target, true) ? "You mount the " + name : "Blocked: you cannot ride the " + name;
        }
        if (action.equals("interact") || action.equals("use") || action.equals("trade") || action.equals("command")) {
            InteractionResult result = player.interactOn(target, InteractionHand.MAIN_HAND);
            return result.consumesAction() ? "Interacted with the " + name : "Blocked: the " + name + " did nothing";
        }
        return "Blocked: unknown action " + action + " (interact, mount, dismount, info)";
    }

    /** Spawn a cyan/gold particle beam from Cora's hologram emitter to the target BlockPos. */
    public static int spawnHologramBeam(ServerLevel level, BlockPos from, BlockPos to) {
        if (level == null || from == null || to == null) return 0;
        Vec3 start = Vec3.atCenterOf(from);
        Vec3 end = Vec3.atCenterOf(to);
        Vec3 delta = end.subtract(start);
        int steps = Math.max(4, Math.min(24, (int) (delta.length() * 2.0)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            Vec3 p = start.add(delta.scale(t));
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 2 == 0) {
                level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK, p.x, p.y, p.z, 1, 0.02, 0.02, 0.02, 0.0);
            }
        }
        return steps + 1;
    }
}
