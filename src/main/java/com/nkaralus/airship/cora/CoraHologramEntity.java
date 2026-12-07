package com.nkaralus.airship.cora;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Cora's docked form: a translucent cyan / amber human-form hologram standing on a {@link ForgeHoloEmitterBlock}, turning to face the nearest player.
 * She is projected light: no collision, no gravity, no damage. If the emitter is broken she folds back into the drone.
 */
public class CoraHologramEntity extends Mob {
    private static final EntityDataAccessor<Integer> DATA_MOOD = SynchedEntityData.defineId(CoraHologramEntity.class, EntityDataSerializers.INT);

    private final CoraStateMachine state = new CoraStateMachine();
    @Nullable
    private UUID ownerId;
    @Nullable
    private BlockPos emitterPos;

    public CoraHologramEntity(EntityType<? extends CoraHologramEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        setNoGravity(true);
        setInvulnerable(true);
        setPersistenceRequired();
        state.onEvent("cora_dock");
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_MOOD, CoraStateMachine.Mood.FOCUSED_SCAN.ordinal());
    }

    /** Ties the hologram to its emitter (and owner) and stands it on the disc. */
    public void bind(BlockPos emitter, @Nullable UUID owner) {
        this.emitterPos = emitter.immutable();
        this.ownerId = owner;
        Vec3 stand = standingSpot(emitter);
        moveTo(stand.x, stand.y, stand.z, getYRot(), 0.0f);
    }

    /** Centre of the emitter disc's top (the disc is 3 px tall). */
    public static Vec3 standingSpot(BlockPos emitter) {
        return new Vec3(emitter.getX() + 0.5, emitter.getY() + 3.0 / 16.0, emitter.getZ() + 0.5);
    }

    @Nullable
    public BlockPos getEmitterPos() {
        return emitterPos;
    }

    @Nullable
    public UUID getOwnerId() {
        return ownerId;
    }

    public CoraStateMachine getState() {
        return state;
    }

    public CoraStateMachine.Mood getMood() {
        CoraStateMachine.Mood[] all = CoraStateMachine.Mood.values();
        return all[Mth.clamp(entityData.get(DATA_MOOD), 0, all.length - 1)];
    }

    @Override
    public void tick() {
        super.tick();
        setDeltaMovement(Vec3.ZERO);
        if (level().isClientSide) {
            return;
        }
        state.tick();
        if (entityData.get(DATA_MOOD) != state.getMood().ordinal()) {
            entityData.set(DATA_MOOD, state.getMood().ordinal());
        }
        if (emitterPos == null || !level().getBlockState(emitterPos).is(CoraRegistry.HOLO_EMITTER.get())) {
            CoraCompanions.collapseToDrone(this);                     // the projector is gone: she becomes the drone again
            return;
        }
        Vec3 stand = standingSpot(emitterPos);
        if (position().distanceToSqr(stand) > 1.0e-4) {
            setPos(stand.x, stand.y, stand.z);
        }
        Player viewer = level().getNearestPlayer(this, 12.0);
        if (viewer != null) {
            float yaw = (float) (Mth.atan2(viewer.getZ() - getZ(), viewer.getX() - getX()) * (180.0 / Math.PI)) - 90.0f;
            setYRot(yaw);
            setYHeadRot(yaw);
            yBodyRot = yaw;
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY);
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) {
            tag.putUUID("CoraOwner", ownerId);
        }
        if (emitterPos != null) {
            tag.put("Emitter", NbtUtils.writeBlockPos(emitterPos));
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("CoraOwner")) {
            ownerId = tag.getUUID("CoraOwner");
        }
        emitterPos = NbtUtils.readBlockPos(tag, "Emitter").orElse(null);
    }
}
