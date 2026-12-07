package com.nkaralus.airship.block;

import com.nkaralus.airship.entity.CannonballEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public class CannonBlock extends Block {
    public CannonBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (!level.isClientSide) {
            Vec3 dir = player.getLookAngle();
            CannonballEntity ball = new CannonballEntity(level, pos.getX() + 0.5 + dir.x, pos.getY() + 0.5 + dir.y, pos.getZ() + 0.5 + dir.z, player);
            ball.shoot(dir.x, dir.y, dir.z, 2.2f, 0.5f);
            level.addFreshEntity(ball);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
