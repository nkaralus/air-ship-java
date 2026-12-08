package com.nkaralus.airship.cora;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The thrown Holographic Ball. It passes through creatures, comes to rest where it hits a block ({@link #isLanded()}), and Bobby fetches it from there.
 * A ball nobody fetches turns back into an item after a minute.
 */
public class HoloBallEntity extends ThrowableItemProjectile {
    private static final int LIFETIME_TICKS = 1200;

    private boolean landed;
    private int age;

    public HoloBallEntity(EntityType<? extends HoloBallEntity> type, Level level) {
        super(type, level);
    }

    public HoloBallEntity(Level level, LivingEntity thrower) {
        super(CoraRegistry.HOLO_BALL_ENTITY.get(), thrower, level);
    }

    @Override
    protected Item getDefaultItem() {
        return CoraRegistry.HOLO_BALL.get();
    }

    public boolean isLanded() {
        return landed;
    }

    /** For tests: a ball already lying where it is. */
    public void rest() {
        landed = true;
        setDeltaMovement(Vec3.ZERO);
        setNoGravity(true);
    }

    @Override
    protected boolean canHitEntity(Entity entity) {
        return false;                                         // a hologram: it never hits creatures
    }

    @Override
    protected void onHitBlock(BlockHitResult hit) {
        super.onHitBlock(hit);
        Vec3 at = hit.getLocation().add(hit.getDirection().getStepX() * 0.15, hit.getDirection().getStepY() * 0.15, hit.getDirection().getStepZ() * 0.15);
        setPos(at);
        rest();
    }

    @Override
    public void tick() {
        if (landed) {
            baseTick();                                       // resting: no more flying
        } else {
            super.tick();
        }
        if (!level().isClientSide && ++age > LIFETIME_TICKS) {
            spawnAtLocation(new ItemStack(CoraRegistry.HOLO_BALL.get()));   // nobody fetched it: it is an item again
            discard();
        }
    }
}
