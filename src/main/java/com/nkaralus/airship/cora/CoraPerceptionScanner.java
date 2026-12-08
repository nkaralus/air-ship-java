package com.nkaralus.airship.cora;

import com.google.gson.Gson;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Live world "eyes" for Cora: builds a compact JSON `world_view` snapshot
 * before every :8082 model turn.
 */
public final class CoraPerceptionScanner {
    private static final Gson GSON = new Gson();

    private CoraPerceptionScanner() {}

    /** The nearest airship within reach (or the one flown): tier, position, heading, cruise and hull damage; null when there is none. */
    static Map<String, Object> airshipTelemetry(ServerPlayer player) {
        AirshipEntity near = CoraWorldExecutor.nearestShip(player.serverLevel(), player);
        if (near == null) {
            return null;
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("piloting", near.isPilot(player));
        t.put("tier", near.getTier().name());
        t.put("pos", new int[]{(int) near.getX(), (int) near.getY(), (int) near.getZ()});
        t.put("altitude_y", near.getY());
        t.put("heading_deg", near.getYRot());
        t.put("cruising", near.isCruising());
        t.put("hull_damaged_blocks", near.getDamagedCount());
        t.put("distance", Math.round(near.distanceTo(player)));
        t.put("platform_map", platformMap(near));
        return t;
    }

    /**
     * What is on the ship's platform, from its own block grid (hull-local offsets from the helm, bow = -Z): the helm, the cannons and the crew
     * blocks. Cora answers "do you see the helm?" from this, so it must name only what is really there.
     */
    public static Map<String, Object> platformMap(AirshipEntity ship) {
        Map<String, Object> m = new LinkedHashMap<>();
        java.util.List<int[]> cannons = new java.util.ArrayList<>();
        java.util.List<int[]> storage = new java.util.ArrayList<>();
        java.util.List<int[]> workstations = new java.util.ArrayList<>();
        boolean helm = false;
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            var state = v.state();
            int[] at = {v.dx(), v.dy(), v.dz()};
            if (state.is(com.nkaralus.airship.registry.ModBlocks.HELM.get())) {
                helm = true;
            } else if (state.is(com.nkaralus.airship.registry.ModBlocks.AIRSHIP_CANNON.get())) {
                cannons.add(at);
            } else if (state.is(net.minecraft.world.level.block.Blocks.CHEST) || state.is(net.minecraft.world.level.block.Blocks.BARREL)) {
                storage.add(at);
            } else if (state.is(net.minecraft.world.level.block.Blocks.FURNACE) || state.is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE)) {
                workstations.add(at);
            }
        }
        m.put("has_helm", helm);
        m.put("helm_world_pos", new int[]{(int) ship.getX(), (int) ship.getY(), (int) ship.getZ()});
        m.put("helm_offset", new int[]{0, 0, 0});
        m.put("block_count", ship.getBlockCount());
        m.put("cannons", cannons.size() > 12 ? cannons.subList(0, 12) : cannons);
        m.put("platform_chests", storage.size() > 12 ? storage.subList(0, 12) : storage);
        m.put("platform_workstations", workstations.size() > 12 ? workstations.subList(0, 12) : workstations);
        m.put("damaged_hull_count", ship.getDamagedCount());
        return m;
    }

    /** What the player is looking at: the block (id and position) or the entity, or null. */
    static Map<String, Object> crosshairTarget(ServerPlayer player, HitResult hit) {
        Map<String, Object> t = new LinkedHashMap<>();
        if (hit instanceof BlockHitResult bhr && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = bhr.getBlockPos();
            t.put("kind", "block");
            t.put("block", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(player.level().getBlockState(bp).getBlock()).toString());
            t.put("pos", new int[]{bp.getX(), bp.getY(), bp.getZ()});
            return t;
        }
        net.minecraft.world.phys.EntityHitResult eh = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(player, player.getEyePosition(),
                player.getEyePosition().add(player.getLookAngle().scale(8.0)), player.getBoundingBox().expandTowards(player.getLookAngle().scale(8.0)).inflate(1.0),
                e -> !e.isSpectator() && e.isPickable(), 64.0);
        if (eh != null) {
            t.put("kind", "entity");
            t.put("entity", net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(eh.getEntity().getType()).toString());
            return t;
        }
        return null;
    }

    public static String scanWorldView(ServerPlayer player, CoraContextWindow ctx) {
        return scanWorldView(player, ctx, java.util.List.of());
    }

    /** The world as Cora reads it each turn: what the player sees, their last opened container, their last actions, Cora's plan so far and the lessons that apply. */
    public static String scanWorldView(ServerPlayer player, CoraContextWindow ctx, java.util.List<String> lessons) {
        Map<String, Object> view = new LinkedHashMap<>();
        if (player != null) {
            view.put("player_pos", new double[]{player.getX(), player.getY(), player.getZ()});
            view.put("held_item", player.getMainHandItem().getItem().toString());
            HitResult hit = player.pick(8.0D, 0.0F, false);
            if (hit instanceof BlockHitResult bhr && hit.getType() == HitResult.Type.BLOCK) {
                BlockPos bp = bhr.getBlockPos();
                view.put("crosshair_block", new int[]{bp.getX(), bp.getY(), bp.getZ()});
                view.put("crosshair_state", player.level().getBlockState(bp).getBlock().getDescriptionId());
            } else {
                view.put("crosshair_block", null);
            }

            view.put("crosshair_target", crosshairTarget(player, hit));
            Map<String, Object> telemetry = airshipTelemetry(player);
            if (telemetry != null) {
                view.put("airship_telemetry", telemetry);
            }
            if (player.getVehicle() instanceof AirshipEntity ship) {
                Map<String, Object> shipInfo = new LinkedHashMap<>();
                shipInfo.put("tier", ship.getTier().name());
                shipInfo.put("altitude_y", ship.getY());
                shipInfo.put("heading_deg", ship.getYRot());
                shipInfo.put("cruising", ship.isCruising());
                view.put("airship", shipInfo);

                view.put("platform_map", platformMap(ship));
            }
        }
        if (player != null) {
            CoraContextWindow.PlayerState state = ctx.state(player.getUUID());
            view.put("last_opened_container", state.last_opened_container);
            view.put("bobby", BobbyManager.status(player));
            view.put("recent_player_actions", state.recent_player_actions);
            view.put("current_plan", state.current_plan);
        }
        if (!lessons.isEmpty()) {
            view.put("lessons", lessons);
        }
        view.put("context", ctx.promptView());
        return GSON.toJson(view);
    }
}
