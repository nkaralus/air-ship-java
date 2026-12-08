package com.nkaralus.airship.cora;

import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

/**
 * Real in-world actuator for Cora on the 20 TPS server thread (`server.execute(...)`).
 * Uses NeoForge `FakePlayerFactory.getMinecraft(serverLevel)` for block placement/breaking
 * and direct entity/ship hooks for movement, docking, helm orders, and broadsides.
 */
public final class CoraWorldExecutor {
    private CoraWorldExecutor() {}

    public static String placeBlock(ServerLevel level, ServerPlayer actor, BlockPos pos, String blockId) {
        ResourceLocation rl = ResourceLocation.tryParse(
                blockId.contains(":") ? blockId : "minecraft:" + blockId);
        Block block = rl != null ? BuiltInRegistries.BLOCK.get(rl) : Blocks.AIR;
        if (block == Blocks.AIR) {
            return "Blocked: unknown block " + blockId;
        }
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        fp.setPos(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        BlockState state = block.defaultBlockState();
        if (!level.setBlockAndUpdate(pos, state)) {
            return "Blocked: could not place " + rl + " at " + pos.toShortString();
        }
        return "Placed " + rl + " at " + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    public static String breakBlock(ServerLevel level, BlockPos pos) {
        if (level.isEmptyBlock(pos)) {
            return "Nothing to break at " + pos.getX() + "," + pos.getY() + "," + pos.getZ();
        }
        FakePlayer fp = FakePlayerFactory.getMinecraft(level);
        boolean ok = fp.gameMode.destroyBlock(pos);
        return ok
                ? "Broke block at " + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                : "Blocked: could not break at " + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    public static BlockPos crosshairTarget(ServerPlayer player, double range) {
        HitResult hit = player.pick(range, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            return bhr.getBlockPos();
        }
        Vec3 look = player.getLookAngle();
        return BlockPos.containing(
                player.getX() + look.x * 3.0,
                player.getY() + 1.5 + look.y * 3.0,
                player.getZ() + look.z * 3.0);
    }

    public static String helmCommand(AirshipEntity ship, ServerPlayer pilot, String order) {
        if (ship == null) return "Blocked: no airship nearby";
        String o = order == null ? "" : order.trim().toLowerCase();
        if (o.contains("cruise")) {
            ship.handleCommand(pilot, ShipCommand.TOGGLE_CRUISE);
            return "Toggled Airship Cruise";
        }
        if (o.contains("left")) {
            ship.setPilotInput(0.0f, 1.0f);
            return "Turned Airship left";
        }
        if (o.contains("right")) {
            ship.setPilotInput(0.0f, -1.0f);
            return "Turned Airship right";
        }
        if (o.contains("dock")) {
            ship.handleCommand(pilot, ShipCommand.DOCK);
            return "Docked Airship";
        }
        if (o.contains("level")) {
            ship.handleCommand(pilot, ShipCommand.LEVEL_HOLD);
            return "Engaged Level Hold";
        }
        return "Unknown helm order: " + order;
    }

    public static String fireBroadside(AirshipEntity ship, ServerPlayer pilot, String side) {
        if (ship == null) return "Blocked: no airship nearby";
        String s = side == null ? "" : side.trim().toLowerCase();
        if (s.contains("port")) {
            ship.handleCommand(pilot, ShipCommand.FIRE_PORT);
            return "Fired port broadside";
        }
        if (s.contains("starboard")) {
            ship.handleCommand(pilot, ShipCommand.FIRE_STARBOARD);
            return "Fired starboard broadside";
        }
        ship.handleCommand(pilot, ShipCommand.FIRE_ALL);
        return "Fired all broadsides";
    }
}
