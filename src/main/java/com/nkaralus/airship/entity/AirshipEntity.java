package com.nkaralus.airship.entity;

import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.client.ClientHooks;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModEntities;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import com.nkaralus.airship.ship.ShipCommand;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.neoforge.common.util.FakePlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One rigid ship: a palette of full block states and a local (dx, dy, dz) voxel grid, with the helm at the origin and the bow toward local -Z.
 * Flight (WASD, Jump / Sneak climb and descend, level altitude hold, cruise mode), broadside cannons, a walkable moving deck, crew seats and
 * 90-degree snapped docking all live here. The server owns the simulation; clients only render the grid and send orders ({@link ShipCommand}).
 */
public class AirshipEntity extends Entity {
    private static final EntityDataAccessor<CompoundTag> DATA_SHIP_GRID =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<CompoundTag> DATA_SEATS =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> DATA_PITCH =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROLL =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_CRUISE =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.BOOLEAN);
    /** Level Altitude Hold (default ON): with no climb order the ship stops climbing and keeps its exact height. OFF: it coasts on its vertical momentum. */
    private static final EntityDataAccessor<Boolean> DATA_LEVEL_HOLD =
            SynchedEntityData.defineId(AirshipEntity.class, EntityDataSerializers.BOOLEAN);

    public record VoxelEntry(int dx, int dy, int dz, BlockState state) {}

    /** Server-side ships currently in a level; read by the Cora telemetry bridge. */
    private static final Set<AirshipEntity> ACTIVE_SHIPS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public static Collection<AirshipEntity> activeShips() {
        return List.copyOf(ACTIVE_SHIPS);
    }

    /** Default seats, hull-local: the pilot stands behind the helm's wheel, other passengers a block further aft. */
    private static final Vec3 PILOT_SEAT = new Vec3(0.0, 0.0, 1.0);
    private static final Vec3 PASSENGER_SEAT = new Vec3(0.0, 0.0, 2.0);
    /** How long (ticks) a Jump / Sneak order stays valid without being refreshed by the client. */
    /** The client re-sends a held climb key every tick, so an order goes stale after 2 ticks: releasing the key stops the climb at once. */
    private static final int ORDER_FRESH_TICKS = 2;
    /** Tallest step an entity walks up without jumping. */
    private static final double STEP_HEIGHT = 0.6;

    /** Everything derived from the grid: rebuilt once whenever the synced grid changes. */
    private static final class Grid {
        List<VoxelEntry> voxels = List.of();
        List<VoxelEntry> visible = List.of();
        final Map<Integer, List<AABB>> collision = new HashMap<>();
        int[] shell = new int[0];
        int minY;
        int maxY;
        double radius;
        ShipTuning.Tier tier = ShipTuning.Tier.FIGHTER;
        int thrusters;
    }

    private Grid grid = new Grid();
    private CompoundTag lastParsedTag = new CompoundTag();

    private long lastPortFire = Long.MIN_VALUE / 4;
    private long lastStarboardFire = Long.MIN_VALUE / 4;
    private int verticalInput;
    private int lastVerticalTick = Integer.MIN_VALUE / 2;
    @Nullable
    private UUID pilotId;
    private float forwardInput;
    private int lastForwardTick = -100;
    private float turnInput;
    private int lastTurnTick = -100;
    /** A timed helm order (Cora's HELM_SET): used while no key order is fresh, until {@link #autoUntilTick}. */
    private float autoForward;
    private float autoTurn;
    private int autoUntilTick = -1;
    /** Autopilot targets (HELM_SET): fly to this altitude / turn to this heading, then hold. NaN = none. Only followed while a pilot is at the wheel. */
    private double altitudeTarget = Double.NaN;
    private int altitudeUntilTick;
    private float headingTarget = Float.NaN;
    /** A distance order (HELM_SET travel_blocks): cruise until the ship has covered this many blocks horizontally, then stop. NaN start = none. */
    private double travelBlocks;
    private double travelStartX = Double.NaN;
    private double travelStartZ;
    private int travelUntilTick;
    private static final int TRAVEL_ORDER_TICKS = 6000;
    /** The longest an altitude order may take (a ship pinned against the ground never arrives): one minute. */
    private static final int ALTITUDE_ORDER_TICKS = 1200;

    /** A hull block knocked out of the ship, kept so it can be restored (see {@link #damageHull} / {@link #repairHull}). */
    private record DamagedVoxel(int dx, int dy, int dz, CompoundTag stateTag, @Nullable CompoundTag blockEntity) {}

    private final List<DamagedVoxel> damaged = new ArrayList<>();
    private boolean dismountAllowed;
    private final Map<UUID, Vec3> seats = new LinkedHashMap<>();

    public AirshipEntity(EntityType<? extends AirshipEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = false;
        this.noPhysics = true;
    }

    // ------------------------------------------------------------------------------------------------ assembly

    private static int pack(int dx, int dy, int dz) {
        return ((dx + 256) & 0x1ff) << 18 | ((dy + 256) & 0x1ff) << 9 | ((dz + 256) & 0x1ff);
    }

    /**
     * Turns the scanned blocks into a ship. The hull was scanned in world axes; it is rotated here so that the helm's facing becomes hull-local north (-Z)
     * and the ship's yaw is set to that heading, so a hull built facing east simply starts out at yaw 90.
     */
    public static AirshipEntity assembleFromWorld(Level level, BlockPos origin, ShipAssemblyCore.AssemblyResult result, Direction heading) {
        AirshipEntity ship = new AirshipEntity(ModEntities.AIRSHIP.get(), level);
        ship.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        int turns = (heading.get2DDataValue() + 2) % 4;              // clockwise quarter turns from north to the heading
        int inverse = (4 - turns) % 4;
        ship.setYRot(turns * 90.0f);

        Map<BlockState, Integer> paletteMap = new LinkedHashMap<>();
        ListTag paletteTag = new ListTag();
        ListTag blockEntities = new ListTag();
        List<Integer> packedVoxels = new ArrayList<>(result.blocks().size() * 4);

        for (ShipAssemblyCore.CapturedBlock block : result.blocks()) {
            int rx = block.dx();
            int rz = block.dz();
            for (int t = 0; t < inverse; t++) {
                int tmp = rx;
                rx = -rz;
                rz = tmp;
            }
            BlockState local = block.state().rotate(Rotation.values()[inverse]);
            int paletteIdx = paletteMap.computeIfAbsent(local, key -> {
                paletteTag.add(NbtUtils.writeBlockState(key));      // {Name, Properties}
                return paletteTag.size() - 1;
            });
            packedVoxels.add(rx);
            packedVoxels.add(block.dy());
            packedVoxels.add(rz);
            packedVoxels.add(paletteIdx);
            if (block.blockEntity() != null) {
                CompoundTag entry = new CompoundTag();
                entry.putInt("X", rx);
                entry.putInt("Y", block.dy());
                entry.putInt("Z", rz);
                entry.put("Data", block.blockEntity());
                blockEntities.add(entry);
            }
        }
        for (ShipAssemblyCore.CapturedBlock block : result.blocks()) {
            ShipAssemblyCore.removeCaptured(level, origin.offset(block.dx(), block.dy(), block.dz()));
        }

        CompoundTag gridTag = new CompoundTag();
        gridTag.put("Palette", paletteTag);
        gridTag.putIntArray("Voxels", packedVoxels.stream().mapToInt(Integer::intValue).toArray());
        gridTag.put("BlockEntities", blockEntities);
        ship.entityData.set(DATA_SHIP_GRID, gridTag);
        level.addFreshEntity(ship);
        return ship;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_SHIP_GRID, new CompoundTag());
        builder.define(DATA_SEATS, new CompoundTag());
        builder.define(DATA_PITCH, 0.0f);
        builder.define(DATA_ROLL, 0.0f);
        builder.define(DATA_CRUISE, false);
        builder.define(DATA_LEVEL_HOLD, true);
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

    // ------------------------------------------------------------------------------------------------ the grid

    public List<VoxelEntry> getVoxels() {
        return grid().voxels;
    }

    /** Voxels that can be seen from outside (a block buried in opaque neighbours is skipped by the renderer). */
    public List<VoxelEntry> getVisibleVoxels() {
        return grid().visible;
    }

    private Grid grid() {
        CompoundTag tag = entityData.get(DATA_SHIP_GRID);
        if (tag != lastParsedTag) {
            lastParsedTag = tag;
            grid = buildGrid(parseVoxels(tag));
            grid.tier = ShipTuning.tierForBlockCount(grid.voxels.size() + damaged.size());   // losing blocks must not turn a Frigate into a quicker Corvette
            setBoundingBox(makeBoundingBox());
        }
        return grid;
    }

    private static Grid buildGrid(List<VoxelEntry> voxels) {
        Grid g = new Grid();
        g.voxels = voxels;
        if (voxels.isEmpty()) {
            return g;
        }
        g.minY = Integer.MAX_VALUE;
        g.maxY = Integer.MIN_VALUE;
        Map<Integer, BlockState> byCell = new HashMap<>();
        for (VoxelEntry v : voxels) {
            g.minY = Math.min(g.minY, v.dy());
            g.maxY = Math.max(g.maxY, v.dy());
            byCell.put(pack(v.dx(), v.dy(), v.dz()), v.state());
            g.radius = Math.max(g.radius, Math.sqrt(v.dx() * (double) v.dx() + v.dz() * (double) v.dz()) + 0.8);
            if (v.state().is(Blocks.REDSTONE_BLOCK) || v.state().is(Blocks.MAGMA_BLOCK)) {
                g.thrusters++;
            }
        }
        g.tier = ShipTuning.tierForBlockCount(voxels.size());

        List<VoxelEntry> visible = new ArrayList<>(voxels.size());
        List<Integer> shell = new ArrayList<>();
        for (VoxelEntry v : voxels) {
            boolean buried = isOpaqueCube(v.state());
            boolean exposed = false;
            for (Direction d : Direction.values()) {
                BlockState n = byCell.get(pack(v.dx() + d.getStepX(), v.dy() + d.getStepY(), v.dz() + d.getStepZ()));
                if (n == null || !isOpaqueCube(n)) {
                    buried = false;
                    exposed = true;
                }
            }
            if (!buried) {
                visible.add(v);
            }
            List<AABB> boxes = v.state().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
            if (!boxes.isEmpty()) {
                g.collision.put(pack(v.dx(), v.dy(), v.dz()), boxes);
                if (exposed) {
                    shell.add(v.dx());
                    shell.add(v.dy());
                    shell.add(v.dz());
                }
            }
        }
        g.visible = List.copyOf(visible);
        g.shell = shell.stream().mapToInt(Integer::intValue).toArray();
        return g;
    }

    private static boolean isOpaqueCube(BlockState state) {
        return state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /** The ship class (Fighter / Corvette / Frigate), which sets its speed, climb and turn rate; it follows the captured block count. */
    public ShipTuning.Tier getTier() {
        return grid().tier;
    }

    public int getBlockCount() {
        return grid().voxels.size();
    }

    public int getThrusterCount() {
        return grid().thrusters;
    }

    public float getShipPitch() {
        return entityData.get(DATA_PITCH);
    }

    public float getShipRoll() {
        return entityData.get(DATA_ROLL);
    }

    public boolean isCruising() {
        return entityData.get(DATA_CRUISE);
    }

    public boolean isLevelHold() {
        return entityData.get(DATA_LEVEL_HOLD);
    }

    @Override
    protected AABB makeBoundingBox() {
        Grid g = grid;
        if (g == null || g.voxels.isEmpty()) {
            return new AABB(getX() - 1.0, getY(), getZ() - 1.0, getX() + 1.0, getY() + 2.0, getZ() + 1.0);
        }
        double r = g.radius;
        return new AABB(getX() - r, getY() + g.minY, getZ() - r, getX() + r, getY() + g.maxY + 1.0, getZ() + r);
    }

    /** How far the hull reaches behind the helm (hull-local +Z); the chase camera sits that far plus 8 blocks back. */
    public float getRearExtent() {
        int max = 0;
        for (VoxelEntry v : getVoxels()) {
            max = Math.max(max, v.dz());
        }
        return max;
    }

    /** The chase camera looks along the bow, 3.5 blocks above the helm: the ship itself is the camera entity while the pilot is in third person. */
    @Override
    public float getViewYRot(float partialTick) {
        return getYRot() + 180.0f;
    }

    @Override
    public float getViewXRot(float partialTick) {
        return 12.0f;
    }

    @Override
    public EntityDimensions getDimensions(net.minecraft.world.entity.Pose pose) {
        return super.getDimensions(pose).withEyeHeight(3.5f);   // 1.21.1: Entity.getEyeHeight is final; the eye height rides on the dimensions
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;                                  // decks are walked on through the carry logic below, never through the bounding box
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /** The ship is simulated on the server only; a pilot's client must follow it like everybody else (otherwise the pilot would never see it move). */
    @Override
    public boolean isControlledByLocalInstance() {
        return !level().isClientSide;
    }

    /**
     * Without this a rider can never pick the vehicle they sit on (ProjectileUtil skips the rider's own vehicle unless canRiderInteract is true), so
     * right-clicking the Helm or the hull from a seat did nothing at all.
     */
    @Override
    public boolean canRiderInteract() {
        return true;
    }

    // ------------------------------------------------------------------------------------------------ riders and seats

    public void boardAsPilot(Player player) {
        pilotId = player.getUUID();
        seats.put(player.getUUID(), PILOT_SEAT);
        syncSeats();
        player.startRiding(this, true);
    }

    @Nullable
    public Player getPilot() {
        if (pilotId == null) {
            return null;
        }
        for (Entity passenger : getPassengers()) {
            if (passenger instanceof Player player && player.getUUID().equals(pilotId)) {
                return player;
            }
        }
        return null;
    }

    public boolean isPilot(Entity entity) {
        return pilotId != null && entity.getUUID().equals(pilotId);
    }

    /** Seats a player on a crew seat (or anywhere hull-local) and makes them a passenger. */
    public void seatPassenger(Player player, Vec3 local) {
        seats.put(player.getUUID(), local);
        syncSeats();
        if (player.getVehicle() != this) {
            player.startRiding(this, true);
        }
    }

    private void syncSeats() {
        CompoundTag tag = new CompoundTag();
        ListTag list = new ListTag();
        seats.forEach((id, local) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Id", id);
            entry.putDouble("X", local.x);
            entry.putDouble("Y", local.y);
            entry.putDouble("Z", local.z);
            list.add(entry);
        });
        tag.put("Seats", list);
        entityData.set(DATA_SEATS, tag);
    }

    private Vec3 seatOf(Entity passenger) {
        ListTag list = entityData.get(DATA_SEATS).getList("Seats", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            if (entry.getUUID("Id").equals(passenger.getUUID())) {
                return new Vec3(entry.getDouble("X"), entry.getDouble("Y"), entry.getDouble("Z"));
            }
        }
        return PASSENGER_SEAT;
    }

    @Override
    protected Vec3 getPassengerAttachmentPoint(Entity passenger, EntityDimensions dimensions, float partialTick) {
        Vec3 local = seatOf(passenger);
        double a = Math.toRadians(getYRot());
        double cos = Math.cos(a);
        double sin = Math.sin(a);
        Vec3 rotated = new Vec3(local.x * cos - local.z * sin, local.y, local.x * sin + local.z * cos);
        return rotated.add(passenger.getVehicleAttachmentPoint(this));   // positionRider subtracts it again, so the rider's feet land exactly on the seat
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return getPassengers().size() < 40;
    }

    @Override
    protected void removePassenger(Entity passenger) {
        dismountSpots.put(passenger.getUUID(), dismountSpotLocal(passenger));   // vanilla asks for the landing spot AFTER this: the seat is gone by then
        super.removePassenger(passenger);
        seats.remove(passenger.getUUID());
        if (!level().isClientSide) {
            syncSeats();
        }
        if (pilotId != null && pilotId.equals(passenger.getUUID())) {
            pilotId = null;
            verticalInput = 0;
            clearAutopilot();                                          // its orders were the pilot's
        }
    }

    @Nullable
    @Override
    public LivingEntity getControllingPassenger() {
        return getPilot();
    }

    /** Holds a helm order for {@code ticks} (turn: +1 left, -1 right; forward: +1 / -1) while the pilot is at the wheel; 0 ticks cancels it. */
    public void orderAuto(float forward, float turn, int ticks) {
        this.autoForward = Math.max(-1.0f, Math.min(1.0f, forward));
        this.autoTurn = Math.max(-1.0f, Math.min(1.0f, turn));
        this.autoUntilTick = ticks <= 0 ? -1 : tickCount + ticks;
    }

    /** Autopilot: fly to this altitude (blocks, world Y) and hold it. Only followed while a pilot is at the wheel; a key order overrides it. */
    public void orderAltitude(double worldY) {
        altitudeTarget = worldY;
        altitudeUntilTick = tickCount + ALTITUDE_ORDER_TICKS;
    }

    /** Autopilot: turn the short way to this compass heading (0 = north, 90 = east, 180 = south, 270 = west) and stop turning there. */
    public void orderHeading(float yawDegrees) {
        headingTarget = Mth.wrapDegrees(yawDegrees);
    }

    /** Autopilot: turn by this many degrees from the current heading (positive = to starboard / right, negative = to port / left). */
    public void orderTurnBy(float degrees) {
        orderHeading(getYRot() + degrees);
    }

    public boolean hasAutopilotTarget() {
        return !Double.isNaN(altitudeTarget) || !Float.isNaN(headingTarget);
    }

    /** Cruises forward until {@code blocks} blocks have been covered (then cruise switches off), or five minutes pass. */
    public void orderTravel(double blocks) {
        travelBlocks = Math.max(1.0, blocks);
        travelStartX = getX();
        travelStartZ = getZ();
        travelUntilTick = tickCount + TRAVEL_ORDER_TICKS;
        entityData.set(DATA_CRUISE, true);
    }

    public boolean isTravelling() {
        return !Double.isNaN(travelStartX);
    }

    public void clearAutopilot() {
        travelStartX = Double.NaN;
        altitudeTarget = Double.NaN;
        headingTarget = Float.NaN;
        autoUntilTick = -1;
    }

    public void setCruise(boolean on) {
        entityData.set(DATA_CRUISE, on);
    }

    public void setLevelHold(boolean on) {
        entityData.set(DATA_LEVEL_HOLD, on);
    }

    // ------------------------------------------------------------------------------------------------ hull damage

    public int getDamagedCount() {
        return damaged.size();
    }

    /** Knocks one hull block out of the ship (never the Helm). Returns false when there is no such block. Server side. */
    public boolean damageHull(int dx, int dy, int dz) {
        return damageHull(List.of(new int[]{dx, dy, dz})) == 1;
    }

    /**
     * Knocks the hull blocks at these hull-local cells out of the ship (the Helm is never damaged), remembering each one for {@link #repairHull}. One
     * grid update for the whole batch (the grid travels to every client). Returns how many blocks were removed. Server side.
     */
    public int damageHull(Collection<int[]> cells) {
        if (level().isClientSide || cells.isEmpty()) {
            return 0;
        }
        CompoundTag tag = entityData.get(DATA_SHIP_GRID).copy();
        ListTag palette = tag.getList("Palette", Tag.TAG_COMPOUND);
        int[] voxels = tag.getIntArray("Voxels");
        ListTag blockEntities = tag.getList("BlockEntities", Tag.TAG_COMPOUND);
        Set<Integer> doomed = new java.util.HashSet<>();
        for (int[] c : cells) {
            doomed.add(pack(c[0], c[1], c[2]));
        }
        List<Integer> kept = new ArrayList<>(voxels.length);
        int removed = 0;
        for (int i = 0; i + 3 < voxels.length; i += 4) {
            int dx = voxels[i];
            int dy = voxels[i + 1];
            int dz = voxels[i + 2];
            CompoundTag stateTag = palette.getCompound(voxels[i + 3]);
            boolean isHelm = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), stateTag).is(ModBlocks.HELM.get());
            if (doomed.contains(pack(dx, dy, dz)) && !isHelm) {
                CompoundTag be = null;
                for (int b = 0; b < blockEntities.size(); b++) {
                    CompoundTag entry = blockEntities.getCompound(b);
                    if (entry.getInt("X") == dx && entry.getInt("Y") == dy && entry.getInt("Z") == dz) {
                        be = entry.getCompound("Data").copy();
                        blockEntities.remove(b);
                        break;
                    }
                }
                damaged.add(new DamagedVoxel(dx, dy, dz, stateTag.copy(), be));
                removed++;
            } else {
                kept.add(dx);
                kept.add(dy);
                kept.add(dz);
                kept.add(voxels[i + 3]);
            }
        }
        if (removed > 0) {
            tag.putIntArray("Voxels", kept.stream().mapToInt(Integer::intValue).toArray());
            tag.put("BlockEntities", blockEntities);
            entityData.set(DATA_SHIP_GRID, tag);
        }
        return removed;
    }

    /** Puts every damaged hull block back (with its contents). Returns how many were restored. Server side. */
    public int repairHull() {
        if (level().isClientSide || damaged.isEmpty()) {
            return 0;
        }
        CompoundTag tag = entityData.get(DATA_SHIP_GRID).copy();
        ListTag palette = tag.getList("Palette", Tag.TAG_COMPOUND);
        int[] voxels = tag.getIntArray("Voxels");
        ListTag blockEntities = tag.getList("BlockEntities", Tag.TAG_COMPOUND);
        int[] grown = java.util.Arrays.copyOf(voxels, voxels.length + damaged.size() * 4);
        int at = voxels.length;
        for (DamagedVoxel d : damaged) {
            int index = -1;
            for (int i = 0; i < palette.size(); i++) {
                if (palette.getCompound(i).equals(d.stateTag())) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                palette.add(d.stateTag().copy());
                index = palette.size() - 1;
            }
            grown[at++] = d.dx();
            grown[at++] = d.dy();
            grown[at++] = d.dz();
            grown[at++] = index;
            if (d.blockEntity() != null) {
                CompoundTag entry = new CompoundTag();
                entry.putInt("X", d.dx());
                entry.putInt("Y", d.dy());
                entry.putInt("Z", d.dz());
                entry.put("Data", d.blockEntity().copy());
                blockEntities.add(entry);
            }
        }
        int restored = damaged.size();
        damaged.clear();
        tag.put("Palette", palette);
        tag.putIntArray("Voxels", grown);
        tag.put("BlockEntities", blockEntities);
        entityData.set(DATA_SHIP_GRID, tag);
        return restored;
    }

    public void setPilotInput(float forward, float turn) {
        this.forwardInput = Math.max(-1.0f, Math.min(1.0f, forward));
        this.lastForwardTick = tickCount;
        this.turnInput = Math.max(-1.0f, Math.min(1.0f, turn));
        this.lastTurnTick = tickCount;
    }

    /** Lets any rider off (Exit Helm, /airship dismount); {@link #getDismountLocationForPassenger} puts them on the deck. */
    public void dismountPilot(Player pilot) {
        dismountAllowed = true;
        try {
            pilot.stopRiding();
        } finally {
            dismountAllowed = false;
        }
    }

    /** One block behind the Helm: the open deck cell the pilot's seat sits on (hull-local), a hair above the planks. */
    private static final Vec3 DISMOUNT_SPOT = new Vec3(0.0, 0.05, 1.0);

    /**
     * Where a rider lands when they leave, whoever asks (Left Shift, Exit Helm, /airship dismount, docking): the pilot one block behind the Helm, a crew
     * passenger just above their own seat, always rotated with the hull. Vanilla would put them on top of the 2 x 2 bounding box.
     */
    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
        Vec3 local = dismountSpots.remove(passenger.getUUID());
        if (local == null) {
            local = dismountSpotLocal(passenger);
        }
        double a = Math.toRadians(getYRot());
        double cos = Math.cos(a);
        double sin = Math.sin(a);
        return position().add(local.x * cos - local.z * sin, local.y, local.x * sin + local.z * cos);
    }

    /** Hull-local landing spot for a rider who is leaving: see {@link #getDismountLocationForPassenger}. */
    private Vec3 dismountSpotLocal(Entity passenger) {
        return isPilot(passenger) ? DISMOUNT_SPOT : seatOf(passenger).add(0.0, 0.6, 0.0);
    }

    /** Landing spots recorded when a rider is removed, handed out (once) by getDismountLocationForPassenger. */
    private final Map<UUID, Vec3> dismountSpots = new ConcurrentHashMap<>();

    /** True while a climb / descend order is fresh (the pilot is holding the descend key). */
    public boolean isDescending() {
        return tickCount - lastVerticalTick <= ORDER_FRESH_TICKS && verticalInput < 0;
    }

    /** True while the ship itself is letting a rider go (leave-helm order, docking); a player's own Sneak must not dismount a pilot mid-flight. */
    public boolean isDismountAllowed() {
        return dismountAllowed;
    }

    // ------------------------------------------------------------------------------------------------ flight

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
        grid();
        Vec3 prevPos = position();
        float prevYaw = getYRot();

        if (!level().isClientSide) {
            ShipTuning.Tier tier = getTier();
            Vec3 delta = getDeltaMovement();
            double vx = delta.x * ShipTuning.DRAG;
            double vz = delta.z * ShipTuning.DRAG;
            double vy = delta.y;
            int climb = 0;
            double autoClimb = 0.0;
            Player pilot = getPilot();

            if (pilot != null) {
                boolean auto = tickCount < autoUntilTick;
                boolean keyTurn = tickCount - lastTurnTick <= ORDER_FRESH_TICKS;
                float rawTurn = keyTurn ? turnInput : (auto ? autoTurn : pilot.xxa);
                if (!keyTurn && !auto && !Float.isNaN(headingTarget)) {          // heading autopilot: turn the short way, snap onto the heading, stop
                    float toGo = Mth.wrapDegrees(headingTarget - getYRot());
                    if (Math.abs(toGo) <= tier.turnDegreesPerTick()) {
                        setYRot(getYRot() + toGo);
                        headingTarget = Float.NaN;
                        rawTurn = 0.0f;
                    } else {
                        rawTurn = toGo > 0.0f ? -1.0f : 1.0f;
                    }
                }
                float turn = -rawTurn * tier.turnDegreesPerTick();   // left input (xxa > 0) turns left = yaw decreases
                setYRot(getYRot() + turn);

                if (!Double.isNaN(travelStartX) && (Math.hypot(getX() - travelStartX, getZ() - travelStartZ) >= travelBlocks || tickCount > travelUntilTick)) {
                    travelStartX = Double.NaN;                         // arrived: stop pushing; drag brings her to rest
                    entityData.set(DATA_CRUISE, false);
                }
                double drive = (tickCount - lastForwardTick <= ORDER_FRESH_TICKS) ? forwardInput : (auto ? autoForward : pilot.zza);
                if (drive < 0 && isCruising()) {
                    entityData.set(DATA_CRUISE, false);                // S brakes and cancels the standing cruise order
                }
                boolean aligning = !Double.isNaN(travelStartX) && !Float.isNaN(headingTarget);   // a distance order first turns the bow onto its heading, then drives
                if (aligning) {
                    drive = 0.0;
                } else if (drive == 0 && isCruising()) {
                    drive = 1.0;
                }
                double yawRad = Math.toRadians(getYRot());
                // The bow is hull-local -Z and the hull is rotated by (cos, sin) of the yaw (see the renderer / carry logic), so forward is
                // R(yaw) * (0, 0, -1) = (sin yaw, -cos yaw): yaw 0 flies north (-Z) with the stern thrusters (+Z) behind, yaw 90 flies east (+X).
                double forwardX = Math.sin(yawRad);
                double forwardZ = -Math.cos(yawRad);
                double thrust = ShipTuning.thrust(tier, getThrusterCount()) * (drive >= 0 ? drive : drive * 0.5);
                vx += forwardX * thrust;
                vz += forwardZ * thrust;

                if (tickCount - lastVerticalTick <= ORDER_FRESH_TICKS) {
                    climb = verticalInput;
                }
                if (climb == 0 && !Double.isNaN(altitudeTarget)) {                 // altitude autopilot: ease toward the height, then level hold takes over
                    double dy = altitudeTarget - getY();
                    if (Math.abs(dy) < 0.25 || tickCount > altitudeUntilTick) {
                        altitudeTarget = Double.NaN;
                    } else {
                        autoClimb = Mth.clamp(dy / 2.0, -1.0, 1.0);
                    }
                }
            }
            // Level altitude hold: no climb order means the climb rate eases to exactly zero and the ship keeps that height, with or without a pilot.
            boolean steeringVertically = climb != 0 || autoClimb != 0.0;
            double wanted = (climb != 0 ? climb : autoClimb) * tier.climbBlocksPerTick();
            if (!steeringVertically && !isLevelHold()) {
                vy *= ShipTuning.DRAG;                                 // hold OFF: no braking, the ship coasts on its vertical momentum
            } else {
                vy += (wanted - vy) * ShipTuning.VERTICAL_RESPONSE;
                if (!steeringVertically && Math.abs(vy) < ShipTuning.VERTICAL_SETTLE) {
                    vy = 0.0;
                }
            }
            if (pilot == null) {
                vx *= 0.9;                                             // unattended, the ship brakes to a halt
                vz *= 0.9;
            }

            Vec3 motion = collideHull(new Vec3(vx, vy, vz));
            setDeltaMovement(motion);
            setPos(getX() + motion.x, getY() + motion.y, getZ() + motion.z);

            if (pilot != null && tickCount % 5 == 0) {
                int hdg = Math.floorMod(Math.round(getYRot()), 360);
                double speed = Math.sqrt(motion.x * motion.x + motion.z * motion.z) * 20.0;
                pilot.displayClientMessage(Component.literal(String.format("%s | HDG %03d° | ALT %d | %.1f m/s%s%s", tier.label(), hdg, (int) getY(), speed,
                        isCruising() ? " | CRUISE" : "", climb == 0 ? " | LEVEL" : (climb > 0 ? " | CLIMB" : " | DESCEND"))), true);
            }
            carryEntities(prevPos, prevYaw);
        }
    }

    /** Clips a movement so the hull never ends inside terrain: each axis is tried alone and shortened (then dropped) if the hull would hit a block. */
    private Vec3 collideHull(Vec3 move) {
        if (move.lengthSqr() < 1.0e-12 || grid.shell.length == 0) {
            return move;
        }
        Vec3 pos = position();
        double my = clipAxis(pos, 0.0, move.y, 0.0);
        pos = pos.add(0.0, my, 0.0);
        double mx = clipAxis(pos, move.x, 0.0, 0.0);
        pos = pos.add(mx, 0.0, 0.0);
        double mz = clipAxis(pos, 0.0, 0.0, move.z);
        return new Vec3(mx, my, mz);
    }

    private double clipAxis(Vec3 pos, double dx, double dy, double dz) {
        double amount = dx + dy + dz;
        if (amount == 0.0) {
            return 0.0;
        }
        for (int attempt = 0; attempt < 4; attempt++) {
            if (!hullHits(pos.add(dx, dy, dz))) {
                return amount;
            }
            dx *= 0.5;
            dy *= 0.5;
            dz *= 0.5;
            amount *= 0.5;
        }
        return 0.0;
    }

    private boolean hullHits(Vec3 at) {
        double a = Math.toRadians(getYRot());
        double cos = Math.cos(a);
        double sin = Math.sin(a);
        int[] shell = grid.shell;
        BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
        for (int i = 0; i < shell.length; i += 3) {
            double wx = at.x + shell[i] * cos - shell[i + 2] * sin;
            double bottom = at.y + shell[i + 1];
            double wz = at.z + shell[i] * sin + shell[i + 2] * cos;
            // every world cell the voxel's full height overlaps, not just its centre: the belly must never sink into the ground
            int y0 = Mth.floor(bottom + 1.0e-4);
            int y1 = Mth.floor(bottom + 1.0 - 1.0e-4);
            for (int cy = y0; cy <= y1; cy++) {
                cell.set(Mth.floor(wx + 0.5), cy, Mth.floor(wz + 0.5));
                if (!level().hasChunkAt(cell)) {
                    return true;
                }
                BlockState state = level().getBlockState(cell);
                if (!state.isAir() && !state.getCollisionShape(level(), cell).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------------ the moving deck

    /** Where an entity ends up after being resolved against the hull (hull-local), and whether it is standing on something. */
    private record Footing(double x, double y, double z, boolean standing, boolean deckBelow) {}

    /** How far above a deck an airborne entity (a jump, a creative hover) is still carried along with the ship. */
    private static final double AIRBORNE_CARRY_REACH = 2.5;

    /**
     * Resolves an entity (hull-local feet position) against the hull's collision boxes: walls push it out sideways, and the highest floor box within
     * stepping reach under it is the surface it stands on. Works for planks, slabs, stairs (full-height here), fences, chests, barrels, furnaces...
     */
    private Footing resolveFooting(double lx, double ly, double lz, double halfWidth, double height) {
        Grid g = grid;
        double surface = Double.NaN;
        double deckBelow = Double.NaN;
        for (int pass = 0; pass < 2; pass++) {                           // a second pass re-checks after a push-out
            int x0 = Mth.floor(lx - halfWidth + 0.5);
            int x1 = Mth.floor(lx + halfWidth + 0.5);
            int z0 = Mth.floor(lz - halfWidth + 0.5);
            int z1 = Mth.floor(lz + halfWidth + 0.5);
            int y0 = Mth.floor(ly - AIRBORNE_CARRY_REACH);
            int y1 = Mth.floor(ly + height);
            surface = Double.NaN;
            deckBelow = Double.NaN;
            for (int ix = x0; ix <= x1; ix++) {
                for (int iz = z0; iz <= z1; iz++) {
                    for (int iy = y0; iy <= y1; iy++) {
                        List<AABB> boxes = g.collision.get(pack(ix, iy, iz));
                        if (boxes == null) {
                            continue;
                        }
                        for (AABB box : boxes) {
                            double minX = ix - 0.5 + box.minX;
                            double maxX = ix - 0.5 + box.maxX;
                            double minZ = iz - 0.5 + box.minZ;
                            double maxZ = iz - 0.5 + box.maxZ;
                            double top = iy + box.maxY;
                            double bottom = iy + box.minY;
                            if (lx + halfWidth <= minX || lx - halfWidth >= maxX || lz + halfWidth <= minZ || lz - halfWidth >= maxZ) {
                                continue;                                  // not under or beside the feet
                            }
                            if (top <= ly + STEP_HEIGHT && top >= ly - AIRBORNE_CARRY_REACH && Double.isNaN(deckBelow)) {
                                deckBelow = top;                           // some deck lies under the feet (an airborne entity is still over the ship)
                            }
                            if (top <= ly + STEP_HEIGHT && top >= ly - 0.6 && bottom < ly + height) {
                                if (Double.isNaN(surface) || top > surface) {
                                    surface = top;                         // a floor within stepping reach
                                }
                            } else if (top > ly + STEP_HEIGHT && bottom < ly + height) {
                                double pushLeft = (lx + halfWidth) - minX;       // the box is a wall: leave by the shortest way
                                double pushRight = maxX - (lx - halfWidth);
                                double pushBack = (lz + halfWidth) - minZ;
                                double pushFront = maxZ - (lz - halfWidth);
                                double best = Math.min(Math.min(pushLeft, pushRight), Math.min(pushBack, pushFront));
                                if (best == pushLeft) {
                                    lx = minX - halfWidth - 1.0e-3;
                                } else if (best == pushRight) {
                                    lx = maxX + halfWidth + 1.0e-3;
                                } else if (best == pushBack) {
                                    lz = minZ - halfWidth - 1.0e-3;
                                } else {
                                    lz = maxZ + halfWidth + 1.0e-3;
                                }
                            }
                        }
                    }
                }
            }
        }
        if (Double.isNaN(surface) || ly > surface + 0.35) {
            return new Footing(lx, ly, lz, false, !Double.isNaN(deckBelow));
        }
        return new Footing(lx, surface, lz, true, true);
    }

    /**
     * A real player's own client moves them (vanilla trusts the client's position and only checks it against the WORLD), and the client carries them
     * with the ship itself (see {@link #carryLocalPlayer}). If the server also moved them they would fight every tick and rubber-band. Fake players
     * (Cora's actuator) and everything that is not a connected player are carried here.
     */
    private static boolean isClientDriven(Entity entity) {
        return entity instanceof ServerPlayer && !(entity instanceof FakePlayer);
    }

    /** Moves every living entity standing on or walking the deck along with the ship (position and turn), keeps it on the floor and out of the walls. */
    private void carryEntities(Vec3 prevPos, float prevYaw) {
        Grid g = grid;
        if (g.voxels.isEmpty()) {
            return;
        }
        double r = g.radius + 1.0;
        AABB box = new AABB(prevPos.x - r, prevPos.y + g.minY - 3.0, prevPos.z - r, prevPos.x + r, prevPos.y + g.maxY + 3.0, prevPos.z + r);
        List<Entity> nearby = level().getEntities(this, box, e -> e instanceof LivingEntity && !e.isPassenger() && !e.isSpectator());
        for (Entity entity : nearby) {
            if (!isClientDriven(entity)) {
                carryEntity(entity, prevPos, prevYaw);
            }
        }
    }

    /**
     * Carries one entity from the ship's previous pose to its current one: standing entities are snapped to the top of the deck under their feet (and
     * counted as on the ground), entities inside a wall are pushed out, and both turn and move with the hull. Entities in the air above the deck
     * (a jump) keep their place on the hull. Used by the server for mobs and by the client for the local player: the same maths on both sides.
     *
     * @return true when the entity was moved
     */
    public boolean carryEntity(Entity entity, Vec3 prevPos, float prevYaw) {
        Grid g = grid();
        if (g.voxels.isEmpty()) {
            return false;
        }
        double a0 = Math.toRadians(prevYaw);
        double cos0 = Math.cos(a0);
        double sin0 = Math.sin(a0);
        double a1 = Math.toRadians(getYRot());
        double cos1 = Math.cos(a1);
        double sin1 = Math.sin(a1);
        float yawDelta = getYRot() - prevYaw;

        double rx = entity.getX() - prevPos.x;
        double rz = entity.getZ() - prevPos.z;
        double lx = rx * cos0 + rz * sin0;                               // hull-local, in the pose of the previous tick
        double lz = -rx * sin0 + rz * cos0;
        double ly = entity.getY() - prevPos.y;
        Footing footing = resolveFooting(lx, ly, lz, entity.getBbWidth() / 2.0, entity.getBbHeight());
        boolean onDeck = footing.standing() && entity.getDeltaMovement().y <= 0.05;
        boolean overDeck = !onDeck && footing.deckBelow() && !entity.isNoGravity() && !(entity instanceof Player p && p.getAbilities().flying);
        boolean insideWall = footing.x() != lx || footing.z() != lz;
        if (!onDeck && !overDeck && !insideWall) {
            return false;
        }
        double nx = getX() + footing.x() * cos1 - footing.z() * sin1;
        double nz = getZ() + footing.x() * sin1 + footing.z() * cos1;
        double ny = onDeck ? getY() + footing.y() : entity.getY() + (getY() - prevPos.y);
        entity.setPos(nx, ny, nz);
        if (yawDelta != 0.0f) {
            entity.setYRot(entity.getYRot() + yawDelta);
            entity.yRotO += yawDelta;                                    // no smear between ticks
            entity.setYHeadRot(entity.getYHeadRot() + yawDelta);
        }
        if (onDeck) {
            Vec3 motion = entity.getDeltaMovement();
            if (motion.y < 0.0) {
                entity.setDeltaMovement(motion.x, 0.0, motion.z);        // standing on the deck: gravity must not build up and drop them through it
            }
            entity.setOnGround(true);
            entity.resetFallDistance();
        }
        if (!level().isClientSide) {
            entity.hurtMarked = true;
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------ the deck on the client

    /** The ship's pose the last time it carried the local player, and when (client game time). */
    @Nullable
    private Vec3 carryRefPos;
    private float carryRefYaw;
    private long carryRefTick = Long.MIN_VALUE / 2;

    /**
     * CLIENT side, once per client tick for the local player (see ClientDeck): carries the player by how far this ship moved and turned since the last
     * tick and holds them on the deck. A ship that was not carrying anybody last tick has no reference pose, so the first tick only settles the player.
     */
    public boolean carryLocalPlayer(Player player) {
        long now = level().getGameTime();
        Vec3 cur = position();
        float curYaw = getYRot();
        boolean fresh = carryRefPos != null && now > carryRefTick && now - carryRefTick <= 2;
        Vec3 prev = fresh ? carryRefPos : cur;
        float prevYaw = fresh ? carryRefYaw : curYaw;
        carryRefPos = cur;
        carryRefYaw = curYaw;
        carryRefTick = now;
        return carryEntity(player, prev, prevYaw);
    }

    /**
     * CLIENT side, every tick while the local player is still RIDING this ship: keeps the reference pose current, so the first tick after they step off
     * the Helm carries them by that tick's ship movement (up to a block at full speed) instead of leaving them behind.
     */
    public void refreshCarryReference() {
        carryRefPos = position();
        carryRefYaw = getYRot();
        carryRefTick = level().getGameTime();
    }

    /** Whether a player's feet are within the ship's hull footprint, close enough to be over its deck (the client uses it to pick the ship to carry them). */
    public boolean isOverDeck(Entity entity) {
        Grid g = grid();
        if (g.voxels.isEmpty()) {
            return false;
        }
        double r = g.radius + 1.0;
        double dx = entity.getX() - getX();
        double dz = entity.getZ() - getZ();
        double dy = entity.getY() - getY();
        return dx * dx + dz * dz <= r * r && dy >= g.minY - 3.0 && dy <= g.maxY + 3.0;
    }

    // ------------------------------------------------------------------------------------------------ orders

    /** Executes a pilot / gunner order on the server. Returns true when it did something. */
    public boolean handleCommand(Player player, ShipCommand command) {
        if (level().isClientSide || player.getVehicle() != this) {
            return false;
        }
        boolean pilot = isPilot(player);
        switch (command) {
            case ASCEND, DESCEND -> {
                if (!pilot) {
                    return false;
                }
                verticalInput = command == ShipCommand.ASCEND ? 1 : -1;
                lastVerticalTick = tickCount;
                return true;
            }
            case LEVEL_HOLD -> {
                if (!pilot) {
                    return false;
                }
                verticalInput = 0;
                lastVerticalTick = tickCount;
                entityData.set(DATA_CRUISE, false);
                entityData.set(DATA_LEVEL_HOLD, true);
                return true;
            }
            case TOGGLE_LEVEL_HOLD -> {
                if (!pilot) {
                    return false;
                }
                entityData.set(DATA_LEVEL_HOLD, !isLevelHold());
                return true;
            }
            case TOGGLE_CRUISE -> {
                if (!pilot) {
                    return false;
                }
                entityData.set(DATA_CRUISE, !isCruising());
                return true;
            }
            case FIRE_PORT -> {
                return fireBroadside(player, Side.PORT) > 0;
            }
            case FIRE_STARBOARD -> {
                return fireBroadside(player, Side.STARBOARD) > 0;
            }
            case FIRE_ALL -> {
                return fireCannonsFrom(player);
            }
            case DOCK -> {
                if (!pilot) {
                    return false;
                }
                dockToWorld();
                return true;
            }
            case LEAVE_HELM -> {
                dismountPilot(player);
                return true;
            }
            case FORWARD -> {
                if (!pilot) return false;
                this.forwardInput = 1.0f;
                this.lastForwardTick = tickCount;
                return true;
            }
            case REVERSE -> {
                if (!pilot) return false;
                this.forwardInput = -1.0f;
                this.lastForwardTick = tickCount;
                return true;
            }
            case TURN_LEFT -> {
                if (!pilot) return false;
                this.turnInput = 1.0f;
                this.lastTurnTick = tickCount;
                return true;
            }
            case TURN_RIGHT -> {
                if (!pilot) return false;
                this.turnInput = -1.0f;
                this.lastTurnTick = tickCount;
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------------ cannons

    public enum Side { PORT, STARBOARD, ALL }

    /** Elevation (degrees) the pilot's aim can add to a broadside: a little depression, a lot of lift for lobbing at targets above the deck. */
    public static final float MIN_ELEVATION_DEGREES = -10.0f;
    public static final float MAX_ELEVATION_DEGREES = 30.0f;

    /**
     * Fires every mounted cannon and returns how many fired. Each ball leaves along that cannon's outward {@link CannonBlock#FACING}, turned with the
     * ship's yaw and lifted by the gunner's pitch; the gunner's heading does not matter. No seat or cooldown check: see {@link #fireBroadside}.
     */
    public int fireCannons(Player gunner) {
        return fireSide(gunner, Side.ALL);
    }

    private int fireSide(Player gunner, Side side) {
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
            if (!voxel.state().is(ModBlocks.AIRSHIP_CANNON.get())) {
                continue;
            }
            Direction facing = voxel.state().hasProperty(CannonBlock.FACING) ? voxel.state().getValue(CannonBlock.FACING) : Direction.NORTH;
            if (side == Side.PORT && facing != Direction.WEST || side == Side.STARBOARD && facing != Direction.EAST) {
                continue;
            }
            // hull-local outward direction -> world, with the same yaw transform as the voxels themselves
            double hx = facing.getStepX() * cos - facing.getStepZ() * sin;
            double hz = facing.getStepX() * sin + facing.getStepZ() * cos;
            double wx = getX() + voxel.dx() * cos - voxel.dz() * sin + hx * 1.2;
            double wy = getY() + voxel.dy() + 0.5;
            double wz = getZ() + voxel.dx() * sin + voxel.dz() * cos + hz * 1.2;
            CannonballEntity ball = new CannonballEntity(level(), wx, wy, wz, this);
            ball.shoot(hx * flat, lift, hz * flat, 2.4f, 0.5f);
            level().addFreshEntity(ball);
            fired++;
            blast(wx, wy, wz);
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

    /** Fires one side if it has reloaded (each side reloads on its own for {@link ShipTuning#CANNON_COOLDOWN_TICKS} ticks). Returns how many cannons fired. */
    public int fireBroadside(Player gunner, Side side) {
        if (level().isClientSide || gunner.getVehicle() != this) {
            return 0;
        }
        long now = level().getGameTime();
        int fired = 0;
        boolean reloading = false;
        if (side != Side.STARBOARD) {
            if (now - lastPortFire >= ShipTuning.CANNON_COOLDOWN_TICKS) {
                int n = fireSide(gunner, Side.PORT);
                if (n > 0) {
                    lastPortFire = now;
                    fired += n;
                }
            } else {
                reloading = true;
            }
        }
        if (side != Side.PORT) {
            if (now - lastStarboardFire >= ShipTuning.CANNON_COOLDOWN_TICKS) {
                int n = fireSide(gunner, Side.STARBOARD);
                if (n > 0) {
                    lastStarboardFire = now;
                    fired += n;
                }
            } else {
                reloading = true;
            }
        }
        if (fired == 0 && reloading) {
            gunner.displayClientMessage(Component.translatable("message.airship.cannons_reloading"), true);
        }
        return fired;
    }

    /** Fire all broadsides (the key, left-click and right-click path). Only a rider of THIS ship may fire. Returns true when a salvo went out. */
    public boolean fireCannonsFrom(Player gunner) {
        return fireBroadside(gunner, Side.ALL) > 0;
    }

    // ------------------------------------------------------------------------------------------------ docking

    /** Snaps the heading to the nearest quarter turn and sets every block (with its block state and contents) back into the world. */
    public void dockToWorld() {
        if (level().isClientSide) {
            return;
        }
        int quarterTurns = Math.floorMod(Math.round(getYRot() / 90.0f), 4);
        setYRot(quarterTurns * 90.0f);
        BlockPos origin = new BlockPos(Mth.floor(getX()), Mth.floor(getY() + 0.5), Mth.floor(getZ()));
        Map<Integer, CompoundTag> blockEntities = new HashMap<>();
        ListTag beList = entityData.get(DATA_SHIP_GRID).getList("BlockEntities", Tag.TAG_COMPOUND);
        for (int i = 0; i < beList.size(); i++) {
            CompoundTag entry = beList.getCompound(i);
            blockEntities.put(pack(entry.getInt("X"), entry.getInt("Y"), entry.getInt("Z")), entry.getCompound("Data"));
        }
        Rotation rotation = Rotation.values()[quarterTurns];
        List<BlockPos> placed = new ArrayList<>(getVoxels().size());
        for (VoxelEntry voxel : getVoxels()) {
            int rx = voxel.dx();
            int rz = voxel.dz();
            for (int t = 0; t < quarterTurns; t++) {
                int tmp = rx;
                rx = -rz;
                rz = tmp;
            }
            BlockPos pos = origin.offset(rx, voxel.dy(), rz);
            level().setBlock(pos, voxel.state().rotate(rotation), ShipAssemblyCore.QUIET_FLAGS);
            CompoundTag be = blockEntities.get(pack(voxel.dx(), voxel.dy(), voxel.dz()));
            if (be != null) {
                BlockEntity entity = level().getBlockEntity(pos);
                if (entity != null) {
                    entity.loadWithComponents(be, level().registryAccess());
                }
            }
            placed.add(pos);
        }
        for (BlockPos pos : placed) {                                      // settle fence / bars / chain / stair shapes now that every neighbour is back
            BlockState state = level().getBlockState(pos);
            BlockState updated = Block.updateFromNeighbourShapes(state, level(), pos);
            if (updated != state && !updated.isAir()) {                   // connect shapes only: never delete a block the ship carried
                level().setBlock(pos, updated, Block.UPDATE_ALL);
            }
        }
        dismountAllowed = true;
        ejectPassengers();
        discard();
    }

    // ------------------------------------------------------------------------------------------------ clicking the ship

    /** The hull voxel a player is looking at (a short ray march through the voxels' collision boxes), or null. */
    @Nullable
    public VoxelEntry voxelLookedAt(Player player) {
        Grid g = grid();
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        double a = Math.toRadians(getYRot());
        double cos = Math.cos(a);
        double sin = Math.sin(a);
        Map<Integer, VoxelEntry> byCell = new HashMap<>();
        for (VoxelEntry v : g.voxels) {
            byCell.put(pack(v.dx(), v.dy(), v.dz()), v);
        }
        Integer insideCell = null;                                        // a voxel the eye is already inside (clipped into a barrel on the moving deck)
        for (double t = 0.0; t <= 6.0; t += 0.05) {
            Vec3 p = eye.add(look.scale(t)).subtract(position());
            double lx = p.x * cos + p.z * sin;
            double lz = -p.x * sin + p.z * cos;
            int ix = Mth.floor(lx + 0.5);
            int iz = Mth.floor(lz + 0.5);
            int iy = Mth.floor(p.y);
            int key = pack(ix, iy, iz);
            if (t == 0.0) {
                insideCell = key;
            }
            if (insideCell != null && key == insideCell) {
                continue;                                                 // never the block you are standing in: look past it
            }
            insideCell = null;
            VoxelEntry voxel = byCell.get(key);
            if (voxel != null) {
                for (AABB box : g.collision.getOrDefault(pack(ix, iy, iz), List.of())) {
                    if (lx >= ix - 0.5 + box.minX && lx <= ix - 0.5 + box.maxX && p.y >= iy + box.minY && p.y <= iy + box.maxY
                            && lz >= iz - 0.5 + box.minZ && lz <= iz - 0.5 + box.maxZ) {
                        return voxel;
                    }
                }
            }
        }
        return null;
    }

    @Override
    public InteractionResult interactAt(Player player, Vec3 hit, InteractionHand hand) {
        if (player.isShiftKeyDown()) {
            return InteractionResult.PASS;                      // shift-click docks, see interact()
        }
        VoxelEntry voxel = voxelLookedAt(player);
        if (voxel == null) {
            return InteractionResult.PASS;
        }
        if (voxel.state().is(ModBlocks.CREW_SEAT.get())) {
            if (!level().isClientSide) {
                seatPassenger(player, new Vec3(voxel.dx(), voxel.dy() + 0.4, voxel.dz()));
            }
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        if (voxel.state().is(ModBlocks.HELM.get()) && (getPilot() == null || isPilot(player))) {
            if (level().isClientSide) {
                ClientHooks.openHelmScreen();                  // standing on the deck or seated at the wheel: right-click the Helm = the Helm menu
            } else {
                boardAsPilot(player);
            }
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!level().isClientSide) {
            if (player.isShiftKeyDown()) {
                dockToWorld();
            } else if (player.getVehicle() == this) {
                fireCannonsFrom(player);
            } else if (!player.isPassenger()) {
                if (getPilot() == null) {
                    boardAsPilot(player);
                } else {
                    seatPassenger(player, PASSENGER_SEAT);
                }
            }
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    // ------------------------------------------------------------------------------------------------ persistence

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
            entityData.set(DATA_SHIP_GRID, tag.getCompound("ShipGrid"));
        }
        entityData.set(DATA_CRUISE, tag.getBoolean("Cruise"));
        entityData.set(DATA_LEVEL_HOLD, !tag.contains("LevelHold") || tag.getBoolean("LevelHold"));
        damaged.clear();
        ListTag saved = tag.getList("Damaged", Tag.TAG_COMPOUND);
        for (int i = 0; i < saved.size(); i++) {
            CompoundTag d = saved.getCompound(i);
            damaged.add(new DamagedVoxel(d.getInt("X"), d.getInt("Y"), d.getInt("Z"), d.getCompound("State"), d.contains("Be") ? d.getCompound("Be") : null));
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("ShipGrid", entityData.get(DATA_SHIP_GRID));
        tag.putBoolean("Cruise", isCruising());
        tag.putBoolean("LevelHold", isLevelHold());
        ListTag savedDamage = new ListTag();
        for (DamagedVoxel d : damaged) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("X", d.dx());
            entry.putInt("Y", d.dy());
            entry.putInt("Z", d.dz());
            entry.put("State", d.stateTag());
            if (d.blockEntity() != null) {
                entry.put("Be", d.blockEntity());
            }
            savedDamage.add(entry);
        }
        tag.put("Damaged", savedDamage);
    }
}
