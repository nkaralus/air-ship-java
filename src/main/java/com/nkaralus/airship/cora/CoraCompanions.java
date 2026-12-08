package com.nkaralus.airship.cora;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Server-side rules for a player's Cora. Each player has at most one Cora at a time, either the drone ({@link CoraBotEntity}) or the hologram
 * ({@link CoraHologramEntity}) on an emitter; summon, dock and follow move her between the two and never duplicate her.
 */
public final class CoraCompanions {
    /** How far from the player {@code /cora dock} looks for a Forge Holo Emitter. */
    public static final int DOCK_RADIUS = 8;
    /** How far from the player her current body is searched for (summon / dock / follow). */
    public static final double FIND_RADIUS = 96.0;

    /** What happened, for the chat / action-bar line. */
    public record Result(boolean ok, String message) {}

    private CoraCompanions() {}

    // ------------------------------------------------------------------------------------------------ finding her

    @Nullable
    public static CoraBotEntity findDrone(Level level, Player owner) {
        return nearestOwned(level, owner, CoraBotEntity.class, CoraBotEntity::getOwnerId);
    }

    @Nullable
    public static CoraHologramEntity findHologram(Level level, Player owner) {
        return nearestOwned(level, owner, CoraHologramEntity.class, CoraHologramEntity::getOwnerId);
    }

    private static <T extends net.minecraft.world.entity.Entity> T nearestOwned(Level level, Player owner, Class<T> type, java.util.function.Function<T, UUID> ownerOf) {
        AABB box = owner.getBoundingBox().inflate(FIND_RADIUS);
        List<T> found = level.getEntitiesOfClass(type, box, e -> owner.getUUID().equals(ownerOf.apply(e)));
        return found.stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(owner))).orElse(null);
    }

    /** The nearest Forge Holo Emitter within {@link #DOCK_RADIUS} blocks of a position, or null. */
    @Nullable
    public static BlockPos nearestEmitter(Level level, BlockPos center) {
        return nearestEmitter(level, center, DOCK_RADIUS);
    }

    /** The nearest Forge Holo Emitter within {@code radius} blocks (keep it modest: every block in the cube is looked at), or null. */
    @Nullable
    public static BlockPos nearestEmitter(Level level, BlockPos center, int radius) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
            if (level.getBlockState(pos).is(CoraRegistry.HOLO_EMITTER.get())) {
                double d = pos.distSqr(center);
                if (d < bestDist) {
                    bestDist = d;
                    best = pos.immutable();
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------------------------------------ summon / dock / follow

    /** Wakes the player's Cora as a drone beside them, or calls an awake drone back. A docked hologram is left alone (use follow). */
    public static Result summon(Player player) {
        Level level = player.level();
        if (findHologram(level, player) != null) {
            return new Result(false, "I'm docked at an emitter. Say /cora follow and I'll come to you.");
        }
        CoraBotEntity drone = findDrone(level, player);
        Vec3 spot = CoraBotEntity.orbitTarget(player.position(), 0.0f, 0);
        if (drone != null) {
            drone.setOwner(player);
            drone.setPos(spot.x, spot.y, spot.z);
            return new Result(true, "Right here.");
        }
        spawnDrone(level, player, spot);
        return new Result(true, "Online. Hello, Captain.");
    }

    /** Snaps the drone into the nearest emitter and projects the hologram there. The drone must be awake and an emitter within reach. */
    public static Result dock(Player player) {
        Level level = player.level();
        if (findHologram(level, player) != null) {
            return new Result(false, "Already docked.");
        }
        CoraBotEntity drone = findDrone(level, player);
        if (drone == null) {
            return new Result(false, "I'm not awake. Use a Cora Drone Core or /cora spawn first.");
        }
        BlockPos emitter = nearestEmitter(level, player.blockPosition());
        if (emitter == null) {
            return new Result(false, "No Forge Holo Emitter within " + DOCK_RADIUS + " blocks.");
        }
        if (occupant(level, emitter) != null) {
            return new Result(false, "That emitter is already projecting someone.");
        }
        CoraHologramEntity holo = CoraRegistry.CORA_HOLOGRAM.get().create(level);
        if (holo == null) {
            return new Result(false, "The emitter would not take me.");
        }
        holo.bind(emitter, player.getUUID());
        holo.setItemSlot(EquipmentSlot.MAINHAND, drone.getMainHandItem().copy());     // what she holds goes with her into the projection
        holo.getState().setMood(drone.getState().getMood() == CoraStateMachine.Mood.IDLE_SMILE ? CoraStateMachine.Mood.FOCUSED_SCAN : drone.getState().getMood(), 100);
        level.addFreshEntity(holo);
        drone.discard();
        setActive(level, emitter, true);
        return new Result(true, "Docked in Hologram Form.");
    }

    /** Folds the hologram away and sends the drone back to orbit the player. */
    public static Result follow(Player player) {
        Level level = player.level();
        CoraHologramEntity holo = findHologram(level, player);
        if (holo == null) {
            if (findDrone(level, player) != null) {
                summon(player);
                return new Result(true, "Following in Drone Form.");
            }
            return new Result(false, "I'm not awake. Use a Cora Drone Core or /cora spawn first.");
        }
        CoraBotEntity drone = undock(holo);
        if (drone != null) {
            drone.setOwner(player);
        }
        return new Result(drone != null, drone != null ? "Following in Drone Form." : "I could not leave the emitter.");
    }

    /** The emitter's projector is gone: the hologram becomes the drone where it stood (its owner is found again by UUID). */
    public static void collapseToDrone(CoraHologramEntity holo) {
        undock(holo);
    }

    @Nullable
    private static CoraBotEntity undock(CoraHologramEntity holo) {
        Level level = holo.level();
        BlockPos emitter = holo.getEmitterPos();
        Vec3 at = holo.position().add(0.0, 1.0, 0.0);
        CoraBotEntity drone = CoraRegistry.CORA_BOT.get().create(level);
        if (drone == null) {
            return null;
        }
        drone.moveTo(at.x, at.y, at.z, holo.getYRot(), 0.0f);
        drone.setItemSlot(EquipmentSlot.MAINHAND, holo.getMainHandItem().copy());     // ...and back out again: the item is never lost to a form change
        drone.getState().onEvent("cora_follow");
        if (holo.getOwnerId() != null) {
            Player owner = level.getPlayerByUUID(holo.getOwnerId());
            if (owner != null) {
                drone.setOwner(owner);
            } else {
                drone.setOwnerId(holo.getOwnerId());
            }
        }
        level.addFreshEntity(drone);
        holo.discard();
        if (emitter != null) {
            setActive(level, emitter, false);
        }
        return drone;
    }

    @Nullable
    private static CoraHologramEntity occupant(Level level, BlockPos emitter) {
        List<CoraHologramEntity> holos = level.getEntitiesOfClass(CoraHologramEntity.class, new AABB(emitter).inflate(0.5, 2.0, 0.5),
                h -> emitter.equals(h.getEmitterPos()));
        return holos.isEmpty() ? null : holos.get(0);
    }

    private static CoraBotEntity spawnDrone(Level level, Player player, Vec3 spot) {
        CoraBotEntity drone = CoraRegistry.CORA_BOT.get().create(level);
        if (drone == null) {
            throw new IllegalStateException("cora_bot entity type could not create an entity");
        }
        drone.moveTo(spot.x, spot.y, spot.z, player.getYRot(), 0.0f);
        drone.setOwner(player);
        drone.getState().onEvent("cora_follow");
        level.addFreshEntity(drone);
        return drone;
    }

    private static void setActive(Level level, BlockPos emitter, boolean active) {
        BlockState state = level.getBlockState(emitter);
        if (state.is(CoraRegistry.HOLO_EMITTER.get()) && state.getValue(ForgeHoloEmitterBlock.ACTIVE) != active) {
            level.setBlock(emitter, state.setValue(ForgeHoloEmitterBlock.ACTIVE, active), Block.UPDATE_ALL);
        }
    }
}
