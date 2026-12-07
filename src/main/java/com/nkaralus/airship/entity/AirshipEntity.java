package com.nkaralus.airship.entity;

import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import com.nkaralus.airship.ship.ShipTuning;
import com.nkaralus.airship.telemetry.ForgeTelemetryBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single rigid-grid airship entity storing a block palette and local (dx, dy, dz) voxel grid.
 * Supports responsive flight controls, walkable deck collision, passenger carrying,
 * ship-mounted cannon firing, and 90-degree snapped docking.
 */
public class AirshipEntity extends Entity {
    private static final EntityDataAccessor<CompoundTag> DATA_SHIP_GRID =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> DATA_PITCH =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROLL =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);

    public record VoxelEntry(int dx, int dy, int dz, BlockState state) {}

    /** Server-side ships currently in a level; read by the Cora telemetry bridge. */
    private static final Set<AirshipEntity> ACTIVE_SHIPS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public static Collection<AirshipEntity> activeShips() {
        return List.copyOf(ACTIVE_SHIPS);
    }

    private List<VoxelEntry> cachedVoxels = List.of();
    private CompoundTag lastParsedTag = new CompoundTag();
    private int balloonCount;
    private int thrusterCount;
    private ShipTuning.Tier tier = ShipTuning.Tier.FIGHTER;
    private long lastFireTick = Long.MIN_VALUE / 4;

    public AirshipEntity(EntityType<? extends AirshipEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = true;
    }

    public static AirshipEntity assembleFromWorld(Level level, BlockPos origin, ShipAssemblyCore.AssemblyResult result) {
        AirshipEntity ship = new AirshipEntity(ModEntities.AIRSHIP.get(), level);
        ship.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        ship.balloonCount = result.balloonBlocks();
        ship.thrusterCount = result.thrusterBlocks();

        Map<BlockState, Integer> paletteMap = new LinkedHashMap<>();
        ListTag paletteTag = new ListTag();
        List<Integer> packedVoxels = new ArrayList<>(result.blocks().size() * 4);

        for (ShipAssemblyCore.CapturedBlock block : result.blocks()) {
            int paletteIdx = paletteMap.computeIfAbsent(block.state(), key -> {
                paletteTag.add(NbtUtils.writeBlockState(key));      // {Name, Properties}
                return paletteTag.size() - 1;
            });
            packedVoxels.add(block.dx());
            packedVoxels.add(block.dy());
            packedVoxels.add(block.dz());
            packedVoxels.add(paletteIdx);

            level.setBlock(origin.offset(block.dx(), block.dy(), block.dz()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }

        CompoundTag gridTag = new CompoundTag();
        gridTag.put("Palette", paletteTag);
        gridTag.putIntArray("Voxels", packedVoxels.stream().mapToInt(Integer::intValue).toArray());
        gridTag.putInt("Balloons", result.balloonBlocks());
        gridTag.putInt("Thrusters", result.thrusterBlocks());
        ship.entityData.set(DATA_SHIP_GRID, gridTag);
        level.addFreshEntity(ship);
        return ship;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_SHIP_GRID, new CompoundTag());
        builder.define(DATA_PITCH, 0.0f);
        builder.define(DATA_ROLL, 0.0f);
    }

    @Override
    public void onAddedToLevel() {
        super.onAddedToLevel();
        if (!level().isClientSide) {
            ACTIVE_SHIPS.add(this);
        }
    }

    @Override
    public void onRemovedFromLevel() {
        ACTIVE_SHIPS.remove(this);
        super.onRemovedFromLevel();
    }

    @Override
    public void tick() {
        try {
            tickShip();
        } catch (RuntimeException e) {
            ForgeTelemetryBridge.report(e);   // the bridge records the summary; the crash itself is unchanged
            throw e;
        }
    }

    private void tickShip() {
        super.tick();
        Vec3 prevPos = position();
        float prevYaw = getYRot();

        if (!level().isClientSide) {
            Entity controller = getControllingPassenger();
            Vec3 delta = getDeltaMovement();
            double vx = delta.x * ShipTuning.DRAG;
            double vy = delta.y * 0.90;
            double vz = delta.z * ShipTuning.DRAG;

            if (controller instanceof Player pilot) {
                float turn = -pilot.xxa * ShipTuning.TURN_DEGREES_PER_TICK;   // left input (xxa > 0) turns left = yaw decreases
                setYRot(getYRot() + turn);

                double yawRad = Math.toRadians(getYRot());
                // The bow is hull-local -Z and the hull is rotated by (cos, sin) of the yaw (see carryStandingPassengers / the renderer), so forward is
                // R(yaw) * (0, 0, -1) = (sin yaw, -cos yaw): yaw 0 flies north (-Z) with the stern thrusters (+Z) behind, yaw 90 flies east (+X).
                double forwardX = Math.sin(yawRad);
                double forwardZ = -Math.cos(yawRad);
                double thrust = ShipTuning.thrust(getTier(), thrusterCount) * pilot.zza;
                vx += forwardX * thrust;
                vz += forwardZ * thrust;

                if (pilot.isShiftKeyDown()) {
                    vy -= 0.05;
                } else if (pilot.getDeltaMovement().y > 0.05) {
                    vy += 0.05;
                }

                if (tickCount % 5 == 0) {
                    int hdg = Math.floorMod(Math.round(getYRot()), 360);
                    double speed = Math.sqrt(vx * vx + vz * vz) * 20.0;
                    String shipClass = getTier().label();
                    pilot.displayClientMessage(
                            Component.literal(String.format("%s | HDG %03d° | ALT %d | %.1f m/s", shipClass, hdg, (int) getY(), speed)),
                            true
                    );
                }
            } else {
                double lift = Math.min(0.02, balloonCount * 0.002);
                vy += -0.02 + lift;
            }

            setDeltaMovement(vx, vy, vz);
            move(MoverType.SELF, getDeltaMovement());
            carryStandingPassengers(position().subtract(prevPos), getYRot() - prevYaw);
        }
    }

    private void carryStandingPassengers(Vec3 moveDelta, float yawDelta) {
        AABB searchBox = getBoundingBox().inflate(4.0, 2.0, 4.0);
        List<Entity> nearby = level().getEntities(this, searchBox, e -> e instanceof LivingEntity && !e.isPassenger());
        if (nearby.isEmpty()) {
            return;
        }
        double yawRad = Math.toRadians(getYRot());
        double cos = Math.cos(-yawRad);
        double sin = Math.sin(-yawRad);

        for (Entity entity : nearby) {
            double rx = entity.getX() - getX();
            double rz = entity.getZ() - getZ();
            double localX = rx * cos - rz * sin;
            double localZ = rx * sin + rz * cos;
            double localY = entity.getY() - getY();

            for (VoxelEntry voxel : getVoxels()) {
                if (Math.abs(localX - voxel.dx()) <= 0.65 && Math.abs(localZ - voxel.dz()) <= 0.65) {
                    double topY = voxel.dy() + 1.0;
                    if (localY >= topY - 0.5 && localY <= topY + 0.35 && entity.getDeltaMovement().y <= 0.05) {
                        entity.setPos(entity.getX() + moveDelta.x, getY() + topY, entity.getZ() + moveDelta.z);
                        entity.setYRot(entity.getYRot() + yawDelta);
                        Vec3 motion = entity.getDeltaMovement();
                        if (motion.y < 0.0) {
                            entity.setDeltaMovement(motion.x, 0.0, motion.z);   // standing on the deck: gravity must not build up and drop them through it
                        }
                        entity.setOnGround(true);
                        entity.resetFallDistance();
                        break;
                    }
                }
            }
        }
    }

    /** Elevation (degrees) the pilot's aim can add to a broadside: a little depression, a lot of lift for lobbing at targets above the deck. */
    public static final float MIN_ELEVATION_DEGREES = -10.0f;
    public static final float MAX_ELEVATION_DEGREES = 30.0f;

    /**
     * Fires every mounted cannon broadside and returns how many fired. Each ball leaves along that cannon's outward {@link CannonBlock#FACING} (port or
     * starboard of the hull, turned with the ship's current yaw), raised or lowered by the pilot's vertical aim. The pilot's heading does not matter,
     * only their pitch. No seat or cooldown check: see {@link #fireCannonsFrom}.
     */
    public int fireCannons(Player gunner) {
        if (level().isClientSide) {
            return 0;
        }
        int fired = 0;
        double yawRad = Math.toRadians(getYRot());
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        double elevation = Math.toRadians(Mth.clamp(-gunner.getXRot(), MIN_ELEVATION_DEGREES, MAX_ELEVATION_DEGREES));   // looking up = negative pitch
        double flat = Math.cos(elevation);
        double lift = Math.sin(elevation);

        for (VoxelEntry voxel : getVoxels()) {
            if (voxel.state().is(ModBlocks.CANNON.get())) {
                Direction side = voxel.state().hasProperty(CannonBlock.FACING) ? voxel.state().getValue(CannonBlock.FACING) : Direction.NORTH;
                // hull-local outward direction -> world, with the same yaw transform as the voxels themselves
                double hx = side.getStepX() * cos - side.getStepZ() * sin;
                double hz = side.getStepX() * sin + side.getStepZ() * cos;
                double wx = getX() + voxel.dx() * cos - voxel.dz() * sin + hx * 1.2;
                double wy = getY() + voxel.dy() + 0.5;
                double wz = getZ() + voxel.dx() * sin + voxel.dz() * cos + hz * 1.2;
                CannonballEntity ball = new CannonballEntity(level(), wx, wy, wz, this);
                ball.shoot(hx * flat, lift, hz * flat, 2.4f, 0.5f);
                level().addFreshEntity(ball);
                fired++;
                blast(wx, wy, wz);
            }
        }
        return fired;
    }

    /** Muzzle blast: a thump and smoke + flame. Purely cosmetic, it never damages anything. */
    private void blast(double x, double y, double z) {
        level().playSound(null, x, y, z, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.NEUTRAL, 1.2f, 0.7f + random.nextFloat() * 0.2f);
        if (level() instanceof ServerLevel server) {
            server.sendParticles(ParticleTypes.LARGE_SMOKE, x, y, z, 8, 0.15, 0.15, 0.15, 0.02);
            server.sendParticles(ParticleTypes.FLAME, x, y, z, 5, 0.1, 0.1, 0.1, 0.03);
        }
    }

    /**
     * The in-game firing path (right-click on the ship, the fire key, left-click while seated). Only a player seated on THIS ship may fire, and a salvo
     * is only allowed every {@link ShipTuning#CANNON_COOLDOWN_TICKS} ticks. Returns true when a salvo went out.
     */
    public boolean fireCannonsFrom(Player gunner) {
        if (level().isClientSide || gunner.getVehicle() != this) {
            return false;
        }
        long now = level().getGameTime();
        if (now - lastFireTick < ShipTuning.CANNON_COOLDOWN_TICKS) {
            gunner.displayClientMessage(Component.translatable("message.airship.cannons_reloading"), true);
            return false;
        }
        if (fireCannons(gunner) == 0) {
            return false;
        }
        lastFireTick = now;
        return true;
    }

    public void dockToWorld() {
        if (level().isClientSide) {
            return;
        }
        int quarterTurns = Math.floorMod(Math.round(getYRot() / 90.0f), 4);
        setYRot(quarterTurns * 90.0f);                                              // docking snaps the heading to the nearest quarter turn
        BlockPos origin = blockPosition();
        for (VoxelEntry voxel : getVoxels()) {
            int rx = voxel.dx();
            int rz = voxel.dz();
            for (int t = 0; t < quarterTurns; t++) {
                int tmp = rx;
                rx = -rz;
                rz = tmp;
            }
            level().setBlock(origin.offset(rx, voxel.dy(), rz), voxel.state().rotate(Rotation.values()[quarterTurns]), Block.UPDATE_ALL);
        }
        ejectPassengers();
        discard();
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!level().isClientSide) {
            if (player.isShiftKeyDown()) {
                dockToWorld();
            } else if (player.getVehicle() == this) {
                fireCannonsFrom(player);
            } else if (!player.isPassenger()) {
                player.startRiding(this);
            }
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    @Nullable
    @Override
    public LivingEntity getControllingPassenger() {
        return getFirstPassenger() instanceof LivingEntity living ? living : null;
    }

    @Override
    public boolean canBeCollidedWith() {
        return true;
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    protected AABB makeBoundingBox() {
        return new AABB(getX() - 1.5, getY(), getZ() - 1.5, getX() + 1.5, getY() + 2.0, getZ() + 1.5);
    }

    public List<VoxelEntry> getVoxels() {
        CompoundTag tag = entityData.get(DATA_SHIP_GRID);
        if (tag != lastParsedTag) {
            lastParsedTag = tag;
            cachedVoxels = parseVoxels(tag);
            int minZ = Integer.MAX_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (VoxelEntry voxel : cachedVoxels) {
                minZ = Math.min(minZ, voxel.dz());
                maxZ = Math.max(maxZ, voxel.dz());
            }
            tier = ShipTuning.tierForHullLength(cachedVoxels.isEmpty() ? 0 : maxZ - minZ + 1);
        }
        return cachedVoxels;
    }

    /** The ship class (Fighter / Corvette / Frigate), which sets its top speed; follows the captured hull's length. */
    public ShipTuning.Tier getTier() {
        getVoxels();
        return tier;
    }

    public float getShipPitch() {
        return entityData.get(DATA_PITCH);
    }

    public float getShipRoll() {
        return entityData.get(DATA_ROLL);
    }

    private static List<VoxelEntry> parseVoxels(CompoundTag tag) {
        if (!tag.contains("Palette", Tag.TAG_LIST) || !tag.contains("Voxels", Tag.TAG_INT_ARRAY)) {
            return List.of();
        }
        ListTag paletteTag = tag.getList("Palette", Tag.TAG_COMPOUND);
        List<BlockState> palette = new ArrayList<>(paletteTag.size());
        for (int i = 0; i < paletteTag.size(); i++) {
            CompoundTag entry = paletteTag.getCompound(i);
            if (entry.contains("Name", Tag.TAG_STRING)) {
                palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), entry));
            } else {                                                  // grids saved before block states were kept: just the block id
                ResourceLocation id = ResourceLocation.tryParse(entry.getString("id"));
                Block block = id != null ? BuiltInRegistries.BLOCK.get(id) : Blocks.OAK_PLANKS;
                palette.add(block.defaultBlockState());
            }
        }
        int[] raw = tag.getIntArray("Voxels");
        List<VoxelEntry> result = new ArrayList<>(raw.length / 4);
        for (int i = 0; i + 3 < raw.length; i += 4) {
            int idx = raw[i + 3];
            BlockState state = (idx >= 0 && idx < palette.size()) ? palette.get(idx) : Blocks.OAK_PLANKS.defaultBlockState();
            result.add(new VoxelEntry(raw[i], raw[i + 1], raw[i + 2], state));
        }
        return result;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("ShipGrid", Tag.TAG_COMPOUND)) {
            CompoundTag grid = tag.getCompound("ShipGrid");
            entityData.set(DATA_SHIP_GRID, grid);
            balloonCount = grid.getInt("Balloons");
            thrusterCount = grid.getInt("Thrusters");
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("ShipGrid", entityData.get(DATA_SHIP_GRID));
    }
}
