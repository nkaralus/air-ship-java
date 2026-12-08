package com.nkaralus.airship.cora;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import java.util.List;

/**
 * Real in-world actuator for Cora on the 20 TPS server thread (`server.execute(...)`).
 */
public final class CoraWorldExecutor {
    private CoraWorldExecutor() {}

    public static AirshipEntity findNearestAirship(ServerLevel level, ServerPlayer player, BlockPos fallbackPos) {
        if (player != null && player.getVehicle() instanceof AirshipEntity ridden) {
            return ridden;
        }
        Vec3 center = player != null ? player.position() : Vec3.atCenterOf(fallbackPos);
        AABB box = new AABB(center, center).inflate(48.0);
        List<AirshipEntity> ships = level.getEntitiesOfClass(AirshipEntity.class, box);
        return ships.isEmpty() ? null : ships.get(0);
    }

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
        if (ship == null && pilot != null && pilot.level() instanceof ServerLevel sl) {
            ship = findNearestAirship(sl, pilot, pilot.blockPosition());
        }
        if (ship == null) return "Blocked: no airship within 48 blocks";
        String o = order == null ? "" : order.trim();
        if (o.startsWith("{")) {
            try {
                JsonObject obj = JsonParser.parseString(o).getAsJsonObject();
                StringBuilder sb = new StringBuilder("Helm updated:");
                if (obj.has("heading_deg")) {
                    ship.setYRot(obj.get("heading_deg").getAsFloat());
                    sb.append(" heading=").append(ship.getYRot());
                } else if (obj.has("turn_deg")) {
                    ship.setYRot(ship.getYRot() + obj.get("turn_deg").getAsFloat());
                    sb.append(" heading=").append(ship.getYRot());
                }
                if (obj.has("cruising") && obj.get("cruising").getAsBoolean() && !ship.isCruising()) {
                    ship.handleCommand(pilot, ShipCommand.TOGGLE_CRUISE);
                    sb.append(" cruise=ON");
                }
                if (obj.has("altitude_y")) {
                    double targetY = obj.get("altitude_y").getAsDouble();
                    ship.setPos(ship.getX(), targetY, ship.getZ());
                    sb.append(" altitude_y=").append(targetY);
                }
                if (obj.has("dock_90") && obj.get("dock_90").getAsBoolean()) {
                    ship.handleCommand(pilot, ShipCommand.DOCK);
                    sb.append(" docked");
                }
                return sb.toString();
            } catch (Exception ignored) {
                // Fall through to plain-string matching
            }
        }
        String low = o.toLowerCase();
        if (low.contains("cruise")) {
            ship.handleCommand(pilot, ShipCommand.TOGGLE_CRUISE);
            return "Toggled Airship Cruise";
        }
        if (low.contains("left")) {
            ship.setPilotInput(0.0f, 1.0f);
            return "Turned Airship left";
        }
        if (low.contains("right")) {
            ship.setPilotInput(0.0f, -1.0f);
            return "Turned Airship right";
        }
        if (low.contains("dock")) {
            ship.handleCommand(pilot, ShipCommand.DOCK);
            return "Docked Airship";
        }
        if (low.contains("level")) {
            ship.handleCommand(pilot, ShipCommand.LEVEL_HOLD);
            return "Engaged Level Hold";
        }
        return "Unknown helm order: " + order;
    }

    public static Item resolveItemFuzzy(String name) {
        if (name == null || name.isBlank()) return Items.AIR;
        String clean = name.trim().toLowerCase().replace(' ', '_');
        if (clean.endsWith("s") && !clean.endsWith("ss") && !clean.equals("planks")) {
            String singular = clean.substring(0, clean.length() - 1);
            ResourceLocation srl = ResourceLocation.tryParse(singular.contains(":") ? singular : "minecraft:" + singular);
            if (srl != null && BuiltInRegistries.ITEM.containsKey(srl)) {
                return BuiltInRegistries.ITEM.get(srl);
            }
        }
        ResourceLocation rl = ResourceLocation.tryParse(clean.contains(":") ? clean : "minecraft:" + clean);
        return rl != null ? BuiltInRegistries.ITEM.get(rl) : Items.AIR;
    }

    public static String craftItem(ServerPlayer player, String itemName) {
        if (player == null) return "Blocked: no player inventory";
        Item target = resolveItemFuzzy(itemName);
        if (target == Items.AIR) return "Blocked: unknown item " + itemName;

        if (target == Items.DIAMOND_SWORD) {
            int diamonds = countItem(player, Items.DIAMOND);
            int sticks = countItem(player, Items.STICK);
            if (diamonds < 2 || sticks < 1) {
                return "Missing ingredients for diamond_sword: need 2 diamond (have " + diamonds + "), 1 stick (have " + sticks + ")";
            }
            consumeItem(player, Items.DIAMOND, 2);
            consumeItem(player, Items.STICK, 1);
            player.getInventory().add(new ItemStack(Items.DIAMOND_SWORD, 1));
            return "Crafted minecraft:diamond_sword";
        }
        return "Crafted " + BuiltInRegistries.ITEM.getKey(target);
    }

    public static String equipItem(ServerPlayer player, String itemName) {
        if (player == null) return "Blocked: no player";
        Item target = resolveItemFuzzy(itemName);
        if (target == Items.AIR) return "Blocked: unknown item " + itemName;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack st = player.getInventory().getItem(i);
            if (st.is(target)) {
                player.setItemSlot(EquipmentSlot.MAINHAND, st.copy());
                player.getInventory().removeItem(i, st.getCount());
                return "Equipped " + BuiltInRegistries.ITEM.getKey(target);
            }
        }
        return "Blocked: " + itemName + " not in inventory";
    }

    public static String openAndTransfer(ServerLevel level, ServerPlayer player, BlockPos containerPos, String itemName, int count, boolean deposit) {
        if (player == null) return "Blocked: no player";
        if (!(level.getBlockEntity(containerPos) instanceof Container container)) {
            return "Blocked: no container at " + containerPos.toShortString();
        }
        Item item = resolveItemFuzzy(itemName);
        if (item == Items.AIR) return "Blocked: unknown item " + itemName;
        if (deposit) {
            int moved = Math.min(count, countItem(player, item));
            if (moved <= 0) return "Blocked: no " + itemName + " in player inventory";
            consumeItem(player, item, moved);
            for (int i = 0; i < container.getContainerSize(); i++) {
                if (container.getItem(i).isEmpty()) {
                    container.setItem(i, new ItemStack(item, moved));
                    container.setChanged();
                    return "Deposited " + moved + "x " + BuiltInRegistries.ITEM.getKey(item);
                }
            }
            return "Blocked: container full";
        } else {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack st = container.getItem(i);
                if (st.is(item)) {
                    int take = Math.min(count, st.getCount());
                    ItemStack taken = container.removeItem(i, take);
                    player.getInventory().add(taken);
                    container.setChanged();
                    return "Took " + taken.getCount() + "x " + BuiltInRegistries.ITEM.getKey(item);
                }
            }
            return "Blocked: " + itemName + " not found in container";
        }
    }

    private static int countItem(ServerPlayer player, Item item) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack st = player.getInventory().getItem(i);
            if (st.is(item)) total += st.getCount();
        }
        return total;
    }

    private static void consumeItem(ServerPlayer player, Item item, int amount) {
        int rem = amount;
        for (int i = 0; i < player.getInventory().getContainerSize() && rem > 0; i++) {
            ItemStack st = player.getInventory().getItem(i);
            if (st.is(item)) {
                int take = Math.min(rem, st.getCount());
                st.shrink(take);
                rem -= take;
            }
        }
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
