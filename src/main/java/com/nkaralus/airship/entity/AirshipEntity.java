package com.nkaralus.airship.entity;

import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single rigid-grid airship entity storing a block palette and local (dx, dy, dz) voxel grid.
 * Renders the entire captured structure in one renderer pass with zero per-block entity overhead.
 */
public class AirshipEntity extends Entity {
    private static final EntityDataAccessor<CompoundTag> DATA_SHIP_GRID =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> DATA_PITCH =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROLL =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);

    public record VoxelEntry(int dx, int dy, int dz, BlockState state) {}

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
    public void tick() {
        super.tick();
        if (!level().isClientSide) {
            Vec3 delta = getDeltaMovement();
            double lift = Math.min(0.04, balloonCount * 0.002);
            double gravity = -0.02 + lift;
            setDeltaMovement(delta.x * 0.94, (delta.y + gravity) * 0.92, delta.z * 0.94);
            move(MoverType.SELF, getDeltaMovement());
        }
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!level().isClientSide && !player.isPassenger()) {
            player.startRiding(this);
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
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
