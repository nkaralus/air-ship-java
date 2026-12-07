package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.entity.CannonballEntity;
import com.nkaralus.airship.item.ShipKitItem.ShipClass;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModItems;
import com.nkaralus.airship.ship.ShipAssemblyCore;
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
    private static final double DRAG = 0.985;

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

    // ------------------------------------------------------------------------------------------------ 3. forward thrust

    /** Speed after n ticks of full forward input: v_n = thrust * (1 - DRAG^n) / (1 - DRAG), with thrust = 0.04 + min(0.08, 0.015 * thrusters). */
    /** Emulates a held W key: a real client re-sends its input every tick, whereas the riding player's input decays by 0.98 per tick on its own. */
    private static void holdForward(Player pilot) {
        pilot.zza = 1.0f;
        pilot.xxa = 0.0f;
    }

    private static double modelSpeed(int thrusters, int n) {
        double thrust = 0.04 + Math.min(0.08, thrusters * 0.015);
        return thrust * (1 - Math.pow(DRAG, n)) / (1 - DRAG);
    }

    private static double modelDistance(int thrusters, int n) {
        double sum = 0;
        for (int k = 1; k <= n; k++) {
            sum += modelSpeed(thrusters, k);
        }
        return sum;
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void forwardThrustMovesShipAtExpectedSpeed(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 12);
        AirshipEntity ship = activateHelm(helper, rig);
        Vec3 start = ship.position();
        float startYaw = ship.getYRot();
        holdForward(rig.player());                        // full forward on the pilot's input
        List<Vec3> trail = new ArrayList<>();
        helper.startSequence()
                .thenExecuteFor(30, () -> {
                    holdForward(rig.player());
                    trail.add(ship.position());
                })
                .thenExecute(() -> {
                    int n = ship.tickCount;
                    helper.assertTrue(n >= 28, "ship only ticked " + n + " times in 30 ticks");
                    double last = trail.get(trail.size() - 1).distanceTo(trail.get(trail.size() - 2));
                    double want = modelSpeed(1, n);
                    helper.assertTrue(Math.abs(last - want) <= want * 0.03, String.format("speed %.4f b/t after %d ticks, model %.4f (stalled or dragged)", last, n, want));
                    for (int i = 2; i < trail.size(); i++) {
                        double prev = trail.get(i - 1).distanceTo(trail.get(i - 2));
                        double cur = trail.get(i).distanceTo(trail.get(i - 1));
                        helper.assertTrue(cur >= prev - 1.0e-9, String.format("speed dipped from %.4f to %.4f at sample %d: ship stalled", prev, cur, i));
                    }
                    Vec3 moved = ship.position().subtract(start);
                    double wantDist = modelDistance(1, n);
                    helper.assertTrue(Math.abs(moved.z - wantDist) <= wantDist * 0.03, String.format("moved %.3f blocks forward, model %.3f", moved.z, wantDist));
                    helper.assertTrue(Math.abs(moved.x) < 1.0e-6 && Math.abs(moved.y) < 1.0e-6, "ship drifted sideways/vertically: " + moved);
                    helper.assertTrue(ship.getYRot() == startYaw, "ship yawed without steering input");
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 4. passenger carried on the deck

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void passengerOnDeckStaysCarriedMidFlight(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.CORVETTE, 24, 12);
        AirshipEntity ship = activateHelm(helper, rig);
        holdForward(rig.player());
        // an interior deck plank (dx=0, dz=-3): the deck top is the ship origin height
        Pig pig = helper.spawnWithNoFreeWill(EntityType.PIG, rel(helper, ship).add(0.0, 0.0, -3.0));
        Vec3 offset = pig.position().subtract(ship.position());
        Vec3 shipStart = ship.position();
        helper.startSequence()
                .thenExecuteFor(40, () -> {
                    holdForward(rig.player());
                    double drop = ship.getY() - pig.getY();
                    helper.assertTrue(drop < 0.3, String.format("passenger sank %.2f below the deck at tick %d: it is falling through", drop, ship.tickCount));
                })
                .thenExecute(() -> {
                    helper.assertTrue(ship.position().subtract(shipStart).z > 5.0, "ship did not fly: the test would prove nothing");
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

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void cannonFireLeavesShipWithoutDamagingIt(GameTestHelper helper) {
        Rig rig = deployKit(helper, ShipClass.FIGHTER, 24, 8);
        AirshipEntity ship = activateHelm(helper, rig);
        rig.player().stopRiding();                                    // no pilot: the ship hangs still on its balloon lift
        Player gunner = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 stand = ship.position().add(0.0, 0.0, -2.0);
        gunner.moveTo(stand.x, stand.y, stand.z, 0.0f, 0.0f);         // yaw 0 / pitch 0: looks due south, level
        wall(helper, 30, 24, DECK_Y);

        AtomicInteger shipDamageChecks = new AtomicInteger();
        Consumer<EntityInvulnerabilityCheckEvent> spy = event -> {
            if (event.getEntity() == ship) {
                shipDamageChecks.incrementAndGet();                   // anything that tried to hurt the ship
            }
        };
        NeoForge.EVENT_BUS.addListener(spy);
        Vec3 shipPos = ship.position();
        int voxels = ship.getVoxels().size();
        List<CannonballEntity> fired = new ArrayList<>();
        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(helper.getLevel().getEntitiesOfClass(CannonballEntity.class, helper.getBounds()).isEmpty(), "cannonballs existed before firing");
                    ship.fireCannons(gunner);
                    fired.addAll(helper.getLevel().getEntitiesOfClass(CannonballEntity.class, helper.getBounds()));
                    helper.assertTrue(fired.size() == 2, "firing 2 ship cannons spawned " + fired.size() + " CannonballEntity");
                    for (CannonballEntity ball : fired) {
                        helper.assertTrue(ball.getOwner() == ship, "cannonball is not owned by the firing ship");
                    }
                })
                .thenExecuteAfter(2, () -> {
                    for (CannonballEntity ball : fired) {
                        helper.assertTrue(ball.isAlive(), "cannonball died at the muzzle (hit its own ship?)");
                        double ahead = ball.getZ() - ship.getZ();
                        helper.assertTrue(ahead > 3.6, String.format("cannonball only %.2f blocks ahead of the ship centre after 2 ticks: not clear of the hull", ahead));
                        helper.assertTrue(ball.getBoundingBox().inflate(0.0).intersects(ship.getBoundingBox()) == false, "cannonball still overlaps the ship");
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
                    helper.assertTrue(!helper.getBlockState(new BlockPos(24, DECK_Y, 30)).isAir(), "the target wall vanished: the balls never reached it");
                })
                .thenSucceed();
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
