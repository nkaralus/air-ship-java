package com.nkaralus.airship.entity;

import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import com.nkaralus.airship.telemetry.ForgeTelemetryBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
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

    public AirshipEntity(EntityType<? extends AirshipEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = true;
    }

    public static AirshipEntity assembleFromWorld(Level level, BlockPos origin, ShipAssemblyCore.AssemblyResult result) {
        AirshipEntity ship = new AirshipEntity(ModEntities.AIRSHIP.get(), level);
        ship.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        ship.balloonCount = result.balloonBlocks();
        ship.thrusterCount = result.thrusterBlocks();

        Map<Block, Integer> paletteMap = new LinkedHashMap<>();
        ListTag paletteTag = new ListTag();
        List<Integer> packedVoxels = new ArrayList<>(result.blocks().size() * 4);

        for (ShipAssemblyCore.CapturedBlock block : result.blocks()) {
            Block b = block.state().getBlock();
            int paletteIdx = paletteMap.computeIfAbsent(b, key -> {
                CompoundTag entry = new CompoundTag();
                ResourceLocation id = BuiltInRegistries.BLOCK.getKey(key);
                entry.putString("id", id.toString());
                paletteTag.add(entry);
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
            double vx = delta.x * 0.985;
            double vy = delta.y * 0.90;
            double vz = delta.z * 0.985;

            if (controller instanceof Player pilot) {
                float turn = -pilot.xxa * 3.5f;
                setYRot(getYRot() + turn);

                double yawRad = Math.toRadians(getYRot());
                double forwardX = -Math.sin(yawRad);
                double forwardZ = Math.cos(yawRad);
                double thrust = (0.04 + Math.min(0.08, thrusterCount * 0.015)) * pilot.zza;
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
                    String shipClass = getVoxels().size() > 500 ? "Frigate" : (getVoxels().size() > 100 ? "Corvette" : "Skiff");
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

    public void fireCannons(Player gunner) {
        if (level().isClientSide) {
            return;
        }
        double yawRad = Math.toRadians(getYRot());
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        Vec3 look = gunner.getLookAngle();

        for (VoxelEntry voxel : getVoxels()) {
            if (voxel.state().is(ModBlocks.CANNON.get())) {
                double wx = getX() + voxel.dx() * cos - voxel.dz() * sin;
                double wy = getY() + voxel.dy() + 0.5;
                double wz = getZ() + voxel.dx() * sin + voxel.dz() * cos;
                CannonballEntity ball = new CannonballEntity(level(), wx + look.x * 1.2, wy, wz + look.z * 1.2, this);
                ball.shoot(look.x, look.y, look.z, 2.4f, 0.5f);
                level().addFreshEntity(ball);
            }
        }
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
            level().setBlock(origin.offset(rx, voxel.dy(), rz), voxel.state(), Block.UPDATE_ALL);
        }
        ejectPassengers();
        discard();
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!level().isClientSide) {
            if (player.isShiftKeyDown()) {
                dockToWorld();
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
        }
        return cachedVoxels;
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
            ResourceLocation id = ResourceLocation.tryParse(paletteTag.getCompound(i).getString("id"));
            Block block = id != null ? BuiltInRegistries.BLOCK.get(id) : Blocks.OAK_PLANKS;
            palette.add(block.defaultBlockState());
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
