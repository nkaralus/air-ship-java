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

    public static String scanWorldView(ServerPlayer player, CoraContextWindow ctx) {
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

            if (player.getVehicle() instanceof AirshipEntity ship) {
                Map<String, Object> shipInfo = new LinkedHashMap<>();
                shipInfo.put("tier", ship.getTier().name());
                shipInfo.put("altitude_y", ship.getY());
                shipInfo.put("heading_deg", ship.getYRot());
                shipInfo.put("cruising", ship.isCruising());
                view.put("airship", shipInfo);
            }
        }
        view.put("context", ctx);
        return GSON.toJson(view);
    }
}
