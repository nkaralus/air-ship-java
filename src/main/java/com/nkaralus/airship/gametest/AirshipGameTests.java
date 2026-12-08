package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.block.CannonBlock;
import com.nkaralus.airship.block.HelmBlock;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.entity.CannonballEntity;
import com.nkaralus.airship.item.ShipKitItem;
import com.nkaralus.airship.item.ShipKitItem.ShipClass;
import com.nkaralus.airship.network.ShipCommandPayload;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.registry.ModItems;
import com.nkaralus.airship.ship.Blueprint;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import com.nkaralus.airship.ship.ShipCommand;
import com.nkaralus.airship.ship.ShipTuning;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityInvulnerabilityCheckEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Headless in-engine suite for the airship mod. Runs under {@code ./gradlew runGameTestServer} (the build enables it with
 * {@code -Dneoforge.enabledGameTestNamespaces=airship}); a failed required test fails the Gradle task and java_gradle_gate files it as a PROB-###.
 *
 * Every test drives the real code paths (kit deploy, helm {@code useWithoutItem}, {@code AirshipEntity.tick / handleCommand / dockToWorld}) against the
 * three REAL ship plans ported from the Bedrock add-on, with numbers written out here from the documented rules, never read from the code under test.
 */
@GameTestHolder(AirshipMod.MOD_ID)
@PrefixGameTestTemplate(false)
public class AirshipGameTests {
    /** data/airship/structure/empty.nbt: an empty 48 x 32 x 56 test volume. */
    private static final String EMPTY = "empty";
    /** Helm layer, well clear of the ground so a hull never touches terrain (the Frigate's belly is 5 below its helm). */
    private static final int HELM_Y = 8;

    /** Blocks in each plan, helm not included (tools/starter_skiff.py and tools/fleet_ships.py in bedrock-airship, as exported by tools/export_blueprints.py). */
    private static int planBlocks(ShipClass shipClass) {
        return switch (shipClass) {
            case FIGHTER -> 485;
            case CORVETTE -> 1697;
            case FRIGATE -> 3816;
        };
    }

    /** Broadside cannons per plan: 2 / 4 / 6. */
    private static int planCannons(ShipClass shipClass) {
        return switch (shipClass) {
            case FIGHTER -> 2;
            case CORVETTE -> 4;
            case FRIGATE -> 6;
        };
    }

    // ------------------------------------------------------------------------------------------------ rigs and helpers

    private record Rig(ShipClass shipClass, BlockPos helm, Direction heading, Player player) {}

    /** Builds a plan around a helm at (cx, HELM_Y, cz) (test-relative) the way the kit does, and creates the player who will fly it. */
    private static Rig deploy(GameTestHelper helper, ShipClass shipClass, int cx, int cz, Direction heading) {
        BlockPos helm = new BlockPos(cx, HELM_Y, cz);
        helper.assertTrue(ShipKitItem.deploy(helper.getLevel(), shipClass, helper.absolutePos(helm), heading), shipClass + " plan was refused room to deploy");
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 stand = helper.absoluteVec(new Vec3(cx + 0.5, HELM_Y, cz + 4.5));
        player.moveTo(stand.x, stand.y, stand.z, 0.0f, 0.0f);
        return new Rig(shipClass, helm, heading, player);
    }

    private static Rig deploy(GameTestHelper helper, ShipClass shipClass, int cx, int cz) {
        return deploy(helper, shipClass, cx, cz, Direction.NORTH);
    }

    /** Every non-air block in the test volume. */
    private static Map<BlockPos, BlockState> worldBlocks(GameTestHelper helper) {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        var box = helper.getBounds();
        for (int x = (int) box.minX; x < (int) box.maxX; x++) {
            for (int y = (int) box.minY; y < (int) box.maxY; y++) {
                for (int z = (int) box.minZ; z < (int) box.maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = helper.getLevel().getBlockState(pos);
                    if (!state.isAir()) {
                        blocks.put(pos, state);
                    }
                }
            }
        }
        return blocks;
    }

    private static int count(Iterable<BlockState> states, Block block) {
        int n = 0;
        for (BlockState state : states) {
            if (state.is(block)) {
                n++;
            }
        }
        return n;
    }

    private static List<BlockState> voxelStates(AirshipEntity ship) {
        List<BlockState> states = new ArrayList<>();
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            states.add(v.state());
        }
        return states;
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

    private static Vec3 rel(GameTestHelper helper, Entity entity) {
        return helper.relativeVec(entity.position());
    }

    /** The pilot's held keys. A real client re-sends its input every tick, whereas a riding player's input decays by 0.98 per tick on its own. */
    private static void holdInput(Player pilot, float forward, float strafeLeft) {
        pilot.zza = forward;
        pilot.xxa = strafeLeft;
    }

    private static boolean order(Player player, ShipCommand command) {
        return ShipCommandPayload.execute(player, command);
    }

    // ------------------------------------------------------------------------------------------------ 1. the ported blueprints

    @GameTest(template = EMPTY, timeoutTicks = 20)
    public static void blueprintsAreTheRealBedrockPlans(GameTestHelper helper) {
        for (ShipClass c : ShipClass.values()) {
            Blueprint plan = c.blueprint();
            helper.assertTrue(plan.blocks().size() == planBlocks(c), c + " plan has " + plan.blocks().size() + " blocks, expected " + planBlocks(c));
            Set<Long> cells = new HashSet<>();
            int cannons = 0;
            for (Blueprint.Entry e : plan.blocks()) {
                helper.assertTrue(cells.add(BlockPos.asLong(e.x(), e.y(), e.z())), c + " plan lists a block twice at " + e.x() + "," + e.y() + "," + e.z());
                helper.assertTrue(!(e.x() == 0 && e.y() == 0 && e.z() == 0), c + " plan contains the helm cell (the kit places the helm)");
                if (e.state().is(ModBlocks.AIRSHIP_CANNON.get())) {
                    cannons++;
                    Direction d = e.state().getValue(CannonBlock.FACING);
                    helper.assertTrue(d == Direction.EAST || d == Direction.WEST, c + " cannon does not face a broadside: " + d);
                }
                helper.assertTrue(!e.state().isAir(), c + " plan contains air");
            }
            helper.assertTrue(cannons == planCannons(c), c + " has " + cannons + " cannons, expected " + planCannons(c));
        }
        // spot checks straight from the Bedrock generators: the fighter's prow post, a stern furnace thruster on a redstone block, the frigate's magma thrusters
        Blueprint fighter = ShipClass.FIGHTER.blueprint();
        helper.assertTrue(fighter.blocks().stream().anyMatch(e -> e.x() == 0 && e.y() == 2 && e.z() == -9 && e.state().is(Blocks.LANTERN)), "fighter prow lantern missing at (0,2,-9)");
        helper.assertTrue(fighter.blocks().stream().anyMatch(e -> e.x() == 1 && e.y() == -1 && e.z() == 7 && e.state().is(Blocks.REDSTONE_BLOCK)), "fighter stern redstone thruster missing");
        helper.assertTrue(fighter.blocks().stream().anyMatch(e -> e.state().is(Blocks.LANTERN) && e.state().getValue(BlockStateProperties.HANGING)), "no hanging lanterns");
        helper.assertTrue(ShipClass.FRIGATE.blueprint().blocks().stream().anyMatch(e -> e.state().is(Blocks.MAGMA_BLOCK)), "frigate has no magma thrusters");
        helper.assertTrue(ShipClass.FRIGATE.blueprint().blocks().stream().anyMatch(e -> e.state().is(Blocks.IRON_BARS)), "frigate has no iron-bar gunports");
        helper.succeed();
    }

    private static void deploysFullHull(GameTestHelper helper, ShipClass c) {
        Rig rig = deploy(helper, c, 24, 28);
        BlockState helmState = helper.getBlockState(rig.helm());
        helper.assertTrue(helmState.is(ModBlocks.HELM.get()) && helmState.getValue(HelmBlock.FACING) == Direction.NORTH, c + ": airship:helm missing or not facing north");
        Map<BlockPos, BlockState> blocks = worldBlocks(helper);
        helper.assertTrue(blocks.size() == planBlocks(c) + 1, c + ": " + blocks.size() + " blocks in the world, expected " + (planBlocks(c) + 1) + " (plan + helm)");
        // every plan block stands where the plan says, with the same block and facing / axis
        for (Blueprint.Entry e : c.blueprint().blocks()) {
            BlockState actual = helper.getBlockState(rig.helm().offset(e.x(), e.y(), e.z()));
            helper.assertTrue(actual.is(e.state().getBlock()), c + ": " + e.state().getBlock() + " expected at " + e.x() + "," + e.y() + "," + e.z() + " but found " + actual.getBlock());
            if (e.state().hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                helper.assertTrue(actual.getValue(BlockStateProperties.HORIZONTAL_FACING) == e.state().getValue(BlockStateProperties.HORIZONTAL_FACING), c + ": wrong facing at " + e.x() + "," + e.y() + "," + e.z());
            }
        }
        ShipAssemblyCore.AssemblyResult fill = ShipAssemblyCore.captureStructure(helper.getLevel(), helper.absolutePos(rig.helm()), ShipTuning.MAX_HULL_BLOCKS);
        helper.assertTrue(!fill.tooBig() && fill.blocks().size() == planBlocks(c) + 1, c + ": the helm reaches " + fill.blocks().size() + " of " + (planBlocks(c) + 1) + " hull blocks (hull must be one connected body)");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void fighterDeploysAll485BlocksConnectedToTheHelm(GameTestHelper helper) {
        deploysFullHull(helper, ShipClass.FIGHTER);
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void corvetteDeploysItsFullPlanConnectedToTheHelm(GameTestHelper helper) {
        deploysFullHull(helper, ShipClass.CORVETTE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 140)
    public static void frigateDeploysItsFullPlanConnectedToTheHelm(GameTestHelper helper) {
        deploysFullHull(helper, ShipClass.FRIGATE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 60)
    public static void kitItemDeploysTheShipAheadOfThePlayer(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 stand = helper.absoluteVec(new Vec3(24.5, HELM_Y, 50.5));   // near the south edge: the 17-long fighter lands to the north, inside the volume
        player.moveTo(stand.x, stand.y, stand.z, 180.0f, 0.0f);          // yaw 180 = looking north
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.FIGHTER_KIT.get()));
        InteractionResultHolder<ItemStack> result = ModItems.FIGHTER_KIT.get().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
        helper.assertTrue(result.getResult().consumesAction(), "fighter kit use() did not succeed");
        Map<BlockPos, BlockState> blocks = worldBlocks(helper);
        helper.assertTrue(blocks.size() == planBlocks(ShipClass.FIGHTER) + 1, "kit placed " + blocks.size() + " blocks, expected 486");
        BlockPos helm = null;
        for (var entry : blocks.entrySet()) {
            if (entry.getValue().is(ModBlocks.HELM.get())) {
                helm = entry.getKey();
                helper.assertTrue(entry.getValue().getValue(HelmBlock.FACING) == Direction.NORTH, "the kit's helm does not face the way the player looks");
            }
        }
        helper.assertTrue(helm != null, "kit placed no helm");
        helper.assertTrue(helm.getZ() < player.blockPosition().getZ() - 6, "the ship was not placed ahead of the player (helm z " + helm.getZ() + ", player z " + player.blockPosition().getZ() + ")");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 2. launching: one entity, every block, classes

    private static void helmAssemblesSingleEntity(GameTestHelper helper, ShipClass c, ShipTuning.Tier tier) {
        Rig rig = deploy(helper, c, 24, 28);
        AirshipEntity ship = activateHelm(helper, rig);
        List<Entity> everything = helper.getLevel().getEntities((Entity) null, helper.getBounds(), e -> !(e instanceof Player));
        helper.assertTrue(everything.size() == 1, c + ": " + everything.size() + " entities in the test volume, expected exactly 1 (no per-block entities)");
        helper.assertTrue(ship.getVoxels().size() == planBlocks(c) + 1, c + ": ship captured " + ship.getVoxels().size() + " of " + (planBlocks(c) + 1) + " hull blocks");
        helper.assertTrue(ship.getTier() == tier, c + " was classed as " + ship.getTier());
        List<BlockState> states = voxelStates(ship);
        helper.assertTrue(count(states, ModBlocks.AIRSHIP_CANNON.get()) == planCannons(c), c + ": captured cannons " + count(states, ModBlocks.AIRSHIP_CANNON.get()));
        helper.assertTrue(count(states, ModBlocks.HELM.get()) == 1, c + ": captured helms " + count(states, ModBlocks.HELM.get()));
        helper.assertTrue(worldBlocks(helper).isEmpty(), c + ": hull blocks were left behind in the world");
        helper.assertTrue(ship.getControllingPassenger() == rig.player() && ship.isPilot(rig.player()), c + ": the activating player is not at the helm");
        helper.assertTrue(ship.getThrusterCount() >= 2, c + ": thruster cores (redstone / magma) were not counted: " + ship.getThrusterCount());
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds()).isEmpty(), c + ": launching dropped items");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 80)
    public static void fighterHelmAssemblesAll486BlocksIntoOneEntity(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.FIGHTER, ShipTuning.Tier.FIGHTER);
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void corvetteHelmAssemblesItsFullHullIntoOneEntity(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.CORVETTE, ShipTuning.Tier.CORVETTE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 160)
    public static void frigateHelmCapturesItsFullHullPastTheOldCap(GameTestHelper helper) {
        helmAssemblesSingleEntity(helper, ShipClass.FRIGATE, ShipTuning.Tier.FRIGATE);
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void terrainIsNeverCaptured(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 28);
        // ground touching the belly, a leaf, an ore and water: none of it may become part of the ship
        for (int x = 20; x <= 28; x++) {
            for (int z = 20; z <= 34; z++) {
                helper.setBlock(new BlockPos(x, HELM_Y - 3, z), Blocks.DIRT);
            }
        }
        helper.setBlock(new BlockPos(24, HELM_Y - 3, 28), Blocks.STONE);
        helper.setBlock(new BlockPos(25, HELM_Y - 3, 28), Blocks.IRON_ORE);
        helper.setBlock(new BlockPos(26, HELM_Y - 3, 28), Blocks.OAK_LEAVES);
        helper.setBlock(new BlockPos(27, HELM_Y - 3, 28), Blocks.WATER);
        int before = worldBlocks(helper).size();
        AirshipEntity ship = activateHelm(helper, rig);
        helper.assertTrue(ship.getVoxels().size() == planBlocks(ShipClass.FIGHTER) + 1, "terrain changed what the ship captured: " + ship.getVoxels().size());
        helper.assertTrue(worldBlocks(helper).size() == before - ship.getVoxels().size(), "launching removed terrain blocks");
        helper.assertTrue(helper.getBlockState(new BlockPos(24, HELM_Y - 3, 28)).is(Blocks.STONE), "stone under the hull was captured");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void landingSlabIsTakenOnlyFromBelowAndBoundsTheScan(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 28);
        BlockPos onDeck = rig.helm().offset(1, -1 + 1, 4);                     // a slab standing on the deck: this hull's
        helper.setBlock(onDeck, ModBlocks.LANDING_SLAB.get());
        BlockPos beneath = rig.helm().offset(0, -3, 1);                         // a pad under the belly: not this hull's
        helper.setBlock(beneath, ModBlocks.LANDING_SLAB.get());
        BlockPos beyond = beneath.east();                                       // a block that only touches the pad
        helper.setBlock(beyond, Blocks.OAK_PLANKS);
        AirshipEntity ship = activateHelm(helper, rig);
        helper.assertTrue(count(voxelStates(ship), ModBlocks.LANDING_SLAB.get()) == 1, "expected exactly the deck slab, got " + count(voxelStates(ship), ModBlocks.LANDING_SLAB.get()));
        helper.assertTrue(helper.getBlockState(beneath).is(ModBlocks.LANDING_SLAB.get()), "the landing pad under the ship was captured");
        helper.assertTrue(helper.getBlockState(beyond).is(Blocks.OAK_PLANKS), "a block beyond the landing pad was captured: the scan spread out of the slab");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void aHullBeyond4500BlocksIsRefusedAndLeftAlone(GameTestHelper helper) {
        BlockPos helm = new BlockPos(0, 4, 0);
        for (int x = 0; x < 48; x++) {
            for (int y = 3; y <= 5; y++) {
                for (int z = 0; z < 50; z++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.OAK_PLANKS);
                }
            }
        }
        helper.setBlock(helm, ModBlocks.HELM.get());
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        BlockPos abs = helper.absolutePos(helm);
        helper.getBlockState(helm).useWithoutItem(helper.getLevel(), player, new BlockHitResult(Vec3.atCenterOf(abs), Direction.UP, abs, false));
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(AirshipEntity.class, helper.getBounds()).isEmpty(), "a 7,200-block hull was launched");
        helper.assertTrue(helper.getBlockState(new BlockPos(30, 4, 30)).is(Blocks.OAK_PLANKS), "the refused hull lost blocks");
        helper.assertTrue(player.getVehicle() == null, "the player was seated on a ship that does not exist");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 3. flight: bow-forward heading, class top speeds, turning, level hold, cruise

    /** Intended top speeds, written out here as the design numbers (m/s): Fighter 22, Corvette 18, Frigate 14. */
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

    /** Flies a fighter built facing {@code heading} for 30 ticks and checks it travelled along its bow at the modelled speed with no drift. */
    private static void flyHeading(GameTestHelper helper, Direction heading, int cx, int cz) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, cx, cz, heading);
        AirshipEntity ship = activateHelm(helper, rig);
        float yaw = ship.getYRot();
        helper.assertTrue(yaw == ((heading.get2DDataValue() + 2) % 4) * 90.0f, "ship yaw " + yaw + " does not match its " + heading + " heading");
        double dirX = heading.getStepX();
        double dirZ = heading.getStepZ();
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
    public static void bowLeadsNorthAtYawZeroWithSternThrustersTrailing(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        int sternZ = 0;
        int cores = 0;
        for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
            if (v.state().is(Blocks.REDSTONE_BLOCK) || v.state().is(Blocks.MAGMA_BLOCK)) {
                sternZ += v.dz();
                cores++;
            }
        }
        helper.assertTrue(cores == 2 && sternZ > 0, "the redstone thruster cores must sit at the stern (+Z) of the hull");
        final int sternSide = sternZ;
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
    public static void fighterBuiltFacingNorthFliesNorthAtExpectedSpeed(GameTestHelper helper) {
        flyHeading(helper, Direction.NORTH, 24, 40);
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void fighterBuiltFacingEastFliesEastAtExpectedSpeed(GameTestHelper helper) {
        flyHeading(helper, Direction.EAST, 12, 28);
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void fighterBuiltFacingSouthFliesSouthAtExpectedSpeed(GameTestHelper helper) {
        flyHeading(helper, Direction.SOUTH, 24, 10);
    }

    /**
     * Holds full thrust for 150 ticks and checks the terminal speed. The ship is re-centred every 10 ticks (at most 11 blocks of travel) so its bow
     * never leaves the test volume and rams the neighbouring test's ship; the Frigate starts with its stern at the south edge for the same reason.
     */
    private static void reachesTopSpeed(GameTestHelper helper, ShipClass shipClass) {
        Rig rig = deploy(helper, shipClass, 24, shipClass == ShipClass.FRIGATE ? 33 : 40);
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
                    if (ship.tickCount % 10 == 0) {
                        ship.setPos(home);
                    }
                })
                .thenExecute(() -> {
                    double last = ship.getDeltaMovement().horizontalDistance();
                    String who = shipClass.name();
                    helper.assertTrue(ship.getTier().name().equals(who), who + " was classed as " + ship.getTier());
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
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        float rate = ShipTuning.Tier.FIGHTER.turnDegreesPerTick();
        helper.assertTrue(rate == 4.5f, "fighter turn rate " + rate);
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
                    helper.assertTrue(Math.abs(turned / ticks + rate) < 0.01f, String.format("turn rate %.2f deg/tick, expected %.1f", turned / ticks, rate));
                    holdInput(rig.player(), 0.0f, -1.0f);                // right
                    yaw[0] = ship.getYRot();
                    tick[0] = ship.tickCount;
                })
                .thenExecuteFor(10, () -> holdInput(rig.player(), 0.0f, -1.0f))
                .thenExecute(() -> {
                    int ticks = ship.tickCount - tick[0];
                    float turned = ship.getYRot() - yaw[0];
                    helper.assertTrue(ticks >= 9 && turned > 0, "right steering must increase yaw, turned " + turned);
                    helper.assertTrue(Math.abs(turned / ticks - rate) < 0.01f, String.format("turn rate %.2f deg/tick, expected %.1f", turned / ticks, rate));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void jumpAscendsSneakDescendsAndReleasingHoldsTheExactAltitude(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 40);
        AirshipEntity ship = activateHelm(helper, rig);
        double[] y = {ship.getY()};
        double[] holdY = {0.0};
        helper.assertTrue(!order(helper.makeMockPlayer(GameType.CREATIVE), ShipCommand.ASCEND), "a player who is not aboard could climb the ship");
        helper.startSequence()
                .thenExecuteFor(15, () -> order(rig.player(), ShipCommand.ASCEND))
                .thenExecute(() -> {
                    helper.assertTrue(ship.getY() - y[0] > 1.5, "Jump (ascend) only raised the ship " + (ship.getY() - y[0]) + " blocks in 15 ticks");
                    helper.assertTrue(ship.getY() - y[0] <= 15 * ShipTuning.Tier.FIGHTER.climbBlocksPerTick() + 1.0e-9, "the ship climbed faster than its class climb rate");
                    y[0] = ship.getY();
                })
                .thenExecuteAfter(20, () -> {                              // controls released: the climb stops and the height is held
                    helper.assertTrue(ship.getDeltaMovement().y == 0.0, "the ship is still moving vertically after the controls were released: " + ship.getDeltaMovement().y);
                    holdY[0] = ship.getY();
                    helper.assertTrue(holdY[0] - y[0] < 1.5, "the ship coasted " + (holdY[0] - y[0]) + " blocks after release");
                })
                .thenExecuteAfter(40, () -> helper.assertTrue(ship.getY() == holdY[0], "level hold failed: the ship dropped " + (holdY[0] - ship.getY()) + " blocks with no controls held"))
                .thenExecuteFor(15, () -> order(rig.player(), ShipCommand.DESCEND))
                .thenExecute(() -> helper.assertTrue(holdY[0] - ship.getY() > 1.5, "Sneak (descend) only lowered the ship " + (holdY[0] - ship.getY()) + " blocks"))
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void descendingStopsAtTheGroundInsteadOfFlyingThroughIt(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 40);
        for (int x = 14; x <= 34; x++) {
            for (int z = 28; z <= 52; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
            }
        }
        AirshipEntity ship = activateHelm(helper, rig);
        helper.startSequence()
                .thenExecuteFor(90, () -> order(rig.player(), ShipCommand.DESCEND))
                .thenExecute(() -> {
                    double lowest = helper.relativeVec(ship.position()).y - 2.0;          // the fighter's belly is 2 below its helm
                    helper.assertTrue(lowest >= 3.0 - 1.0e-6, "the hull sank into the ground: belly at y=" + lowest + " but the stone top is y=3");
                    helper.assertTrue(lowest <= 3.3, "the ship stopped " + (lowest - 3.0) + " blocks above the ground instead of touching down");
                })
                .thenSucceed();
    }

    /** The Area Navigator Map's waypoint order: the pilot's click turns the ship onto the heading and cruises there; a passenger's or a too-near click is refused. */
    @GameTest(template = EMPTY, timeoutTicks = 500)
    public static void navigatorWaypointTurnsTheShipEastAndFliesThere(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 8, 44);
        AirshipEntity ship = activateHelm(helper, rig);
        Vec3 start = ship.position();
        helper.assertTrue(com.nkaralus.airship.network.NavWaypointPayload.execute(rig.player(), (int) start.x, (int) start.z) < 0, "a waypoint on top of the ship must be refused");
        double dist = com.nkaralus.airship.network.NavWaypointPayload.execute(rig.player(), (int) start.x + 24, (int) start.z);
        helper.assertTrue(dist > 20.0 && dist < 28.0, "the pilot's waypoint was refused or mis-measured: " + dist);
        helper.assertTrue(ship.isCruising(), "the waypoint must start the cruise");
        helper.startSequence()
                .thenExecuteFor(220, () -> holdInput(rig.player(), 0.0f, 0.0f))
                .thenExecute(() -> {
                    helper.assertTrue(ship.getX() - start.x > 20.0, "the ship did not fly toward the east waypoint: dx=" + (ship.getX() - start.x));
                    helper.assertTrue(Math.abs(ship.getZ() - start.z) < 3.0, "the ship drifted off the heading: dz=" + (ship.getZ() - start.z));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 260)
    public static void cruiseModeHoldsFullSpeedHandsFreeAndSCancelsIt(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 44);
        AirshipEntity ship = activateHelm(helper, rig);
        double top = topSpeedBlocksPerTick(ShipClass.FIGHTER);
        Vec3 home = ship.position();
        helper.assertTrue(!ship.isCruising(), "a new ship starts in cruise mode");
        helper.assertTrue(order(rig.player(), ShipCommand.TOGGLE_CRUISE) && ship.isCruising(), "the cruise order did not engage cruise mode");
        helper.startSequence()
                .thenExecuteFor(100, () -> {
                    holdInput(rig.player(), 0.0f, 0.0f);                   // hands off the keys
                    if (ship.tickCount % 20 == 0) {
                        ship.setPos(home);
                    }
                })
                .thenExecute(() -> {
                    double speed = ship.getDeltaMovement().horizontalDistance();
                    helper.assertTrue(Math.abs(speed - top) <= top * 0.01, String.format("cruising ship settled at %.2f m/s, expected %.2f", speed * 20, top * 20));
                    helper.assertTrue(ship.getDeltaMovement().z < 0, "cruise did not fly the bow first");
                    holdInput(rig.player(), -1.0f, 0.0f);                  // S: brake and cancel
                })
                .thenExecuteFor(2, () -> holdInput(rig.player(), -1.0f, 0.0f))
                .thenExecute(() -> {
                    helper.assertTrue(!ship.isCruising(), "S did not cancel cruise mode");
                    holdInput(rig.player(), 0.0f, 0.0f);
                })
                .thenExecuteFor(120, () -> holdInput(rig.player(), 0.0f, 0.0f))
                .thenExecute(() -> helper.assertTrue(ship.getDeltaMovement().horizontalDistance() < top * 0.02, "the ship kept cruising after cruise mode was cancelled"))
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 4. boarding, seats, deck walking

    private static void lookAt(Player player, Vec3 worldPoint) {
        double dx = worldPoint.x - player.getX();
        double dy = worldPoint.y - player.getEyeY();
        double dz = worldPoint.z - player.getZ();
        player.setYRot((float) (Math.toDegrees(Math.atan2(-dx, dz))));
        player.setXRot((float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))));
    }

    private static Vec3 localToWorld(AirshipEntity ship, double lx, double ly, double lz) {
        double a = Math.toRadians(ship.getYRot());
        return ship.position().add(lx * Math.cos(a) - lz * Math.sin(a), ly, lx * Math.sin(a) + lz * Math.cos(a));
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void rightClickingTheHelmSeatsThePilotAtTheWheelAndACrewSeatSeatsAPassenger(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 28);
        helper.setBlock(rig.helm().offset(2, 0, 1), ModBlocks.CREW_SEAT.get().defaultBlockState());      // a crew seat on the deck
        AirshipEntity ship = activateHelm(helper, rig);
        Player pilot = rig.player();
        pilot.stopRiding();                                                                                // step off, then board by clicking the helm voxel
        helper.assertTrue(pilot.getVehicle() == null && ship.getPilot() == null, "pilot did not step off");
        Vec3 stand = localToWorld(ship, 0.0, 0.0, 3.0);
        pilot.moveTo(stand.x, stand.y, stand.z);
        lookAt(pilot, localToWorld(ship, 0.0, 0.5, 0.0));
        helper.assertTrue(ship.voxelLookedAt(pilot) != null && ship.voxelLookedAt(pilot).state().is(ModBlocks.HELM.get()), "the ray did not find the helm voxel: " + ship.voxelLookedAt(pilot));
        helper.assertTrue(ship.interactAt(pilot, Vec3.ZERO, InteractionHand.MAIN_HAND).consumesAction(), "clicking the helm did nothing");
        helper.assertTrue(pilot.getVehicle() == ship && ship.isPilot(pilot) && ship.getControllingPassenger() == pilot, "clicking the helm did not seat the player as pilot");

        Player guest = helper.makeMockPlayer(GameType.CREATIVE);
        Vec3 near = localToWorld(ship, 2.0, 0.0, 3.0);
        guest.moveTo(near.x, near.y, near.z);
        lookAt(guest, localToWorld(ship, 2.0, 0.3, 1.0));
        AirshipEntity.VoxelEntry looked = ship.voxelLookedAt(guest);
        helper.assertTrue(looked != null && looked.state().is(ModBlocks.CREW_SEAT.get()), "the ray did not find the crew seat: " + looked);
        helper.assertTrue(ship.interactAt(guest, Vec3.ZERO, InteractionHand.MAIN_HAND).consumesAction(), "clicking the crew seat did nothing");
        helper.assertTrue(guest.getVehicle() == ship && !ship.isPilot(guest), "the crew seat did not seat a passenger");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    Vec3 seat = localToWorld(ship, 2.0, 0.4, 1.0);
                    helper.assertTrue(guest.position().distanceTo(seat) < 0.3, "the passenger is not sitting on the crew seat: " + guest.position().subtract(seat));
                    Vec3 wheel = localToWorld(ship, 0.0, 0.0, 1.0);
                    helper.assertTrue(pilot.position().distanceTo(wheel) < 0.3, "the pilot is not standing at the wheel: " + pilot.position().subtract(wheel));
                    helper.assertTrue(!order(guest, ShipCommand.ASCEND) && !order(guest, ShipCommand.TOGGLE_CRUISE), "a passenger could fly the ship");
                    helper.assertTrue(order(pilot, ShipCommand.ASCEND), "the pilot could not fly");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 160)
    public static void walkersStayOnSlabsAndPlanksAndOutOfTheRailsWhileTheShipFliesAndTurns(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.CORVETTE, 24, 36);
        AirshipEntity ship = activateHelm(helper, rig);
        holdInput(rig.player(), 1.0f, 0.0f);
        Pig onPlank = helper.spawnWithNoFreeWill(EntityType.PIG, rel(helper, ship).add(0.0, 0.2, -3.0));       // an interior deck plank
        Pig aft = helper.spawnWithNoFreeWill(EntityType.PIG, rel(helper, ship).add(1.0, 3.0, 9.0));             // drops onto the raised aft quarterdeck
        Pig inRail = helper.spawnWithNoFreeWill(EntityType.PIG, rel(helper, ship).add(4.0, 0.2, 1.0));          // inside a fence post of the starboard rail
        double[] plankHeight = {0.0};
        Vec3[] settled = new Vec3[2];
        Vec3 start = ship.position();
        helper.startSequence()
                .thenExecuteFor(12, () -> holdInput(rig.player(), 1.0f, 0.0f))
                .thenExecute(() -> {
                    Vec3 r = inRail.position().subtract(ship.position());
                    helper.assertTrue(Math.abs(r.x - 4.0) > 0.12, "the pig is still inside the fence post at x=4: " + r);
                    plankHeight[0] = onPlank.getY() - ship.getY();
                    helper.assertTrue(Math.abs(plankHeight[0]) < 0.15, "the pig is not on the deck plank top: " + plankHeight[0]);
                    settled[0] = onPlank.position().subtract(ship.position());
                    settled[1] = aft.position().subtract(ship.position());
                    helper.assertTrue(aft.getY() - ship.getY() > -0.1, "the pig fell through the quarterdeck: " + (aft.getY() - ship.getY()));
                })
                .thenExecuteFor(40, () -> {
                    holdInput(rig.player(), 1.0f, 1.0f);                  // fly and turn left together
                    helper.assertTrue(ship.getY() - onPlank.getY() < 0.3, "a walker sank " + (ship.getY() - onPlank.getY()) + " below the deck at tick " + ship.tickCount);
                })
                .thenExecute(() -> {
                    helper.assertTrue(ship.position().distanceTo(start) > 8.0 && ship.getYRot() < -20.0f, "the ship did not both fly and turn");
                    Vec3 a = onPlank.position().subtract(ship.position());
                    Vec3 b = aft.position().subtract(ship.position());
                    double ya = Math.toRadians(-ship.getYRot());              // rotate the offset back into the hull frame
                    double ax = a.x * Math.cos(ya) - a.z * Math.sin(ya);
                    double az = a.x * Math.sin(ya) + a.z * Math.cos(ya);
                    double bx = b.x * Math.cos(ya) - b.z * Math.sin(ya);
                    double bz = b.x * Math.sin(ya) + b.z * Math.cos(ya);
                    helper.assertTrue(Math.abs(ax - settled[0].x) < 0.3 && Math.abs(az - settled[0].z) < 0.3, "the plank walker slid off its spot: " + ax + "," + az);
                    helper.assertTrue(Math.abs(bx - settled[1].x) < 0.3 && Math.abs(bz - settled[1].z) < 0.3, "the stern walker was left behind by the turning ship: " + bx + "," + bz);
                    helper.assertTrue(onPlank.fallDistance < 0.5f && aft.isAlive() && onPlank.isAlive(), "a walker took fall damage standing on the deck");
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ 5. broadside cannons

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

    private static List<CannonballEntity> balls(GameTestHelper helper) {
        return helper.getLevel().getEntitiesOfClass(CannonballEntity.class, helper.getBounds());
    }

    /** Fires a hovering fighter's broadside at the given hull yaw and pilot pitch, and checks both balls fly out sideways (port and starboard) with zero self-damage. */
    private static void broadside(GameTestHelper helper, float yaw, float pitch, double starX, double starZ) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 24);
        AirshipEntity ship = activateHelm(helper, rig);
        ship.setYRot(yaw);
        Player gunner = rig.player();
        gunner.setYRot(0.0f);                                          // always aims due south: the aim heading must not matter, only the pitch
        gunner.setXRot(pitch);
        wall(helper, 4, 24, HELM_Y);
        wall(helper, 44, 24, HELM_Y);
        wallX(helper, 4, 24, HELM_Y);
        wallX(helper, 44, 24, HELM_Y);

        AtomicInteger shipDamageChecks = new AtomicInteger();
        Consumer<EntityInvulnerabilityCheckEvent> spy = event -> {
            if (event.getEntity() == ship || event.getEntity() == gunner) {
                shipDamageChecks.incrementAndGet();
            }
        };
        NeoForge.EVENT_BUS.addListener(spy);
        float health = gunner.getHealth();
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
                    helper.assertTrue(fired.stream().anyMatch(b -> b.position().subtract(ship.position()).dot(new Vec3(starX, 0, starZ)) > 0), "no starboard shot");
                    helper.assertTrue(fired.stream().anyMatch(b -> b.position().subtract(ship.position()).dot(new Vec3(starX, 0, starZ)) < 0), "no port shot");
                })
                .thenExecuteAfter(2, () -> {
                    for (CannonballEntity ball : fired) {
                        helper.assertTrue(ball.isAlive(), "cannonball died at the muzzle (hit its own ship?)");
                        Vec3 out = ball.position().subtract(ship.position());
                        helper.assertTrue(Math.abs(out.x * starX + out.z * starZ) > 3.6, "cannonball not clear of the hull after 2 ticks: " + out);
                        helper.assertTrue(Math.abs(out.x * starZ - out.z * starX) < 1.0, "cannonball veered off its broadside line: " + out);
                        if (pitch < -1.0f) {
                            helper.assertTrue(ball.getDeltaMovement().y > 0.1, "aiming up did not lift the shot: " + ball.getDeltaMovement());
                        }
                    }
                    helper.assertTrue(ship.isAlive() && ship.getVoxels().size() == voxels, "ship was damaged while its cannons fired");
                })
                .thenWaitUntil(() -> helper.assertTrue(fired.stream().noneMatch(Entity::isAlive), "cannonballs are still flying"))
                .thenExecute(() -> {
                    NeoForge.EVENT_BUS.unregister(spy);
                    helper.assertTrue(shipDamageChecks.get() == 0, "something tried to damage the owning ship or its pilot " + shipDamageChecks.get() + " time(s)");
                    helper.assertTrue(gunner.getHealth() == health, "the pilot took damage from the ship's own cannons");
                    helper.assertTrue(ship.isAlive() && !ship.isRemoved() && ship.getVoxels().size() == voxels, "owning AirshipEntity was damaged");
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

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void portStarboardAndAllBroadsidesReloadSeparately(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.CORVETTE, 24, 30);
        AirshipEntity ship = activateHelm(helper, rig);
        Player pilot = rig.player();
        Player stranger = helper.makeMockPlayer(GameType.CREATIVE);
        helper.assertTrue(!order(stranger, ShipCommand.FIRE_ALL) && balls(helper).isEmpty(), "a player who is not aboard fired the cannons");
        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(order(pilot, ShipCommand.FIRE_PORT), "fire port did nothing");
                    List<CannonballEntity> b = balls(helper);
                    helper.assertTrue(b.size() == 2, "a corvette port battery is 2 guns, fired " + b.size());
                    helper.assertTrue(b.stream().allMatch(x -> x.position().x < ship.getX()), "a port shot left the starboard side");
                    helper.assertTrue(!order(pilot, ShipCommand.FIRE_PORT), "port fired again before it reloaded");
                    helper.assertTrue(order(pilot, ShipCommand.FIRE_STARBOARD), "starboard was blocked by port's reload");
                    helper.assertTrue(balls(helper).size() == 4, "port + starboard should be 4 shots, got " + balls(helper).size());
                    helper.assertTrue(!order(pilot, ShipCommand.FIRE_ALL), "fire-all ignored both reload timers");
                })
                .thenExecuteAfter(ShipTuning.CANNON_COOLDOWN_TICKS + 2, () -> {
                    for (CannonballEntity b : balls(helper)) {
                        b.discard();
                    }
                    helper.assertTrue(order(pilot, ShipCommand.FIRE_ALL), "fire-all did not fire after the reload");
                    helper.assertTrue(balls(helper).size() == 4, "fire-all fired " + balls(helper).size() + " shots, expected 4");
                    helper.assertTrue(ship.interact(pilot, InteractionHand.MAIN_HAND).consumesAction(), "right-clicking the ship did nothing");
                    helper.assertTrue(balls(helper).size() == 4, "right-click during the reload fired extra shots");
                    for (CannonballEntity b : balls(helper)) {
                        b.discard();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 120)
    public static void frigateFiresAllSixBroadsideGuns(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FRIGATE, 24, 28);
        AirshipEntity ship = activateHelm(helper, rig);
        helper.assertTrue(order(rig.player(), ShipCommand.FIRE_ALL), "the frigate did not fire");
        helper.assertTrue(balls(helper).size() == 6, "the frigate fired " + balls(helper).size() + " shots, expected 6 (3 port, 3 starboard)");
        long port = balls(helper).stream().filter(b -> b.getX() < ship.getX()).count();
        helper.assertTrue(port == 3, "expected 3 port shots, got " + port);
        for (CannonballEntity b : balls(helper)) {
            b.discard();
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 6. docking

    private static int quarterTurns(float yaw) {
        return Math.floorMod(Math.round(yaw / 90.0f), 4);
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void dockingWithoutTurningRestoresEveryBlockStateAndTheChestContents(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 28);
        BlockPos chestPos = null;
        for (var entry : worldBlocks(helper).entrySet()) {
            if (entry.getValue().is(Blocks.CHEST)) {
                chestPos = entry.getKey();
                break;
            }
        }
        helper.assertTrue(chestPos != null, "the fighter plan has no chest");
        BlockEntity chest = helper.getLevel().getBlockEntity(chestPos);
        helper.assertTrue(chest instanceof Container, "the chest has no inventory");
        ((Container) chest).setItem(3, new ItemStack(Items.DIAMOND, 7));
        Map<BlockPos, BlockState> before = worldBlocks(helper);
        AirshipEntity ship = activateHelm(helper, rig);
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds()).isEmpty(), "the chest spilled its items when the ship launched");
        ship.dockToWorld();
        Map<BlockPos, BlockState> after = worldBlocks(helper);
        helper.assertTrue(after.size() == before.size(), "docking restored " + after.size() + " of " + before.size() + " blocks");
        for (var entry : before.entrySet()) {
            BlockState now = after.get(entry.getKey());
            helper.assertTrue(now != null && now.getBlock() == entry.getValue().getBlock(), "block changed at " + entry.getKey() + ": " + entry.getValue().getBlock() + " -> " + (now == null ? "air" : now.getBlock()));
            if (now.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                helper.assertTrue(now.getValue(BlockStateProperties.HORIZONTAL_FACING) == entry.getValue().getValue(BlockStateProperties.HORIZONTAL_FACING), "facing changed at " + entry.getKey());
            }
            if (now.hasProperty(BlockStateProperties.AXIS)) {
                helper.assertTrue(now.getValue(BlockStateProperties.AXIS) == entry.getValue().getValue(BlockStateProperties.AXIS), "axis changed at " + entry.getKey());
            }
            if (now.hasProperty(BlockStateProperties.HANGING)) {
                helper.assertTrue(now.getValue(BlockStateProperties.HANGING) == entry.getValue().getValue(BlockStateProperties.HANGING), "lantern hanging state changed at " + entry.getKey());
            }
        }
        BlockEntity restored = helper.getLevel().getBlockEntity(chestPos);
        helper.assertTrue(restored instanceof Container c && c.getItem(3).is(Items.DIAMOND) && c.getItem(3).getCount() == 7, "the chest contents did not survive the flight");
        helper.assertTrue(ship.isRemoved() && rig.player().getVehicle() == null, "the ship / pilot were not released by docking");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void dockingSnapsToNinetyDegreesAndTurnsEveryBlockAndFacing(GameTestHelper helper) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 28);
        AirshipEntity ship = activateHelm(helper, rig);
        ship.setYRot(87.0f);
        helper.assertTrue(order(rig.player(), ShipCommand.DOCK), "the dock order was refused");
        helper.assertTrue(ship.getYRot() == 90.0f, "docking did not snap the heading to 90, it is " + ship.getYRot());
        int k = quarterTurns(90.0f);
        helper.assertTrue(k == 1, "test bug");
        Map<BlockPos, BlockState> after = worldBlocks(helper);
        helper.assertTrue(after.size() == planBlocks(ShipClass.FIGHTER) + 1, "docking restored " + after.size() + " blocks");
        BlockPos helm = helper.absolutePos(rig.helm());
        int cannons = 0;
        for (Blueprint.Entry e : ShipClass.FIGHTER.blueprint().blocks()) {
            int[] r = ShipKitItem.turn(e.x(), e.z(), k);
            BlockState now = helper.getLevel().getBlockState(helm.offset(r[0], e.y(), r[1]));
            helper.assertTrue(now.is(e.state().getBlock()), "after a quarter turn " + e.state().getBlock() + " is missing at the turned position of " + e.x() + "," + e.y() + "," + e.z());
            if (now.is(ModBlocks.AIRSHIP_CANNON.get())) {
                cannons++;
                Direction expected = e.state().rotate(Rotation.CLOCKWISE_90).getValue(CannonBlock.FACING);
                helper.assertTrue(now.getValue(CannonBlock.FACING) == expected, "cannon facing " + now.getValue(CannonBlock.FACING) + " expected " + expected);
            }
        }
        helper.assertTrue(cannons == 2, "cannons after the quarter turn: " + cannons);
        helper.assertTrue(helper.getLevel().getBlockState(helm).getValue(HelmBlock.FACING) == Direction.EAST, "the helm does not face east after turning the ship east");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ 7. survival recipes

    @GameTest(template = EMPTY, timeoutTicks = 20)
    public static void everyAirshipItemHasASurvivalRecipe(GameTestHelper helper) {
        var manager = helper.getLevel().getServer().getRecipeManager();
        var registry = helper.getLevel().registryAccess();
        String[] names = {"helm", "airship_cannon", "crew_seat", "landing_slab", "landing_clamp", "ship_telegraph", "assembler_wrench", "fighter_kit", "corvette_kit", "frigate_kit", "forge_holo_emitter", "cora_drone", "navigator_map", "holo_helm", "corner_marker"};
        for (String name : names) {
            var id = ResourceLocation.fromNamespaceAndPath("airship", name);
            var holder = manager.byKey(id);
            helper.assertTrue(holder.isPresent(), "no loaded recipe airship:" + name + " (bad JSON or wrong data/airship/recipe path)");
            var recipe = holder.get().value();
            helper.assertTrue(recipe.getType() == RecipeType.CRAFTING, name + " is not a crafting-table recipe");
            var result = recipe.getResultItem(registry);
            helper.assertTrue(!result.isEmpty() && BuiltInRegistries.ITEM.getKey(result.getItem()).equals(id), name + " recipe yields " + result + " instead of airship:" + name);
            helper.assertTrue(recipe.getIngredients().stream().filter(i -> !i.isEmpty()).count() >= 3, name + " needs at least 3 real ingredients (blank grid cells are fine)");
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ the Helm in a real client: leaving it and flying it

    /**
     * The helm tests below drive the ship the way a REAL client does. A real client's zza / xxa stay 0 while the chase camera is on (vanilla's
     * LocalPlayer only copies W/A/S/D while the player is the camera entity), so the pilot's keys arrive as orders and nothing else.
     */
    private static Rig seatedPilotWithDeadZzaXxa(GameTestHelper helper, Direction heading) {
        Rig rig = deploy(helper, ShipClass.FIGHTER, 24, 40, heading);
        AirshipEntity ship = activateHelm(helper, rig);
        helper.assertTrue(ship.getPilot() == rig.player(), "the activating player is not the pilot");
        rig.player().zza = 0.0f;
        rig.player().xxa = 0.0f;
        return rig;
    }

    private static AirshipEntity theShip(GameTestHelper helper) {
        List<AirshipEntity> ships = helper.getLevel().getEntitiesOfClass(AirshipEntity.class, helper.getBounds());
        helper.assertTrue(ships.size() == 1, "expected exactly one ship, found " + ships.size());
        return ships.get(0);
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void leftShiftLeavesTheHelmOntoTheDeckOneBlockBehindIt(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        ship.setYRot(90.0f);                                               // the landing spot turns with the hull
        pilot.setShiftKeyDown(true);                                       // what the server sets from the client's input packet
        pilot.rideTick();                                                  // vanilla: a riding player who wants to stop riding stops
        helper.assertTrue(!pilot.isPassenger() && pilot.getVehicle() == null, "Left Shift did not let the pilot out of the seat");
        helper.assertTrue(ship.getPilot() == null && ship.isAlive(), "the ship still has a pilot, or it was removed");
        Vec3 deck = localToWorld(ship, 0.0, 0.05, 1.0);                    // one block behind the Helm (the Helm is at the hull origin, the stern is +Z)
        helper.assertTrue(pilot.position().distanceTo(deck) < 0.2, "the pilot landed at " + pilot.position() + ", not on the deck at " + deck);
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void holdingDescendProtectsThePilotFromAStrayShift(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        helper.assertTrue(order(pilot, ShipCommand.DESCEND), "the pilot could not order a descent");
        pilot.setShiftKeyDown(true);
        pilot.rideTick();
        helper.assertTrue(pilot.getVehicle() == ship, "Shift with the descend key held threw the pilot out of the seat");
        helper.startSequence()
                .thenExecuteAfter(5, () -> {                               // the descend order has gone stale: Shift works again
                    pilot.setShiftKeyDown(true);
                    pilot.rideTick();
                    helper.assertTrue(pilot.getVehicle() == null, "Shift still could not leave the Helm after the descend key was released");
                })
                .thenSucceed();
    }

    /** The level ticks a ship's passengers (rideTick), so a held Shift leaves the Helm by itself within a tick, and it never moves the ship. */
    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void aHeldShiftLeavesByItselfAndNeverDescendsTheShip(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        double y = ship.getY();
        rig.player().setShiftKeyDown(true);                                // what the client's input packet sets on the server
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(rig.player().getVehicle() == null, "a held Left Shift did not let the pilot out of the seat");
                    helper.assertTrue(Math.abs(ship.getY() - y) < 1.0e-9, "Shift moved the ship " + (ship.getY() - y) + " blocks: it must not descend any more");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void exitHelmOrderAndAirshipDismountCommandLandOnTheDeck(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        helper.assertTrue(order(pilot, ShipCommand.LEAVE_HELM), "Exit Helm did nothing");
        helper.assertTrue(!pilot.isPassenger(), "Exit Helm left the pilot in the seat");
        helper.assertTrue(pilot.position().distanceTo(localToWorld(ship, 0.0, 0.05, 1.0)) < 0.2, "Exit Helm landed at " + pilot.position());

        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        var source = pilot.createCommandSourceStack().withPermission(0);
        try {
            helper.assertTrue(dispatcher.execute("airship dismount", source) == 0, "/airship dismount worked while not aboard");
            ship.boardAsPilot(pilot);
            helper.assertTrue(pilot.getVehicle() == ship, "could not re-board");
            helper.assertTrue(dispatcher.execute("airship dismount", source) == 1, "/airship dismount failed for a seated pilot");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException("/airship dismount did not parse: " + e.getMessage(), e);
        }
        helper.assertTrue(!pilot.isPassenger(), "/airship dismount left the pilot in the seat");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void crewPassengerLeavesAboveTheirOwnSeatNotOnTopOfTheShip(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player guest = helper.makeMockPlayer(GameType.SURVIVAL);
        ship.seatPassenger(guest, new Vec3(2.0, 0.4, 1.0));
        helper.assertTrue(guest.getVehicle() == ship && !ship.isPilot(guest), "the guest is not a passenger");
        guest.setShiftKeyDown(true);
        guest.rideTick();
        helper.assertTrue(guest.getVehicle() == null, "a crew passenger could not leave with Shift");
        helper.assertTrue(guest.position().distanceTo(localToWorld(ship, 2.0, 1.0, 1.0)) < 0.2, "the passenger landed at " + guest.position());
        helper.assertTrue(rig.player().getVehicle() == ship, "the pilot was dragged out too");
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void aSeatedPilotCanClickTheShipAndTheHelm(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        helper.assertTrue(ship.canRiderInteract(), "a rider cannot pick the ship they sit on: right-click from the seat reaches nothing");
        lookAt(pilot, localToWorld(ship, 0.0, 0.5, 0.0));                  // at the wheel, looking down at the Helm
        var looked = ship.voxelLookedAt(pilot);
        helper.assertTrue(looked != null && looked.state().is(ModBlocks.HELM.get()), "the seated pilot's ray did not find the Helm: " + looked);
        helper.assertTrue(ship.interactAt(pilot, Vec3.ZERO, InteractionHand.MAIN_HAND).consumesAction(), "right-clicking the Helm from the seat did nothing");
        helper.assertTrue(pilot.getVehicle() == ship && ship.isPilot(pilot), "right-clicking the Helm threw the pilot out");
        helper.succeed();
    }

    /** W / S through the order path only (zza stays 0): the ship moves along its facing, S slower and the other way. */
    private static void wAndSMoveTheShipAlongItsFacing(GameTestHelper helper, Direction heading) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, heading);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        Vec3 start = ship.position();
        double dirX = heading.getStepX();
        double dirZ = heading.getStepZ();
        helper.startSequence()
                .thenExecuteFor(20, () -> helper.assertTrue(order(pilot, ShipCommand.FORWARD), "W was not accepted from the pilot"))
                .thenExecute(() -> {
                    Vec3 d = ship.position().subtract(start);
                    double along = d.x * dirX + d.z * dirZ;
                    double across = Math.abs(d.x * dirZ - d.z * dirX);
                    helper.assertTrue(pilot.zza == 0.0f, "zza was not 0: this would not model a real client");
                    helper.assertTrue(along > 3.0, "W moved the ship only " + along + " blocks along its facing (" + heading + ")");
                    helper.assertTrue(across < 0.05, "W moved the ship sideways by " + across);
                })
                .thenWaitUntil(() -> helper.assertTrue(ship.getDeltaMovement().horizontalDistance() < 0.02, "the ship has not slowed down yet"))
                .thenExecute(() -> ship.setPos(start))
                .thenExecuteFor(20, () -> helper.assertTrue(order(pilot, ShipCommand.REVERSE), "S was not accepted from the pilot"))
                .thenExecute(() -> {
                    Vec3 d = ship.position().subtract(start);
                    double along = d.x * dirX + d.z * dirZ;
                    helper.assertTrue(along < -0.5, "S moved the ship " + along + " along its facing, expected backwards");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void wAndSMoveTheNorthFacingShipAlongItsFacing(GameTestHelper helper) {
        wAndSMoveTheShipAlongItsFacing(helper, Direction.NORTH);
    }

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void wAndSMoveTheEastFacingShipAlongItsFacing(GameTestHelper helper) {
        wAndSMoveTheShipAlongItsFacing(helper, Direction.EAST);
    }

    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void aAndDTurnTheShipThroughOrdersAlone(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        float rate = ShipTuning.Tier.FIGHTER.turnDegreesPerTick();
        float[] yaw = {ship.getYRot()};
        helper.startSequence()
                .thenExecuteFor(10, () -> helper.assertTrue(order(pilot, ShipCommand.TURN_LEFT), "A was not accepted from the pilot"))
                .thenExecute(() -> {
                    float turned = ship.getYRot() - yaw[0];
                    helper.assertTrue(pilot.xxa == 0.0f, "xxa was not 0: this would not model a real client");
                    helper.assertTrue(turned != 0.0f && turned < 0.0f, "A did not turn the ship left (yaw change " + turned + ")");
                    helper.assertTrue(Math.abs(turned + 10 * rate) < 2.5f * rate, "A turned " + turned + " degrees in 10 ticks, expected about " + (-10 * rate));
                    yaw[0] = ship.getYRot();
                })
                .thenExecuteFor(10, () -> helper.assertTrue(order(pilot, ShipCommand.TURN_RIGHT), "D was not accepted from the pilot"))
                .thenExecute(() -> {
                    float turned = ship.getYRot() - yaw[0];
                    helper.assertTrue(turned != 0.0f && turned > 0.0f, "D did not turn the ship right (yaw change " + turned + ")");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void levelAltitudeHoldOffLetsTheShipCoastAndOnStopsItExactly(GameTestHelper helper) {
        Rig rig = seatedPilotWithDeadZzaXxa(helper, Direction.NORTH);
        AirshipEntity ship = theShip(helper);
        Player pilot = rig.player();
        helper.assertTrue(ship.isLevelHold(), "a new ship must start with Level Altitude Hold ON");
        helper.assertTrue(!order(helper.makeMockPlayer(GameType.SURVIVAL), ShipCommand.TOGGLE_LEVEL_HOLD), "a bystander toggled the hold");
        helper.assertTrue(order(pilot, ShipCommand.TOGGLE_LEVEL_HOLD) && !ship.isLevelHold(), "the pilot could not switch Level Altitude Hold OFF");
        double[] y = {0.0};
        helper.startSequence()
                .thenExecuteFor(10, () -> order(pilot, ShipCommand.ASCEND))
                .thenExecuteAfter(4, () -> {                               // keys released: with the hold OFF the ship is still rising
                    helper.assertTrue(ship.getDeltaMovement().y > 0.01, "with the hold OFF the ship stopped dead: " + ship.getDeltaMovement().y);
                    helper.assertTrue(order(pilot, ShipCommand.TOGGLE_LEVEL_HOLD) && ship.isLevelHold(), "could not switch the hold back ON");
                })
                .thenExecuteAfter(14, () -> {
                    helper.assertTrue(ship.getDeltaMovement().y == 0.0, "with the hold ON again the ship is still moving vertically: " + ship.getDeltaMovement().y);
                    y[0] = ship.getY();
                })
                .thenExecuteAfter(10, () -> helper.assertTrue(ship.getY() == y[0], "the ship drifted after the hold came back on"))
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ walking on a flying ship

    /** A hull-local position (x, y above the ship origin, z) of a world point, in the pose the ship had at {@code shipPos} / {@code yaw}. */
    private static Vec3 hullLocal(Vec3 world, Vec3 shipPos, float yaw) {
        double a = Math.toRadians(yaw);
        double rx = world.x - shipPos.x;
        double rz = world.z - shipPos.z;
        return new Vec3(rx * Math.cos(a) + rz * Math.sin(a), world.y - shipPos.y, -rx * Math.sin(a) + rz * Math.cos(a));
    }

    /** A real (connected) ServerPlayer, the kind whose own client moves them, seated at the Helm of a freshly launched Fighter. */
    @SuppressWarnings("removal")
    private static net.minecraft.server.level.ServerPlayer realPilotOnAShip(GameTestHelper helper, AirshipEntity[] shipOut) {
        var sp = helper.makeMockServerPlayerInLevel();
        BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 40));
        helper.assertTrue(ShipKitItem.deploy(helper.getLevel(), ShipClass.FIGHTER, helm, Direction.NORTH), "no room for the ship");
        var ship = com.nkaralus.airship.ship.ShipLauncher.launch(helper.getLevel(), helm, sp);
        helper.assertTrue(ship != null && ship.isPilot(sp), "the player is not the pilot");
        shipOut[0] = ship;
        return sp;
    }

    /**
     * The reported bug: step off the Helm of a ship that is underway and you fall through the deck. The player's CLIENT does the walking, so this plays the
     * client: every tick vanilla gravity pulls the player into the deck, then ClientDeck's carry (carryLocalPlayer) runs. They must stay on the ground on
     * top of the deck, in the same place on the hull, while the ship really moves under them, and the server must not move them as well.
     */
    @GameTest(template = EMPTY, timeoutTicks = 200)
    public static void aDismountedPlayerStaysOnTheDeckOfAFlyingShipAndMovesWithIt(GameTestHelper helper) {
        AirshipEntity[] holder = new AirshipEntity[1];
        var sp = realPilotOnAShip(helper, holder);
        AirshipEntity ship = holder[0];
        ship.setDeltaMovement(0.0, 0.0, -0.8);                              // underway, nobody at the wheel after this: it coasts about five blocks
        ship.refreshCarryReference();                                       // ClientDeck does this every tick while the player rides
        helper.assertTrue(order(sp, ShipCommand.LEAVE_HELM), "Exit Helm did nothing");
        helper.assertTrue(!sp.isPassenger(), "the pilot is still in the seat");
        Vec3 startShip = ship.position();
        Vec3 expectedLocal = new Vec3(0.0, 0.05, 1.0);                       // one block behind the Helm
        helper.startSequence()
                .thenExecuteFor(30, () -> {
                    ship.carryLocalPlayer(sp);                               // what ClientDeck does after the player's own movement, every client tick
                    Vec3 local = hullLocal(sp.position(), ship.position(), ship.getYRot());
                    String state = "tick " + ship.tickCount + ": player " + sp.position() + " ship " + ship.position() + " local " + local
                            + " onGround " + sp.onGround() + " delta " + sp.getDeltaMovement() + " passenger " + sp.isPassenger();
                    helper.assertTrue(sp.onGround(), "the player is not on the ground at " + state);
                    helper.assertTrue(Math.abs(local.y) < 0.06, "the player fell through or floats: " + state);
                    helper.assertTrue(Math.abs(local.x - expectedLocal.x) < 0.1 && Math.abs(local.z - expectedLocal.z) < 0.1,
                            "the player slid on the hull to " + local + " (expected about " + expectedLocal + ") at tick " + ship.tickCount);
                    helper.assertTrue(sp.getDeltaMovement().y == 0.0, "gravity piled up under the player: " + sp.getDeltaMovement().y);
                    sp.setDeltaMovement(sp.getDeltaMovement().add(0.0, -0.08, 0.0));      // the client's next gravity step pulls them into the deck again
                    sp.setPos(sp.getX(), sp.getY() + sp.getDeltaMovement().y, sp.getZ());
                })
                .thenExecute(() -> helper.assertTrue(ship.position().distanceTo(startShip) > 2.0, "the ship barely moved: " + ship.position().distanceTo(startShip) + " blocks"))
                .thenSucceed();
    }

    /**
     * The same maths on both sides, and the server leaves real players alone: a ServerPlayer is not carried by the server (their client does it, and a
     * server that also moved them would rubber-band them every tick), while carryEntity keeps a standing entity on the deck, turns and moves it with the
     * hull, pushes it out of a cabin wall and carries it while it jumps over the deck.
     */
    @GameTest(template = EMPTY, timeoutTicks = 100)
    public static void theServerLeavesRealPlayersToTheirClientAndTheCarryKeepsThemOnTheHull(GameTestHelper helper) {
        AirshipEntity[] holder = new AirshipEntity[1];
        var sp = realPilotOnAShip(helper, holder);
        AirshipEntity ship = holder[0];
        order(sp, ShipCommand.LEAVE_HELM);
        ship.setDeltaMovement(0.0, 0.0, -0.5);
        Vec3[] before = {null};
        helper.startSequence()
                .thenIdle(1)
                .thenExecute(() -> before[0] = sp.position())
                .thenIdle(4)
                .thenExecute(() -> {
                    helper.assertTrue(ship.position().z < sp.getZ() + 5.0 && ship.getDeltaMovement().horizontalDistance() > 0.0, "the ship is not moving");
                    helper.assertTrue(sp.position().equals(before[0]), "the SERVER moved a real player (" + before[0] + " -> " + sp.position() + "): it would fight their client");
                    ship.setDeltaMovement(Vec3.ZERO);
                })
                .thenExecute(() -> {
                    // 1. standing: the ship moves 0.6 / 0.3 / -0.9 and turns 30 degrees while gravity has pulled the player 0.2 into the deck
                    Vec3 spot = localToWorld(ship, 0.0, 0.05, 1.0);
                    sp.setPos(spot.x, spot.y, spot.z);
                    sp.setYRot(10.0f);
                    Vec3 prev = ship.position();
                    float prevYaw = ship.getYRot();
                    Vec3 localBefore = hullLocal(sp.position(), prev, prevYaw);
                    ship.setPos(prev.add(0.6, 0.3, -0.9));
                    ship.setYRot(prevYaw + 30.0f);
                    sp.setPos(sp.getX(), sp.getY() - 0.2, sp.getZ());
                    sp.setDeltaMovement(0.0, -0.3, 0.0);
                    helper.assertTrue(ship.carryEntity(sp, prev, prevYaw), "a standing player was not carried");
                    Vec3 localAfter = hullLocal(sp.position(), ship.position(), ship.getYRot());
                    helper.assertTrue(sp.onGround() && Math.abs(localAfter.y) < 1.0e-6, "not snapped onto the deck: " + localAfter);
                    helper.assertTrue(Math.abs(localAfter.x - localBefore.x) < 0.02 && Math.abs(localAfter.z - localBefore.z) < 0.02, "slid on the hull: " + localBefore + " -> " + localAfter);
                    helper.assertTrue(Math.abs(sp.getYRot() - 40.0f) < 0.01f, "the player did not turn with the ship: yaw " + sp.getYRot());
                    helper.assertTrue(sp.getDeltaMovement().y == 0.0, "downward speed was not cancelled");

                    // 2. a cabin wall (a full log at hull-local 3, 0, -1): a player pushed into it is moved out, not through it
                    ship.setYRot(0.0f);
                    Vec3 wallSpot = localToWorld(ship, 2.8, 0.0, -1.0);
                    sp.setPos(wallSpot.x, wallSpot.y, wallSpot.z);
                    sp.setDeltaMovement(Vec3.ZERO);
                    helper.assertTrue(ship.carryEntity(sp, ship.position(), 0.0f), "a player inside a wall was not pushed out");
                    Vec3 pushed = hullLocal(sp.position(), ship.position(), 0.0f);
                    helper.assertTrue(pushed.x + sp.getBbWidth() / 2.0 <= 2.5 + 0.01, "the player is still inside the wall: hull x " + pushed.x);

                    // 3. a jump: a metre over the deck and rising, the player keeps their place on the hull while the ship moves
                    Vec3 air = localToWorld(ship, 0.0, 1.2, 1.0);
                    sp.setPos(air.x, air.y, air.z);
                    sp.setDeltaMovement(0.0, 0.3, 0.0);
                    Vec3 p0 = ship.position();
                    ship.setPos(p0.add(0.5, 0.0, -0.8));
                    helper.assertTrue(ship.carryEntity(sp, p0, 0.0f), "a jumping player was left behind by the ship");
                    helper.assertTrue(Math.abs(sp.getX() - (air.x + 0.5)) < 0.02 && Math.abs(sp.getZ() - (air.z - 0.8)) < 0.02, "the jumping player did not move with the ship: " + sp.position());
                    helper.assertTrue(sp.getDeltaMovement().y == 0.3, "a jump was cut short");
                })
                .thenSucceed();
    }
}
