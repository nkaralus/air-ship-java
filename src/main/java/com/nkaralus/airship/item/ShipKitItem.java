package com.nkaralus.airship.item;

import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class ShipKitItem extends Item {
    public enum ShipClass {
        FIGHTER(1, 3, 4),
        CORVETTE(2, 5, 6),
        FRIGATE(3, 8, 8);

        final int halfWidth;
        final int halfLength;
        final int balloonHeight;

        ShipClass(int halfWidth, int halfLength, int balloonHeight) {
            this.halfWidth = halfWidth;
            this.halfLength = halfLength;
            this.balloonHeight = balloonHeight;
        }

        public int halfWidth() {
            return halfWidth;
        }

        public int halfLength() {
            return halfLength;
        }

        public int balloonHeight() {
            return balloonHeight;
        }
    }

    private final ShipClass shipClass;

    public ShipKitItem(ShipClass shipClass, Properties properties) {
        super(properties);
        this.shipClass = shipClass;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide) {
            Vec3 look = player.getLookAngle();
            BlockPos center = player.blockPosition().offset(
                    (int) Math.round(look.x * (shipClass.halfLength + 4)),
                    1,
                    (int) Math.round(look.z * (shipClass.halfLength + 4))
            );
            buildShip(level, center);
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
            player.displayClientMessage(Component.translatable("message.airship.kit_deployed", shipClass.name()), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    private void buildShip(Level level, BlockPos center) {
        int hw = shipClass.halfWidth;
        int hl = shipClass.halfLength;
        int bh = shipClass.balloonHeight;

        for (int dx = -hw; dx <= hw; dx++) {
            for (int dz = -hl; dz <= hl; dz++) {
                level.setBlock(center.offset(dx, 0, dz), Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_ALL);
                if (Math.abs(dx) == hw || Math.abs(dz) == hl) {
                    level.setBlock(center.offset(dx, 1, dz), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }

        // Helm at the bridge
        level.setBlock(center.offset(0, 1, 0), ModBlocks.HELM.get().defaultBlockState(), Block.UPDATE_ALL);

        // Steam thrusters at the stern
        level.setBlock(center.offset(0, 1, hl), ModBlocks.STEAM_THRUSTER.get().defaultBlockState(), Block.UPDATE_ALL);
        if (hw >= 2) {
            level.setBlock(center.offset(-1, 1, hl), ModBlocks.STEAM_THRUSTER.get().defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(center.offset(1, 1, hl), ModBlocks.STEAM_THRUSTER.get().defaultBlockState(), Block.UPDATE_ALL);
        }

        // Broadside cannons
        level.setBlock(center.offset(-hw, 1, 0), ModBlocks.CANNON.get().defaultBlockState().setValue(CannonBlock.FACING, Direction.WEST), Block.UPDATE_ALL);
        level.setBlock(center.offset(hw, 1, 0), ModBlocks.CANNON.get().defaultBlockState().setValue(CannonBlock.FACING, Direction.EAST), Block.UPDATE_ALL);

        // Balloon envelope above
        for (int dx = -hw; dx <= hw; dx++) {
            for (int dz = -hl + 1; dz <= hl - 1; dz++) {
                level.setBlock(center.offset(dx, bh, dz), ModBlocks.BALLOON_BLOCK.get().defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        for (int dy = 1; dy < bh; dy++) {
            level.setBlock(center.offset(-hw, dy, -hl + 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(center.offset(hw, dy, -hl + 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(center.offset(-hw, dy, hl - 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(center.offset(hw, dy, hl - 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
        }
    }
}
