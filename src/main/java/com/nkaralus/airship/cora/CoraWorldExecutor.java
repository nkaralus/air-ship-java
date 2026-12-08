package com.nkaralus.airship.cora;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import java.util.Locale;

/**
 * Real in-world actuator for Cora on the 20 TPS server thread (`server.execute(...)`).
 * Uses NeoForge `FakePlayerFactory.getMinecraft(serverLevel)` for block placement/breaking
 * and direct entity/ship hooks for movement, docking, helm orders, and broadsides.
 * Every method returns one honest line: what happened, or "Blocked: why". Nothing here reports success it did not achieve.
 */
public final class CoraWorldExecutor {
    /** Default length of a timed helm order, in ticks: a quarter turn, a few seconds of thrust, a short back-off. */
    public static final int TURN_TICKS = 20;
    public static final int FORWARD_TICKS = 60;
    public static final int REVERSE_TICKS = 30;
    /** How long a MOVE_TO errand hovers at its destination. */
    public static final int ERRAND_HOLD_TICKS = 120;

    private CoraWorldExecutor() {}

    private static String at(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** Spawn protection and the player's own build rights; a null actor (a test or the console) is not restricted. */
    private static boolean mayEdit(ServerLevel level, ServerPlayer actor, BlockPos pos) {
        return actor == null || (level.mayInteract(actor, pos) && !actor.blockActionRestricted(level, pos, actor.gameMode.getGameModeForPlayer()));
    }

    public static String placeBlock(ServerLevel level, ServerPlayer actor, BlockPos pos, String blockId) {
        ResourceLocation rl = ResourceLocation.tryParse(
                blockId.contains(":") ? blockId : "minecraft:" + blockId);
        Block block = rl != null ? BuiltInRegistries.BLOCK.get(rl) : Blocks.AIR;
        if (block == Blocks.AIR) {
            return "Blocked: unknown block " + blockId;
        }
        if (!mayEdit(level, actor, pos)) {
            return "Blocked: you may not build at " + at(pos);
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.isAir() && !existing.canBeReplaced()) {
            return "Blocked: " + BuiltInRegistries.BLOCK.getKey(existing.getBlock()) + " is in the way at " + at(pos);
        }
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        fp.setPos(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        BlockState state = block.defaultBlockState();
        if (!level.setBlockAndUpdate(pos, state)) {
            return "Blocked: could not place " + rl + " at " + at(pos);
        }
        return "Placed " + rl + " at " + at(pos);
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
        if (!mayEdit(level, actor, pos)) {
            return "Blocked: you may not break blocks at " + at(pos);
        }
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        boolean ok = fp.gameMode.destroyBlock(pos);
        return ok
                ? "Broke block at " + at(pos)
                : "Blocked: could not break at " + at(pos);
    }

    /** The block the player is looking at (what BREAK_BLOCK and USE_OR_OPEN_TARGET act on), or a point 3 blocks ahead of the eyes when nothing is in reach. */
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

    /** USE_OR_OPEN_TARGET: right-click the block the player is looking at (doors, levers, buttons, chests...). */
    public static String useTarget(ServerLevel level, ServerPlayer player) {
        if (player == null) {
            return "Blocked: there is no player to look through";
        }
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (!(hit instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return "Blocked: you are not looking at a block";
        }
        BlockPos pos = bhr.getBlockPos();
        if (!mayEdit(level, player, pos)) {
            return "Blocked: you may not use blocks at " + at(pos);
        }
        InteractionResult result = level.getBlockState(pos).useWithoutItem(level, player, bhr);
        String name = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
        return result.consumesAction() ? "Used " + name + " at " + at(pos) : "Blocked: " + name + " at " + at(pos) + " did nothing";
    }

    /** MOVE_TO: sends the drone to {x, y, z} (or {"target": "player"}), where it hovers for a while and then comes back. */
    public static String moveTo(ServerLevel level, ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player for me to fly with";
        }
        CoraBotEntity drone = CoraCompanions.findDrone(level, player);
        if (drone == null) {
            return "Blocked: I am not awake as a drone (use /cora spawn, or /cora follow if I am docked)";
        }
        Vec3 target;
        if (args.has("x") && args.has("y") && args.has("z")) {
            try {
                target = new Vec3(args.get("x").getAsDouble(), args.get("y").getAsDouble(), args.get("z").getAsDouble());
            } catch (RuntimeException e) {
                return "Blocked: x, y and z must be numbers";
            }
        } else {
            target = CoraBotEntity.orbitTarget(player.position(), 0.0f, 0);       // "come here": back beside the player
        }
        if (!level.getWorldBorder().isWithinBounds(BlockPos.containing(target))) {
            return "Blocked: that point is outside the world border";
        }
        if (drone.position().distanceTo(target) > 200.0) {
            return "Blocked: that is more than 200 blocks away";
        }
        drone.flyTo(target, ERRAND_HOLD_TICKS);
        return "Flying to " + Math.round(target.x) + "," + Math.round(target.y) + "," + Math.round(target.z);
    }

    /** REPAIR_SHIP_HULL: the hull has no damage model (cannon fire never removes hull voxels), so there is never anything to repair. Says so. */
    public static String repairHull(AirshipEntity ship) {
        return ship == null
                ? "Blocked: no airship nearby"
                : "Blocked: the hull cannot be damaged yet, so there is nothing to repair";
    }

    /** The ship this player is flying, if any. */
    public static AirshipEntity shipOf(ServerPlayer player) {
        return player != null && player.getVehicle() instanceof AirshipEntity s ? s : null;
    }

    public static String helmCommand(AirshipEntity ship, ServerPlayer pilot, String order) {
        if (ship == null) return "Blocked: no airship nearby";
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
            ship.orderAuto(0.0f, 0.0f, 0);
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

    /** A JSON number or string as text ("" when absent). */
    public static String text(JsonObject args, String key) {
        JsonElement e = args.get(key);
        return e == null || e.isJsonNull() ? "" : e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }
}
