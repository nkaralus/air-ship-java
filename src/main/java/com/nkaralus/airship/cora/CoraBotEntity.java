package com.nkaralus.airship.cora;

import net.minecraft.nbt.CompoundTag;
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
import java.lang.ref.WeakReference;
import java.util.UUID;

/**
 * Cora's mobile form: a hovering spherical drone (white and brushed-steel shell, gold trim, amber dot-matrix visor) that orbits its owner's head.
 * She flies through blocks (noPhysics), never despawns and cannot be hurt; her mood comes from {@link CoraStateMachine} and is synced to the client
 * so the visor shows it. {@link CoraCompanions} spawns, docks and recalls her.
 */
public class CoraBotEntity extends Mob {
    private static final EntityDataAccessor<Integer> DATA_MOOD = SynchedEntityData.defineId(CoraBotEntity.class, EntityDataSerializers.INT);
    /** Beyond this distance from the owner she blinks back to them instead of flying. */
    public static final double TELEPORT_DISTANCE = 24.0;
    /** Orbit radius around the owner's head, and how far above the feet the orbit runs. */
    public static final double ORBIT_RADIUS = 1.4;
    public static final double ORBIT_HEIGHT = 2.1;

    private final CoraStateMachine state = new CoraStateMachine();
    @Nullable
    private UUID ownerId;
    /** The owner when they are not in the level's player list (GameTest mock players); the UUID is the saved truth. */
    private WeakReference<Player> ownerRef = new WeakReference<>(null);
    private float orbitPhase;
    /** A place she was sent to (MOVE_TO): she flies there, hovers for {@link #goalHoldTicks}, then goes back to circling her owner. */
    @Nullable
    private Vec3 goal;
    private int goalHoldTicks;
    /** Blocks per tick when flying to a goal. */
    public static final double GOAL_SPEED = 0.45;

    public CoraBotEntity(EntityType<? extends CoraBotEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        setNoGravity(true);
        setInvulnerable(true);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.FLYING_SPEED, 0.6)
                .add(Attributes.MOVEMENT_SPEED, 0.3);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_MOOD, CoraStateMachine.Mood.IDLE_SMILE.ordinal());
    }

    // ------------------------------------------------------------------------------------------------ owner

    public void setOwner(Player player) {
        this.ownerId = player.getUUID();
        this.ownerRef = new WeakReference<>(player);
    }

    /** Owner known only by UUID (offline, or not loaded yet): found again by {@link #getOwner()}. */
    public void setOwnerId(UUID owner) {
        this.ownerId = owner;
        this.ownerRef = new WeakReference<>(null);
    }

    @Nullable
    public UUID getOwnerId() {
        return ownerId;
    }

    @Nullable
    public Player getOwner() {
        if (ownerId == null) {
            return null;
        }
        Player cached = ownerRef.get();
        if (cached != null && !cached.isRemoved() && cached.level() == level()) {
            return cached;
        }
        Player live = level().getPlayerByUUID(ownerId);
        if (live != null) {
            ownerRef = new WeakReference<>(live);
        }
        return live;
    }

    // ------------------------------------------------------------------------------------------------ mood

    /** Sends her to a point (MOVE_TO): she flies there, hovers for {@code holdTicks}, then resumes following her owner. */
    public void flyTo(Vec3 target, int holdTicks) {
        this.goal = target;
        this.goalHoldTicks = Math.max(1, holdTicks);
    }

    public boolean isOnErrand() {
        return goal != null;
    }

    /** Where she was sent (null when she is not on an errand). */
    @javax.annotation.Nullable
    public Vec3 getGoal() {
        return goal;
    }

    /** Whether she has reached the place she was sent to (the errand's hover has begun). */
    public boolean hasArrived() {
        return goal != null && position().distanceToSqr(goal) < 2.25;      // within a block and a half: she hovers, she does not land on the dot
    }

    /** Drops an errand: she goes back to circling her owner (FOLLOW_PLAYER). */
    public void clearGoal() {
        goal = null;
        goalHoldTicks = 0;
    }

    public CoraStateMachine getState() {
        return state;
    }

    /** The mood the visor shows (synced; valid on the client). */
    public CoraStateMachine.Mood getMood() {
        CoraStateMachine.Mood[] all = CoraStateMachine.Mood.values();
        return all[Mth.clamp(entityData.get(DATA_MOOD), 0, all.length - 1)];
    }

    // ------------------------------------------------------------------------------------------------ flight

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
        if (goal != null) {
            Vec3 here = position();
            double dist = here.distanceTo(goal);
            if (dist > GOAL_SPEED) {
                Vec3 next = here.add(goal.subtract(here).scale(GOAL_SPEED / dist));
                setPos(next.x, next.y, next.z);
            } else {
                setPos(goal.x, goal.y, goal.z);
                if (--goalHoldTicks <= 0) {
                    goal = null;                                       // her errand is over: back to her owner
                }
            }
            return;
        }
        Player owner = getOwner();
        if (owner == null) {
            return;                                                    // owner offline or elsewhere: hover where she is
        }
        orbitPhase = (orbitPhase + 0.06f) % (float) (Math.PI * 2.0);
        Vec3 target = orbitTarget(owner.position(), orbitPhase, tickCount);
        Vec3 here = position();
        Vec3 next = here.distanceTo(target) > TELEPORT_DISTANCE ? target : here.add(target.subtract(here).scale(0.25));
        setPos(next.x, next.y, next.z);
        float yaw = (float) (Mth.atan2(owner.getZ() - next.z, owner.getX() - next.x) * (180.0 / Math.PI)) - 90.0f;  // the visor faces her owner
        setYRot(yaw);
        setYHeadRot(yaw);
        yBodyRot = yaw;
    }

    /** Where she should be: circling the owner's head with a gentle bob. */
    public static Vec3 orbitTarget(Vec3 ownerFeet, float phase, int tick) {
        double bob = Math.sin(tick * 0.12) * 0.15;
        return new Vec3(ownerFeet.x + Math.cos(phase) * ORBIT_RADIUS, ownerFeet.y + ORBIT_HEIGHT + bob, ownerFeet.z + Math.sin(phase) * ORBIT_RADIUS);
    }

    // ------------------------------------------------------------------------------------------------ a companion, not a mob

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
    public boolean causeFallDamage(float distance, float multiplier, DamageSource source) {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) {
            tag.putUUID("CoraOwner", ownerId);
        }
        tag.putInt("CoraMood", state.getMood().ordinal());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("CoraOwner")) {
            ownerId = tag.getUUID("CoraOwner");
        }
        CoraStateMachine.Mood[] all = CoraStateMachine.Mood.values();
        state.setMood(all[Mth.clamp(tag.getInt("CoraMood"), 0, all.length - 1)], 40);
    }
}
