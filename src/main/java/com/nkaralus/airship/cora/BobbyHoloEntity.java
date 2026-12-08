package com.nkaralus.airship.cora;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.UUID;

/**
 * Bobby, the little Papillon Cora carries in her core. Two forms: a small translucent cyan-gold hologram that trots up for attention, curls up on a
 * crouching player's lap and fetches the Holographic Ball; and, the instant the player is attacked, a larger armoured Guardian Robot Wolf that hunts the
 * attacker down and shifts back once every threat is gone. His behaviour lives here; {@link BobbyManager} deploys him from the Holo Dog Bed.
 */
public class BobbyHoloEntity extends PathfinderMob {
    public enum Form {
        PAPILLON(0.55f),
        GUARDIAN_WOLF(1.35f);

        public final float scale;

        Form(float scale) {
            this.scale = scale;
        }
    }

    /** The Papillon form's distance from the player at which he jumps onto a crouching player's lap. */
    public static final double LAP_RANGE = 2.5;
    /** Threats this close to the player count; the wolf shifts back only when none are left. */
    public static final double THREAT_RANGE = 16.0;
    private static final int REVERT_DELAY_TICKS = 20;
    private static final int BITE_COOLDOWN_TICKS = 12;
    private static final int PLAYFUL_COOLDOWN_TICKS = 600;

    private static final EntityDataAccessor<Integer> DATA_FORM = SynchedEntityData.defineId(BobbyHoloEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_LAP = SynchedEntityData.defineId(BobbyHoloEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_CARRY = SynchedEntityData.defineId(BobbyHoloEntity.class, EntityDataSerializers.BOOLEAN);

    @Nullable
    private ServerPlayer owner;
    @Nullable
    private UUID ownerId;
    @Nullable
    private LivingEntity guardTarget;
    private int ownerMissing;
    private int calmTicks;
    private int biteCooldown;
    private int playfulCooldown = 200;

    public BobbyHoloEntity(EntityType<? extends BobbyHoloEntity> type, Level level) {
        super(type, level);
        setInvulnerable(true);
        setPersistenceRequired();
        refreshDimensions();                                     // the Papillon's small box, not the entity type's default
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.38)
                .add(Attributes.ATTACK_DAMAGE, 6.0)
                .add(Attributes.FOLLOW_RANGE, 32.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_FORM, Form.PAPILLON.ordinal());
        builder.define(DATA_LAP, false);
        builder.define(DATA_CARRY, false);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_FORM.equals(key)) {
            refreshDimensions();
        }
    }

    @Override
    protected EntityDimensions getDefaultDimensions(Pose pose) {
        return EntityDimensions.scalable(0.6f, 0.8f).scale(getForm().scale);
    }

    /** Bobby is a projection: he is never saved with the world; the Holo Dog Bed deploys him again. */
    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
    }

    // ------------------------------------------------------------------------------------------------ state

    public Form getForm() {
        int i = entityData.get(DATA_FORM);
        return Form.values()[Math.max(0, Math.min(Form.values().length - 1, i))];
    }

    public boolean isLapping() {
        return entityData.get(DATA_LAP);
    }

    public boolean isCarryingBall() {
        return entityData.get(DATA_CARRY);
    }

    @Nullable
    public LivingEntity getGuardTarget() {
        return guardTarget;
    }

    public void bind(ServerPlayer player) {
        owner = player;
        ownerId = player.getUUID();
    }

    @Nullable
    public ServerPlayer owner() {
        if (owner == null && ownerId != null && level().getServer() != null) {
            owner = level().getServer().getPlayerList().getPlayer(ownerId);
        }
        return owner;
    }

    public void setForm(Form form) {
        if (getForm() == form) {
            return;
        }
        entityData.set(DATA_FORM, form.ordinal());
        refreshDimensions();
        if (level() instanceof ServerLevel server) {
            server.sendParticles(ParticleTypes.ELECTRIC_SPARK, getX(), getY() + 0.4, getZ(), 30, 0.4, 0.4, 0.4, 0.2);
            server.sendParticles(new DustParticleOptions(new Vector3f(form == Form.GUARDIAN_WOLF ? 0.4f : 0.3f, form == Form.GUARDIAN_WOLF ? 0.3f : 0.95f, 1.0f), 1.4f),
                    getX(), getY() + 0.5, getZ(), 24, 0.5, 0.4, 0.5, 0.0);
            server.playSound(null, getX(), getY(), getZ(), form == Form.GUARDIAN_WOLF ? SoundEvents.BEACON_ACTIVATE : SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.NEUTRAL, 1.0f, form == Form.GUARDIAN_WOLF ? 1.5f : 1.2f);
        }
    }

    private void setLap(boolean on) {
        entityData.set(DATA_LAP, on);
        setNoGravity(on);
        if (!on) {
            setDeltaMovement(Vec3.ZERO);
        }
    }

    // ------------------------------------------------------------------------------------------------ guardian

    /** The player was attacked: shift into the Guardian Robot Wolf and hunt {@code attacker}. */
    public void engage(LivingEntity attacker) {
        guardTarget = attacker;
        calmTicks = 0;
        setLap(false);
        if (isCarryingBall()) {
            entityData.set(DATA_CARRY, false);
        }
        setForm(Form.GUARDIAN_WOLF);
    }

    @Nullable
    private LivingEntity nextThreat(ServerPlayer player) {
        return level().getEntitiesOfClass(net.minecraft.world.entity.monster.Monster.class, player.getBoundingBox().inflate(THREAT_RANGE),
                        m -> m.isAlive() && m.getTarget() == player)
                .stream().min(Comparator.comparingDouble(m -> m.distanceToSqr(player))).orElse(null);
    }

    // ------------------------------------------------------------------------------------------------ sentry ("Cora, defend this area")

    @Nullable
    private BlockPos sentryPost;
    private double sentryRadius = 16.0;

    /** Area Guard Mode: Bobby becomes the Guardian Robot Wolf, sits at {@code post} and attacks every hostile that comes within {@code radius} of it. */
    public void startSentry(BlockPos post, double radius) {
        sentryPost = post.immutable();
        sentryRadius = Math.max(4.0, Math.min(48.0, radius));
        guardTarget = null;
        calmTicks = 0;
        setLap(false);
        if (isCarryingBall()) {
            entityData.set(DATA_CARRY, false);
        }
        setForm(Form.GUARDIAN_WOLF);
    }

    public void stopSentry() {
        sentryPost = null;
        guardTarget = null;
    }

    public boolean isSentry() {
        return sentryPost != null;
    }

    @Nullable
    public BlockPos sentryPost() {
        return sentryPost;
    }

    @Nullable
    private LivingEntity nextAreaThreat() {
        net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(sentryPost).inflate(sentryRadius);
        return level().getEntitiesOfClass(net.minecraft.world.entity.monster.Monster.class, area, m -> m.isAlive() && !m.isRemoved())
                .stream().min(Comparator.comparingDouble(m -> m.distanceToSqr(this))).orElse(null);
    }

    private void sentryTick() {
        LivingEntity target = guardTarget;
        if (target != null && (!target.isAlive() || target.isRemoved() || target.distanceToSqr(sentryPost.getX() + 0.5, sentryPost.getY(), sentryPost.getZ() + 0.5) > (sentryRadius + 8.0) * (sentryRadius + 8.0))) {
            target = guardTarget = null;
        }
        if (target == null) {
            target = guardTarget = nextAreaThreat();
        }
        if (biteCooldown > 0) {
            biteCooldown--;
        }
        if (target != null) {
            getLookControl().setLookAt(target);
            getNavigation().moveTo(target, 1.5);
            if (biteCooldown <= 0 && distanceToSqr(target) < 2.6 * 2.6) {
                bite(target);
            }
        } else if (distanceToSqr(sentryPost.getX() + 0.5, sentryPost.getY(), sentryPost.getZ() + 0.5) > 4.0) {
            getNavigation().moveTo(sentryPost.getX() + 0.5, sentryPost.getY(), sentryPost.getZ() + 0.5, 1.2);   // back to the post, then sit
        } else {
            getNavigation().stop();
        }
    }

    private void guardianTick(ServerPlayer player) {
        if (sentryPost != null) {
            sentryTick();
            return;
        }
        LivingEntity target = guardTarget;
        if (target != null && (!target.isAlive() || target.isRemoved() || target.distanceToSqr(player) > 24.0 * 24.0)) {
            target = guardTarget = null;
        }
        if (target == null) {
            target = guardTarget = nextThreat(player);
        }
        if (biteCooldown > 0) {
            biteCooldown--;
        }
        if (target != null) {
            calmTicks = 0;
            getLookControl().setLookAt(target);
            getNavigation().moveTo(target, 1.5);
            if (biteCooldown <= 0 && distanceToSqr(target) < 2.6 * 2.6) {
                bite(target);
            }
            return;
        }
        if (distanceToSqr(player) > 9.0) {
            getNavigation().moveTo(player, 1.2);                 // threats gone: back to the player's side
        } else {
            getNavigation().stop();
        }
        if (++calmTicks >= REVERT_DELAY_TICKS) {
            setForm(Form.PAPILLON);
            if (level() instanceof ServerLevel server) {
                BobbyManager.say(player, "calm", server.random);
            }
        }
    }

    private void bite(LivingEntity target) {
        biteCooldown = BITE_COOLDOWN_TICKS;
        target.hurt(damageSources().mobAttack(this), (float) getAttributeValue(Attributes.ATTACK_DAMAGE));
        target.knockback(1.6, getX() - target.getX(), getZ() - target.getZ());      // the shockwave bite
        if (level() instanceof ServerLevel server) {
            server.sendParticles(ParticleTypes.ELECTRIC_SPARK, target.getX(), target.getY() + 0.8, target.getZ(), 12, 0.3, 0.3, 0.3, 0.15);
            server.playSound(null, getX(), getY(), getZ(), SoundEvents.IRON_GOLEM_ATTACK, SoundSource.NEUTRAL, 0.8f, 1.6f);
        }
    }

    // ------------------------------------------------------------------------------------------------ papillon

    private static boolean seated(ServerPlayer player) {
        return player.isShiftKeyDown() || player.isCrouching() || player.getVehicle() != null;
    }

    @Nullable
    private HoloBallEntity nearestBall(ServerPlayer player) {
        return level().getEntitiesOfClass(HoloBallEntity.class, player.getBoundingBox().inflate(24.0), b -> b.isAlive())
                .stream().min(Comparator.comparingDouble(b -> b.distanceToSqr(this))).orElse(null);
    }

    private void papillonTick(ServerPlayer player) {
        double distance = distanceTo(player);
        if (isLapping()) {
            if (!seated(player) || distance > 4.0) {
                setLap(false);                                   // the player stood up: hop down
            } else {
                setPos(player.getX(), player.getY() + 0.3, player.getZ());
                setDeltaMovement(Vec3.ZERO);
                getNavigation().stop();
                if (tickCount % 20 == 0 && level() instanceof ServerLevel server) {
                    server.sendParticles(ParticleTypes.HEART, getX(), getY() + 0.6, getZ(), 1, 0.2, 0.1, 0.2, 0.0);
                    server.sendParticles(new DustParticleOptions(new Vector3f(0.3f, 0.95f, 1.0f), 1.0f), getX(), getY() + 0.4, getZ(), 6, 0.25, 0.15, 0.25, 0.0);
                }
                return;
            }
        } else if (seated(player) && distance <= LAP_RANGE && !isCarryingBall()) {
            setLap(true);
            if (level() instanceof ServerLevel server) {
                server.sendParticles(ParticleTypes.HEART, getX(), getY() + 0.6, getZ(), 4, 0.25, 0.2, 0.25, 0.0);
            }
            return;
        }

        if (isCarryingBall()) {                                  // bring it back
            getNavigation().moveTo(player, 1.3);
            getLookControl().setLookAt(player);
            if (distance < 1.8) {
                dropBall(player);
            }
            return;
        }

        HoloBallEntity ball = nearestBall(player);
        if (ball != null) {                                      // chase it down
            getNavigation().moveTo(ball, 1.6);
            getLookControl().setLookAt(ball);
            if (ball.isLanded() && distanceToSqr(ball) < 1.5 * 1.5) {
                ball.discard();
                entityData.set(DATA_CARRY, true);
                playSound(SoundEvents.ITEM_PICKUP, 0.6f, 1.6f);
            }
            return;
        }

        boolean idle = BobbyManager.idleTicks(player.getUUID()) >= BobbyManager.IDLE_TICKS;
        if (idle && distance > 1.8) {
            getNavigation().moveTo(player, 1.2);                 // trots up for attention
        } else if (idle) {
            getNavigation().stop();
            getLookControl().setLookAt(player);
        } else if (distance > 6.0) {
            getNavigation().moveTo(player, 1.1);                 // keeps near while the player moves about
        }
        if (playfulCooldown > 0) {
            playfulCooldown--;
        } else if (idle && distance < 4.0) {
            playfulDrop();
        }
    }

    /** Drops his Holographic Ball at the player's feet and asks to play. */
    public boolean playfulDrop() {
        ServerPlayer player = owner();
        if (player == null || !(level() instanceof ServerLevel server)) {
            return false;
        }
        playfulCooldown = PLAYFUL_COOLDOWN_TICKS;
        spawnBall(server, player);
        BobbyManager.say(player, "play_fetch", server.random);
        return true;
    }

    private void dropBall(ServerPlayer player) {
        entityData.set(DATA_CARRY, false);
        playfulCooldown = PLAYFUL_COOLDOWN_TICKS;
        if (level() instanceof ServerLevel server) {
            spawnBall(server, player);
        }
    }

    private void spawnBall(ServerLevel server, ServerPlayer player) {
        ItemEntity item = new ItemEntity(server, player.getX(), player.getY() + 0.2, player.getZ(), new ItemStack(CoraRegistry.HOLO_BALL.get()));
        item.setPickUpDelay(20);
        item.setDeltaMovement(0.0, 0.1, 0.0);
        server.addFreshEntity(item);
        server.sendParticles(new DustParticleOptions(new Vector3f(0.3f, 0.95f, 1.0f), 1.0f), item.getX(), item.getY() + 0.2, item.getZ(), 8, 0.2, 0.2, 0.2, 0.0);
    }

    // ------------------------------------------------------------------------------------------------ tick

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            if (tickCount % 3 == 0) {
                boolean wolf = getForm() == Form.GUARDIAN_WOLF;
                level().addParticle(new DustParticleOptions(new Vector3f(wolf ? 0.35f : 0.3f, wolf ? 0.85f : 0.95f, 1.0f), 0.8f),
                        getX() + (random.nextDouble() - 0.5) * 0.5, getY() + random.nextDouble() * getBbHeight(), getZ() + (random.nextDouble() - 0.5) * 0.5, 0.0, 0.02, 0.0);
            }
            return;
        }
        ServerPlayer player = owner();
        if (player == null || player.level() != level()) {
            if (++ownerMissing > 600) {
                discard();                                       // nobody to be with
            }
            return;
        }
        ownerMissing = 0;
        if (getForm() == Form.GUARDIAN_WOLF) {
            guardianTick(player);
        } else {
            papillonTick(player);
        }
    }

    /** Where the Holo Dog Bed puts him: on top of the pad. */
    public void placeOn(BlockPos bed) {
        moveTo(bed.getX() + 0.5, bed.getY() + 5.0 / 16.0, bed.getZ() + 0.5, getYRot(), 0.0f);
    }
}
