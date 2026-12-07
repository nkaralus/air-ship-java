package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.entity.CannonballEntity;
import com.nkaralus.airship.item.ShipKitItem.ShipClass;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.network.FireCannonsPayload;
import com.nkaralus.airship.registry.ModItems;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import com.nkaralus.airship.ship.ShipTuning;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityInvulnerabilityCheckEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Headless in-engine suite for the airship mod. Runs under {@code ./gradlew runGameTestServer} (the build enables it with
 * {@code -Dneoforge.enabledGameTestNamespaces=airship}); a failed required test fails the Gradle task and java_gradle_gate files it as a PROB-###.
 *
 * Every test drives the real code paths (kit item {@code use}, helm {@code useWithoutItem}, {@code AirshipEntity.tick / fireCannons / dockToWorld})
 * and asserts against numbers derived independently here from the documented rules, never from the code under test.
 */
@GameTestHolder(AirshipMod.MOD_ID)
@PrefixGameTestTemplate(false)
public class AirshipGameTests {
    /** data/airship/structure/empty.nbt: an empty 48 x 32 x 56 test volume. */
    private static final String EMPTY = "empty";
    /** Deck layer, well clear of the ground so a hull never touches terrain (the flood fill would capture it). */
    private static final int DECK_Y = 8;

    // ------------------------------------------------------------------------------------------------ rigs and helpers

    private record Rig(ShipClass shipClass, BlockPos center, BlockPos helm, Player player) {}

    private static Item kitItem(ShipClass shipClass) {
        return switch (shipClass) {
            case FIGHTER -> ModItems.FIGHTER_KIT.get();
            case CORVETTE -> ModItems.CORVETTE_KIT.get();
            case FRIGATE -> ModItems.FRIGATE_KIT.get();
        };
    }

    /** Deploys a kit exactly as a player does: stands a creative mock player facing south and uses the kit item. Positions are test-relative. */
    private static Rig deployKit(GameTestHelper helper, ShipClass shipClass, int cx, int cz) {
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 stand = helper.absoluteVec(new Vec3(cx + 0.5, DECK_Y - 1, cz - (shipClass.halfLength() + 4) + 0.5));
        player.moveTo(stand.x, stand.y, stand.z, 0.0f, 0.0f);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(kitItem(shipClass)));
        InteractionResultHolder<ItemStack> result = kitItem(shipClass).use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
        helper.assertTrue(result.getResult().consumesAction(), shipClass + " kit use() did not succeed");
        BlockPos center = new BlockPos(cx, DECK_Y, cz);
        return new Rig(shipClass, center, center.above(), player);
    }

    private static Map<Block, Integer> countBlocks(GameTestHelper helper, Rig rig) {
        ShipClass c = rig.shipClass();
        Map<Block, Integer> counts = new HashMap<>();
        for (int dx = -c.halfWidth() - 1; dx <= c.halfWidth() + 1; dx++) {
            for (int dy = -1; dy <= c.balloonHeight() + 1; dy++) {
                for (int dz = -c.halfLength() - 1; dz <= c.halfLength() + 1; dz++) {
                    BlockState state = helper.getBlockState(rig.center().offset(dx, dy, dz));
                    if (!state.isAir()) {
                        counts.merge(state.getBlock(), 1, Integer::sum);
                    }
                }
            }
        }
        return counts;
    }

    private static int total(Map<Block, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static int count(Map<Block, Integer> counts, Block block) {
        return counts.getOrDefault(block, 0);
    }

    /** Block counts the kit must produce, derived from the published hull dimensions (deck, rail, bridge, stern thrusters, broadside cannons, balloon, rigging posts). */
    private static int expectedPlanks(ShipClass c) {
        return (2 * c.halfWidth() + 1) * (2 * c.halfLength() + 1);
    }

    private static int expectedBalloons(ShipClass c) {
        return (2 * c.halfWidth() + 1) * (2 * c.halfLength() - 1);
    }

    private static int expectedThrusters(ShipClass c) {
        return c.halfWidth() >= 2 ? 3 : 1;
    }

    private static int expectedFences(ShipClass c) {
        int ring = (2 * c.halfWidth() + 1) * (2 * c.halfLength() + 1) - (2 * c.halfWidth() - 1) * (2 * c.halfLength() - 1);
        return ring - expectedThrusters(c) - 2 + 4 * (c.balloonHeight() - 2);   // thrusters and cannons replace rail fences; posts add 4 per extra layer
    }

    private static int expectedTotal(ShipClass c) {
        return expectedPlanks(c) + expectedFences(c) + 1 + expectedThrusters(c) + 2 + expectedBalloons(c);
    }

    private static void assertHull(GameTestHelper helper, Rig rig) {
        ShipClass c = rig.shipClass();
        Map<Block, Integer> counts = countBlocks(helper, rig);
        String who = c.name();
        helper.assertTrue(helper.getBlockState(rig.helm()).is(ModBlocks.HELM.get()), who + ": airship:helm missing at the bridge");
        helper.assertTrue(count(counts, ModBlocks.HELM.get()) == 1, who + ": expected exactly 1 helm, found " + count(counts, ModBlocks.HELM.get()));
        helper.assertTrue(count(counts, Blocks.OAK_PLANKS) == expectedPlanks(c), who + ": deck planks " + count(counts, Blocks.OAK_PLANKS) + " != " + expectedPlanks(c));
        helper.assertTrue(count(counts, ModBlocks.BALLOON_BLOCK.get()) == expectedBalloons(c), who + ": balloon blocks " + count(counts, ModBlocks.BALLOON_BLOCK.get()) + " != " + expectedBalloons(c));
        helper.assertTrue(count(counts, ModBlocks.STEAM_THRUSTER.get()) == expectedThrusters(c), who + ": thrusters " + count(counts, ModBlocks.STEAM_THRUSTER.get()) + " != " + expectedThrusters(c));
        helper.assertTrue(count(counts, ModBlocks.CANNON.get()) == 2, who + ": cannons " + count(counts, ModBlocks.CANNON.get()) + " != 2");
        helper.assertTrue(count(counts, Blocks.OAK_FENCE) == expectedFences(c), who + ": fences " + count(counts, Blocks.OAK_FENCE) + " != " + expectedFences(c));
        helper.assertTrue(total(counts) == expectedTotal(c), who + ": total blocks " + total(counts) + " != " + expectedTotal(c));
        // connected helm: the flood fill from the helm must reach every single block of the hull
        ShipAssemblyCore.AssemblyResult fill = ShipAssemblyCore.captureStructure(helper.getLevel(), helper.absolutePos(rig.helm()), 3000);
        helper.assertTrue(fill.blocks().size() == total(counts), who + ": helm is connected to " + fill.blocks().size() + " of " + total(counts) + " hull blocks");
    }

    /** Activates the helm like a player (BlockState.useWithoutItem -> HelmBlock) and returns the single ship that appears. */
    private static AirshipEntity activateHelm(GameTestHelper helper, Rig rig) {
        BlockPos abs = helper.absolutePos(rig.helm());
        BlockState state = helper.getLevel().getBlockState(abs);
        state.useWithoutItem(helper.getLevel(), rig.player(), new BlockHitResult(Vec3.atCenterOf(abs), Direction.UP, abs, false));
        List<AirshipEntity> ships = helper.getLevel().getEntitiesOfClass(AirshipEntity.class, helper.getBounds());
        helper.assertTrue(ships.size() == 1, "helm activation produced " + ships.size() + " AirshipEntity, expected 1");
        return ships.get(0);
    }

    private static Map<Block, Integer> voxelCounts(AirshipEntity ship) {
        Map<Block, Integer> counts = new HashMap<>();
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            counts.merge(v.state().getBlock(), 1, Integer::sum);
        }
        return counts;
    }

    private static Vec3 rel(GameTestHelper helper, Entity entity) {
        return helper.relativeVec(entity.position());
    }

    // ------------------------------------------------------------------------------------------------ 1. kits build valid hulls

    private static void kitBuildsValidHull(GameTestHelper helper, ShipClass shipClass) {
        assertHull(helper, deployKit(helper, shipClass, 24, 14));
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void fighterKitBuildsValidHull(GameTestHelper helper) {
        kitBuildsValidHull(helper, ShipClass.FIGHTER);
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void corvetteKitBuildsValidHull(GameTestHelper helper) {
        kitBuildsValidHull(helper, ShipClass.CORVETTE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void frigateKitBuildsValidHull(GameTestHelper helper) {
        kitBuildsValidHull(helper, ShipClass.FRIGATE);
    }

    // ------------------------------------------------------------------------------------------------ 2. helm assembles ONE entity with every block

    private static void helmAssemblesSingleEntity(GameTestHelper helper, ShipClass shipClass) {
        Rig rig = deployKit(helper, shipClass, 24, 14);
        int before = total(countBlocks(helper, rig));
        AirshipEntity ship = activateHelm(helper, rig);

        List<Entity> everything = helper.getLevel().getEntities((Entity) null, helper.getBounds(), e -> !(e instanceof Player));
        helper.assertTrue(everything.size() == 1, shipClass + ": " + everything.size() + " entities in the test volume, expected exactly 1 (no per-block entities)");
        helper.assertTrue(ship.getVoxels().size() == before, shipClass + ": ship captured " + ship.getVoxels().size() + " of " + before + " hull blocks");
        Map<Block, Integer> v = voxelCounts(ship);
        helper.assertTrue(count(v, Blocks.OAK_PLANKS) == expectedPlanks(shipClass), shipClass + ": captured planks " + count(v, Blocks.OAK_PLANKS));
        helper.assertTrue(count(v, ModBlocks.BALLOON_BLOCK.get()) == expectedBalloons(shipClass), shipClass + ": captured balloon blocks " + count(v, ModBlocks.BALLOON_BLOCK.get()));
        helper.assertTrue(count(v, ModBlocks.STEAM_THRUSTER.get()) == expectedThrusters(shipClass), shipClass + ": captured thrusters " + count(v, ModBlocks.STEAM_THRUSTER.get()));
        helper.assertTrue(count(v, ModBlocks.CANNON.get()) == 2, shipClass + ": captured cannons " + count(v, ModBlocks.CANNON.get()));
        helper.assertTrue(count(v, ModBlocks.HELM.get()) == 1, shipClass + ": captured helms " + count(v, ModBlocks.HELM.get()));
        helper.assertTrue(total(countBlocks(helper, rig)) == 0, shipClass + ": hull blocks were left behind in the world");
        helper.assertTrue(ship.getControllingPassenger() == rig.player(), shipClass + ": the activating player is not at the helm");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void fighterHelmAssemblesSingleEntity(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.FIGHTER);
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void corvetteHelmAssemblesSingleEntity(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.CORVETTE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void frigateHelmAssemblesSingleEntity(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.FRIGATE);
    }

    // ------------------------------------------------------------------------------------------------ 3. flight: bow-forward heading, class top speeds, turning

    /** The pilot's held keys. A real client re-sends its input every tick, whereas a riding player's input decays by 0.98 per tick on its own. */
    private static void holdInput(Player pilot, float forward, float strafeLeft) {
        pilot.zza = forward;
        pilot.xxa = strafeLeft;
    }

    /** Intended top speeds, written out here as the design numbers (m/s) rather than read from ShipTuning: Fighter 22, Corvette 18, Frigate 14. */
    private static double topSpeedBlocksPerTick(ShipClass shipClass) {
        return switch (shipClass) {
            case FIGHTER -> 22.0 / 20.0;
            case CORVETTE -> 18.0 / 20.0;
            case FRIGATE -> 14.0 / 20.0;
        };
    }

    /** One tick of v = v * 0.94 + thrust with thrust = top * (1 - 0.94): after n ticks of full input the speed is top * (1 - 0.94^n). */
    private static double speedAfter(double top, int n) {
        return top * (1.0 - Math.pow(0.94, n));
    }

    private static double distanceAfter(double top, int n) {
        double sum = 0;
        for (int k = 1; k <= n; k++) {
            sum += speedAfter(top, k);
        }
        return sum;
    }

    /** Flies a fighter with the given heading for 30 ticks and checks it travelled along (dirX, dirZ) at the modelled speed with no drift. */
    private static void flyAlong(GameTestHelper helper, float yaw, int cx, int cz, double dirX, double dirZ) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, cx, cz);
        AirshipEntity ship = activateHelm(helper, rig);
        ship.setYRot(yaw);
        double top = topSpeedBlocksPerTick(ShipClass.FIGHTER);
        Vec3 start = ship.position();
        holdInput(rig.player(), 1.0f, 0.0f);
        List<Vec3> trail = new ArrayList<>();
        helper.startSequence()
                .thenExecuteFor(30, () -> {
                    holdInput(rig.player(), 1.0f, 0.0f);
                    trail.add(ship.position());
                })
                .thenExecute(() -> {
                    int n = ship.tickCount;
                    helper.assertTrue(n >= 28, "ship only ticked " + n + " times in 30 ticks");
                    double last = trail.get(trail.size() - 1).distanceTo(trail.get(trail.size() - 2));
                    double want = speedAfter(top, n);
                    helper.assertTrue(Math.abs(last - want) <= want * 0.03, String.format("speed %.4f b/t after %d ticks, expected %.4f (stalled or dragged)", last, n, want));
                    for (int i = 2; i < trail.size(); i++) {
                        double prev = trail.get(i - 1).distanceTo(trail.get(i - 2));
                        double cur = trail.get(i).distanceTo(trail.get(i - 1));
                        helper.assertTrue(cur >= prev - 1.0e-9, String.format("speed dipped from %.4f to %.4f at sample %d: ship stalled", prev, cur, i));
                    }
                    Vec3 moved = ship.position().subtract(start);
                    double along = moved.x * dirX + moved.z * dirZ;
                    double side = Math.abs(moved.x * dirZ - moved.z * dirX);
                    double wantDist = distanceAfter(top, n);
                    helper.assertTrue(along > 0, "ship flew backwards along its heading: " + moved);
                    helper.assertTrue(Math.abs(along - wantDist) <= wantDist * 0.03, String.format("moved %.3f blocks forward, expected %.3f", along, wantDist));
                    helper.assertTrue(side < 1.0e-6 && Math.abs(moved.y) < 1.0e-6, "ship drifted sideways/vertically: " + moved);
                    helper.assertTrue(ship.getYRot() == yaw, "ship yawed without steering input");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void bowLeadsAtYawZeroAndSternThrustersTrail(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        int thrusterDz = 0;
        int thrusters = 0;
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            if (v.state().is(ModBlocks.STEAM_THRUSTER.get())) {
                thrusterDz += v.dz();
                thrusters++;
            }
        }
        helper.assertTrue(thrusters > 0 && thrusterDz > 0, "the steam thrusters must sit at the stern (+Z) of the hull");
        final int sternSide = thrusterDz;
        holdInput(rig.player(), 1.0f, 0.0f);
        Vec3 start = ship.position();
        helper.startSequence()
                .thenExecuteFor(20, () -> holdInput(rig.player(), 1.0f, 0.0f))
                .thenExecute(() -> {
                    Vec3 moved = ship.position().subtract(start);
                    helper.assertTrue(moved.z < -1.0, "yaw 0 must fly the bow (-Z) first, but the ship moved " + moved);
                    helper.assertTrue(moved.z * sternSide < 0, "the ship is flying stern-first: it moves toward the thrusters");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void forwardThrustAtYawZeroFliesNorthAtExpectedSpeed(GameTestHelper helper) {
        flyAlong(helper, 0.0f, 24, 40, 0.0, -1.0);
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void forwardThrustAtYawNinetyFliesEastAtExpectedSpeed(GameTestHelper helper) {
        flyAlong(helper, 90.0f, 12, 28, 1.0, 0.0);
    }

    /** Holds full thrust for 150 ticks (re-centring the ship every 20 so it stays inside loaded chunks) and checks the terminal speed. */
    private static void reachesTopSpeed(GameTestHelper helper, ShipClass shipClass) {
        Rig rig = deployKit(helper, shipClass, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        double top = topSpeedBlocksPerTick(shipClass);
        Vec3 home = ship.position();
        double[] peak = {0.0};
        double[] at20 = {0.0};
        double[] at45 = {0.0};
        holdInput(rig.player(), 1.0f, 0.0f);
        helper.startSequence()
                .thenExecuteFor(150, () -> {
                    holdInput(rig.player(), 1.0f, 0.0f);
                    double speed = ship.getDeltaMovement().horizontalDistance();
                    peak[0] = Math.max(peak[0], speed);
                    if (ship.tickCount == 20) {
                        at20[0] = speed;
                    }
                    if (ship.tickCount == 45) {
                        at45[0] = speed;
                    }
                    if (ship.tickCount % 20 == 0) {
                        ship.setPos(home);
                    }
                })
                .thenExecute(() -> {
                    double last = ship.getDeltaMovement().horizontalDistance();
                    String who = shipClass.name();
                    helper.assertTrue(ship.getTier().name().equals(shipClass.name()), who + " was classed as " + ship.getTier());
                    helper.assertTrue(Math.abs(last - top) <= top * 0.01, String.format("%s settled at %.2f m/s, design top speed %.2f m/s", who, last * 20, top * 20));
                    helper.assertTrue(peak[0] <= top * 1.001, String.format("%s overshot its top speed: %.2f m/s > %.2f m/s", who, peak[0] * 20, top * 20));
                    helper.assertTrue(at20[0] >= top * 0.60, String.format("%s accelerates too slowly: %.2f m/s after 1 s (top %.2f)", who, at20[0] * 20, top * 20));
                    helper.assertTrue(at45[0] >= top * 0.90, String.format("%s accelerates too slowly: %.2f m/s after 2.25 s (top %.2f)", who, at45[0] * 20, top * 20));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 260)
    public static void fighterReachesTwentyTwoMetresPerSecond(GameTestHelper helper) {
        reachesTopSpeed(helper, ShipClass.FIGHTER);
    }

    @GameTest(template = EMPTY, timeoutTicks = 260)
    public static void corvetteReachesEighteenMetresPerSecond(GameTestHelper helper) {
        reachesTopSpeed(helper, ShipClass.CORVETTE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 260)
    public static void frigateReachesFourteenMetresPerSecond(GameTestHelper helper) {
        reachesTopSpeed(helper, ShipClass.FRIGATE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void steeringTurnsCrisplyInTheRightDirection(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        float[] yaw = {0.0f};
        int[] tick = {0};
        helper.startSequence()
                .thenExecute(() -> {
                    holdInput(rig.player(), 0.0f, 1.0f);                 // left
                    yaw[0] = ship.getYRot();
                    tick[0] = ship.tickCount;
                })
                .thenExecuteFor(10, () -> holdInput(rig.player(), 0.0f, 1.0f))
                .thenExecute(() -> {
                    int ticks = ship.tickCount - tick[0];
                    float turned = ship.getYRot() - yaw[0];
                    helper.assertTrue(ticks >= 9 && turned < 0, "left steering must decrease yaw, turned " + turned);
                    helper.assertTrue(Math.abs(turned / ticks + 3.5f) < 0.01f, String.format("turn rate %.2f deg/tick, expected 3.5", turned / ticks));
                    holdInput(rig.player(), 0.0f, -1.0f);                // right
                    yaw[0] = ship.getYRot();
                    tick[0] = ship.tickCount;
                })
                .thenExecuteFor(10, () -> holdInput(rig.player(), 0.0f, -1.0f))
                .thenExecute(() -> {
                    int ticks = ship.tickCount - tick[0];
                    float turned = ship.getYRot() - yaw[0];
                    helper.assertTrue(ticks >= 9 && turned > 0, "right steering must increase yaw, turned " + turned);
                    helper.assertTrue(Math.abs(turned / ticks - 3.5f) < 0.01f, String.format("turn rate %.2f deg/tick, expected 3.5", turned / ticks));
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 4. passenger carried on the deck

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void passengerOnDeckStaysCarriedMidFlight(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.CORVETTE, 24, 44);
        AirshipEntity ship = activateHelm(helper, rig);
        holdInput(rig.player(), 1.0f, 0.0f);
        // an interior deck plank (dx=0, dz=-3): the deck top is the ship origin height
        Pig pig = helper.spawnWithNoFreeWill(EntityType.PIG, rel(helper, ship).add(0.0, 0.0, -3.0));
        Vec3 offset = pig.position().subtract(ship.position());
        Vec3 shipStart = ship.position();
        helper.startSequence()
                .thenExecuteFor(40, () -> {
                    holdInput(rig.player(), 1.0f, 0.0f);
                    double drop = ship.getY() - pig.getY();
                    helper.assertTrue(drop < 0.3, String.format("passenger sank %.2f below the deck at tick %d: it is falling through", drop, ship.tickCount));
                })
                .thenExecute(() -> {
                    helper.assertTrue(ship.position().subtract(shipStart).z < -5.0, "ship did not fly bow-first (-Z): the test would prove nothing");
                    helper.assertTrue(pig.isAlive(), "passenger died");
                    Vec3 now = pig.position().subtract(ship.position());
                    helper.assertTrue(now.distanceTo(offset) < 0.35, String.format("passenger drifted off its deck spot by %.2f blocks (offset %s -> %s)", now.distanceTo(offset), offset, now));
                    helper.assertTrue(Math.abs(pig.getY() - ship.getY()) < 0.15, String.format("passenger height %.2f vs deck %.2f", pig.getY(), ship.getY()));
                    // onGround is recomputed by the passenger's own tick (the deck is an entity, not a block), so assert what matters: no accumulated fall = no fall damage
                    helper.assertTrue(pig.fallDistance < 0.5f, "passenger accumulated " + pig.fallDistance + " blocks of fall distance while standing on the deck");
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 5. cannons

    private static void wall(GameTestHelper helper, int zRel, int centerX, int y) {
        for (int x = centerX - 5; x <= centerX + 5; x++) {
            for (int dy = -3; dy <= 3; dy++) {
                helper.setBlock(new BlockPos(x, y + dy, zRel), Blocks.STONE);
            }
        }
    }

    private static void wallX(GameTestHelper helper, int xRel, int centerZ, int y) {
        for (int z = centerZ - 5; z <= centerZ + 5; z++) {
            for (int dy = -3; dy <= 3; dy++) {
                helper.setBlock(new BlockPos(xRel, y + dy, z), Blocks.STONE);
            }
        }
    }

    /** Fires a hovering fighter's broadside at the given hull yaw and pilot pitch, and checks both balls fly out sideways (port and starboard) with zero self-damage. */
    private static void broadside(GameTestHelper helper, float yaw, float pitch, double starX, double starZ) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 24);
        AirshipEntity ship = activateHelm(helper, rig);
        rig.player().stopRiding();                                    // no pilot: the ship hangs still on its balloon lift
        ship.setYRot(yaw);
        Player gunner = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 stand = ship.position().add(0.0, 0.0, -2.0);
        gunner.moveTo(stand.x, stand.y, stand.z, 0.0f, pitch);        // always looks due south: the aim heading must not matter, only the pitch
        wall(helper, 4, 24, DECK_Y);
        wall(helper, 44, 24, DECK_Y);
        wallX(helper, 4, 24, DECK_Y);
        wallX(helper, 44, 24, DECK_Y);

        AtomicInteger shipDamageChecks = new AtomicInteger();
        Consumer<EntityInvulnerabilityCheckEvent> spy = event -> {
            if (event.getEntity() == ship) {
                shipDamageChecks.incrementAndGet();
            }
        };
        NeoForge.EVENT_BUS.addListener(spy);
        Vec3 shipPos = ship.position();
        int voxels = ship.getVoxels().size();
        List<CannonballEntity> fired = new ArrayList<>();
        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(balls(helper).isEmpty(), "cannonballs existed before firing");
                    helper.assertTrue(ship.fireCannons(gunner) == 2, "expected 2 cannons to fire");
                    fired.addAll(balls(helper));
                    helper.assertTrue(fired.size() == 2, "firing 2 ship cannons spawned " + fired.size() + " CannonballEntity");
                    for (CannonballEntity ball : fired) {
                        helper.assertTrue(ball.getOwner() == ship, "cannonball is not owned by the firing ship");
                        Vec3 out = ball.position().subtract(ship.position());
                        double side = out.x * starX + out.z * starZ;   // + = starboard, - = port
                        double along = Math.abs(out.x * starZ - out.z * starX);
                        helper.assertTrue(Math.abs(side) > 2.0, "cannonball is not out on a broadside: " + out);
                        helper.assertTrue(along < 0.1, "cannonball spawned fore or aft of its cannon (it must leave sideways): " + out);
                    }
                    helper.assertTrue(fired.stream().anyMatch(b -> (b.position().subtract(ship.position())).dot(new Vec3(starX, 0, starZ)) > 0), "no starboard shot");
                    helper.assertTrue(fired.stream().anyMatch(b -> (b.position().subtract(ship.position())).dot(new Vec3(starX, 0, starZ)) < 0), "no port shot");
                })
                .thenExecuteAfter(2, () -> {
                    for (CannonballEntity ball : fired) {
                        helper.assertTrue(ball.isAlive(), "cannonball died at the muzzle (hit its own ship?)");
                        Vec3 out = ball.position().subtract(ship.position());
                        helper.assertTrue(Math.abs(out.x * starX + out.z * starZ) > 3.6, "cannonball not clear of the hull after 2 ticks: " + out);
                        helper.assertTrue(Math.abs(out.x * starZ - out.z * starX) < 1.0, "cannonball veered off its broadside line: " + out);
                        helper.assertTrue(!ball.getBoundingBox().intersects(ship.getBoundingBox()), "cannonball still overlaps the ship");
                        if (pitch < -1.0f) {
                            helper.assertTrue(ball.getDeltaMovement().y > 0.1, "aiming up did not lift the shot: " + ball.getDeltaMovement());
                        }
                    }
                    helper.assertTrue(ship.isAlive() && ship.getVoxels().size() == voxels, "ship was damaged while its cannons fired");
                })
                .thenWaitUntil(() -> helper.assertTrue(fired.stream().noneMatch(Entity::isAlive), "cannonballs are still flying"))
                .thenExecute(() -> {
                    NeoForge.EVENT_BUS.unregister(spy);
                    helper.assertTrue(shipDamageChecks.get() == 0, "something tried to damage the owning AirshipEntity " + shipDamageChecks.get() + " time(s)");
                    helper.assertTrue(ship.isAlive() && !ship.isRemoved(), "owning AirshipEntity was destroyed");
                    helper.assertTrue(ship.getVoxels().size() == voxels, "ship lost hull blocks: " + ship.getVoxels().size() + " of " + voxels);
                    helper.assertTrue(ship.position().distanceTo(shipPos) < 0.05, "the ship was shoved by its own cannon fire: " + ship.position().subtract(shipPos));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 160)
    public static void cannonsFireBroadsideAtYawZero(GameTestHelper helper) {
        broadside(helper, 0.0f, 0.0f, 1.0, 0.0);      // yaw 0: bow north, starboard = east (+X), port = west (-X)
    }

    @GameTest(template = EMPTY, timeoutTicks = 160)
    public static void cannonsFireBroadsideAtYawNinetyFollowingTheHull(GameTestHelper helper) {
        broadside(helper, 90.0f, 0.0f, 0.0, 1.0);     // yaw 90: bow east, starboard = south (+Z), port = north (-Z)
    }

    @GameTest(template = EMPTY, timeoutTicks = 160)
    public static void pilotPitchElevatesTheBroadside(GameTestHelper helper) {
        broadside(helper, 0.0f, -20.0f, 1.0, 0.0);    // looking 20 degrees up lobs both shots upward
    }

    @GameTest(template = EMPTY, timeoutTicks = 40)
    public static void cannonFacingSurvivesCaptureAndDocking(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 24);
        AirshipEntity ship = activateHelm(helper, rig);
        java.util.Set<Direction> faces = new java.util.HashSet<>();
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            if (v.state().is(ModBlocks.CANNON.get())) {
                faces.add(v.state().getValue(CannonBlock.FACING));
            }
        }
        helper.assertTrue(faces.equals(java.util.Set.of(Direction.WEST, Direction.EAST)), "captured cannon facings were " + faces + ", expected port WEST and starboard EAST");
        ship.setYRot(90.0f);
        ship.dockToWorld();
        java.util.Set<Direction> docked = new java.util.HashSet<>();
        for (int x = 0; x < 48; x++) {
            for (int z = 0; z < 56; z++) {
                for (int y = DECK_Y - 2; y <= DECK_Y + 4; y++) {
                    var st = helper.getBlockState(new BlockPos(x, y, z));
                    if (st.is(ModBlocks.CANNON.get())) {
                        docked.add(st.getValue(CannonBlock.FACING));
                    }
                }
            }
        }
        helper.assertTrue(docked.equals(java.util.Set.of(Direction.NORTH, Direction.SOUTH)), "after a quarter-turn dock the cannons faced " + docked + ", expected NORTH and SOUTH");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 5b. player-triggered cannon firing

    private static List<CannonballEntity> balls(GameTestHelper helper) {
        return helper.getLevel().getEntitiesOfClass(CannonballEntity.class, helper.getBounds());
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void seatedPilotFiresCannonsWithCooldownAndNoSelfDamage(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 8);
        AirshipEntity ship = activateHelm(helper, rig);
        Player pilot = rig.player();
        pilot.setYRot(0.0f);
        pilot.setXRot(0.0f);                                           // look due south, level
        Player stranger = helper.makeMockPlayer(GameType.CREATIVE);    // not seated on the ship
        Vec3 away = ship.position().add(0.0, 0.0, -6.0);
        stranger.moveTo(away.x, away.y, away.z, 0.0f, 0.0f);
        wall(helper, 30, 24, DECK_Y);

        AtomicInteger hurtChecks = new AtomicInteger();
        Consumer<EntityInvulnerabilityCheckEvent> spy = event -> {
            if (event.getEntity() == ship || event.getEntity() == pilot) {
                hurtChecks.incrementAndGet();
            }
        };
        NeoForge.EVENT_BUS.addListener(spy);
        float pilotHealth = pilot.getHealth();
        Vec3 shipPos = ship.position();
        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(!FireCannonsPayload.fire(stranger), "a player who is not seated on the ship fired its cannons through the network path");
                    helper.assertTrue(balls(helper).isEmpty(), "an unseated player's request spawned cannonballs");
                    helper.assertTrue(ship.interact(pilot, InteractionHand.MAIN_HAND).consumesAction(), "right-clicking the ship as its pilot did nothing");
                    helper.assertTrue(balls(helper).size() == 2, "right-click fired " + balls(helper).size() + " cannonballs, expected 2 (one per cannon)");
                    for (CannonballEntity ball : balls(helper)) {
                        helper.assertTrue(ball.getOwner() == ship, "cannonball is not owned by the firing ship");
                    }
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(!FireCannonsPayload.fire(pilot), "the cooldown let a second salvo out after 5 ticks");
                    helper.assertTrue(!ship.fireCannonsFrom(pilot), "fireCannonsFrom ignored the cooldown");
                    ship.interact(pilot, InteractionHand.MAIN_HAND);
                    helper.assertTrue(balls(helper).size() <= 2, "right-click during the cooldown spawned extra cannonballs");
                })
                .thenWaitUntil(() -> helper.assertTrue(balls(helper).isEmpty(), "first salvo is still flying"))
                .thenWaitUntil(() -> helper.assertTrue(ship.tickCount >= ShipTuning.CANNON_COOLDOWN_TICKS + 10, "waiting out the cooldown"))
                .thenExecute(() -> {
                    helper.assertTrue(FireCannonsPayload.fire(pilot), "the fire key (network path) did not fire after the cooldown");
                    helper.assertTrue(balls(helper).size() == 2, "network salvo spawned " + balls(helper).size() + " cannonballs, expected 2");
                })
                .thenWaitUntil(() -> helper.assertTrue(balls(helper).isEmpty(), "second salvo is still flying"))
                .thenExecute(() -> {
                    NeoForge.EVENT_BUS.unregister(spy);
                    helper.assertTrue(hurtChecks.get() == 0, "something tried to damage the owning ship or its pilot " + hurtChecks.get() + " time(s)");
                    helper.assertTrue(pilot.getHealth() == pilotHealth, "the pilot took damage from the ship's own cannons");
                    helper.assertTrue(ship.isAlive() && ship.getVoxels().size() > 0, "owning AirshipEntity was damaged");
                    helper.assertTrue(ship.position().distanceTo(shipPos) < 0.05, "the ship was shoved by its own cannon fire");
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 5c. survival recipes

    @GameTest(template = EMPTY, timeoutTicks = 20)
    public static void everyAirshipItemHasASurvivalRecipe(GameTestHelper helper) {
        var manager = helper.getLevel().getServer().getRecipeManager();
        var registry = helper.getLevel().registryAccess();
        String[] names = {"helm", "balloon_block", "steam_thruster", "cannon", "assembler_wrench", "fighter_kit", "corvette_kit", "frigate_kit"};
        for (String name : names) {
            var id = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("airship", name);
            var holder = manager.byKey(id);
            helper.assertTrue(holder.isPresent(), "no loaded recipe airship:" + name + " (bad JSON or wrong data/airship/recipe path)");
            var recipe = holder.get().value();
            helper.assertTrue(recipe.getType() == net.minecraft.world.item.crafting.RecipeType.CRAFTING, name + " is not a crafting-table recipe");
            var result = recipe.getResultItem(registry);
            helper.assertTrue(!result.isEmpty() && net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(result.getItem()).equals(id),
                    name + " recipe yields " + result + " instead of airship:" + name);
            helper.assertTrue(recipe.getIngredients().stream().filter(i -> !i.isEmpty()).count() >= 4, name + " needs at least 4 real ingredients (blank grid cells are fine)");
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 6. docking

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void dockingSnapsToNinetyDegreesAndRestoresEveryBlock(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.CORVETTE, 24, 14);
        AirshipEntity ship = activateHelm(helper, rig);
        rig.player().stopRiding();
        List<AirshipEntity.VoxelEntry> voxels = List.copyOf(ship.getVoxels());
        helper.assertTrue(!voxels.isEmpty(), "ship has no voxels to restore");

        ship.setYRot(100.0f);                                                       // 10 degrees past a quarter turn: must snap to 90
        ship.setPos(ship.getX() + 0.3, ship.getY(), ship.getZ() + 0.2);              // and sit off-centre in its block
        BlockPos origin = ship.blockPosition();
        ship.dockToWorld();

        helper.assertTrue(ship.isRemoved(), "docking left the ship entity in the world");
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(AirshipEntity.class, helper.getBounds()).isEmpty(), "an AirshipEntity is still in the world after docking");
        helper.assertTrue(ship.getYRot() % 90.0f == 0.0f, "docking did not snap yaw to a multiple of 90, yaw is " + ship.getYRot());
        helper.assertTrue(ship.getYRot() == 90.0f, "yaw 100 must snap to 90, got " + ship.getYRot());

        ServerLevel level = helper.getLevel();
        Map<BlockPos, Block> expected = new HashMap<>();
        for (AirshipEntity.VoxelEntry v : voxels) {
            // a quarter turn maps local (dx, dz) to (-dz, dx)
            expected.put(origin.offset(-v.dz(), v.dy(), v.dx()), v.state().getBlock());
        }
        helper.assertTrue(expected.size() == voxels.size(), "two voxels were restored onto the same block");
        for (Map.Entry<BlockPos, Block> e : expected.entrySet()) {
            BlockState actual = level.getBlockState(e.getKey());
            helper.assertTrue(actual.is(e.getValue()), "docking restored " + actual.getBlock() + " at " + helper.relativePos(e.getKey()) + ", expected " + e.getValue());
        }
        int restored = 0;
        ShipClass c = ShipClass.CORVETTE;
        int reach = Math.max(c.halfLength(), c.halfWidth()) + 2;
        for (int x = -reach; x <= reach; x++) {
            for (int y = -2; y <= c.balloonHeight() + 2; y++) {
                for (int z = -reach; z <= reach; z++) {
                    BlockPos p = origin.offset(x, y, z);
                    if (!level.getBlockState(p).isAir()) {
                        restored++;
                        helper.assertTrue(expected.containsKey(p), "docking placed an unexpected block at " + helper.relativePos(p));
                    }
                }
            }
        }
        helper.assertTrue(restored == voxels.size(), "restored " + restored + " blocks, ship carried " + voxels.size());
        helper.succeed();
    }
}
