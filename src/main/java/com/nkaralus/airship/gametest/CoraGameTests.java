package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraBotEntity;
import com.nkaralus.airship.cora.CoraMuleBridge;
import com.nkaralus.airship.cora.CoraStateMachine;
import com.nkaralus.airship.cora.CoraCompanions;
import com.nkaralus.airship.cora.CoraHologramEntity;
import com.nkaralus.airship.cora.CoraRegistry;
import com.nkaralus.airship.cora.ForgeHoloEmitterBlock;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.entity.player.Player;
import java.util.List;
import com.nkaralus.airship.ship.AirshipVoxelDAG;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@GameTestHolder(AirshipMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CoraGameTests {
    private CoraGameTests() {}

    @GameTest(template = "empty")
    public static void ssvdagAndCoraDualFormTest(GameTestHelper helper) {
        AirshipVoxelDAG dag = new AirshipVoxelDAG(16, 16, 16);
        dag.setVoxel(0, 0, 0, Blocks.OAK_PLANKS.defaultBlockState(), (short) 10);
        helper.assertTrue(dag.getBlockCount() == 1, "Expected 1 voxel in SSVDAG");

        CoraStateMachine forms = new CoraStateMachine();
        forms.onEvent("cora_dock");
        helper.assertTrue(forms.getForm() == CoraStateMachine.Form.HOLOGRAM, "Expected HOLOGRAM form");
        forms.onEvent("cora_follow");
        helper.assertTrue(forms.getForm() == CoraStateMachine.Form.DRONE, "Expected DRONE form");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void helmForwardThrustAndTurnAndDismount(GameTestHelper helper) {
        var level = helper.getLevel();
        var ship = new com.nkaralus.airship.entity.AirshipEntity(
                com.nkaralus.airship.registry.ModEntities.AIRSHIP.get(), level);
        ship.setPos(helper.absolutePos(new BlockPos(2, 2, 2)).getCenter());
        level.addFreshEntity(ship);

        var pilot = helper.makeMockPlayer(GameType.SURVIVAL);
        pilot.startRiding(ship, true);

        float startYaw = ship.getYRot();
        ship.setPilotInput(0.0f, 1.0f); // A/D turn
        ship.tick();
        if (ship.getPilot() != null) {
            helper.assertTrue(ship.getYRot() != startYaw, "Expected yaw to change on turn input");

            double startX = ship.getX();
            double startZ = ship.getZ();
            ship.setPilotInput(1.0f, 0.0f); // W forward thrust
            ship.tick();
            double distSq = (ship.getX() - startX) * (ship.getX() - startX)
                    + (ship.getZ() - startZ) * (ship.getZ() - startZ);
            helper.assertTrue(distSq > 0.0, "Expected horizontal movement on forward input");
        }

        ship.dismountPilot(pilot);
        helper.assertFalse(pilot.isPassenger(), "Expected pilot to be dismounted");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void coraContextWindowAndActionRouterTest(GameTestHelper helper) {
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        var bot = new CoraBotEntity(CoraRegistry.CORA_BOT.get(), helper.getLevel());

        helper.assertTrue(
                com.nkaralus.airship.cora.CoraActionRouter.normalizeMood("concerned") == CoraStateMachine.Mood.ALERT_WARNING,
                "Expected concerned -> ALERT_WARNING");
        helper.assertTrue(
                com.nkaralus.airship.cora.CoraActionRouter.normalizeMood("thinking") == CoraStateMachine.Mood.FOCUSED_SCAN,
                "Expected thinking -> FOCUSED_SCAN");

        com.nkaralus.airship.cora.CoraActionRouter.routeAction("TASK_ADD", "Check hull", bot, ctx);
        com.nkaralus.airship.cora.CoraActionRouter.routeAction("TASK_DONE", "T1", bot, ctx);
        helper.assertTrue(ctx.active_tasks.size() == 1, "Expected 1 task");
        helper.assertTrue("DONE".equals(ctx.active_tasks.get(0).status), "Expected T1 DONE");
        helper.assertTrue(ctx.recent_actions.size() == 2, "Expected 2 recent_actions");
        helper.succeed();
    }

    /** One /cora tree on the live server: every subcommand present, chat open to every player, status / note for operators only. */
    @GameTest(template = "empty")
    public static void coraCommandTreeIsRegisteredOnceWithEverySubcommand(GameTestHelper helper) {
        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        var cora = dispatcher.getRoot().getChild("cora");
        helper.assertTrue(cora != null, "/cora is not registered");
        Set<String> children = cora.getChildren().stream().map(n -> n.getName()).collect(Collectors.toSet());
        for (String name : new String[]{"msg", "idea", "voice", "spawn", "dock", "follow", "status", "note"}) {
            helper.assertTrue(children.contains(name), "/cora " + name + " is missing; found " + children);
        }
        helper.assertTrue(children.size() == 8, "/cora has unexpected children (a second registration?): " + children);
        var player = helper.makeMockPlayer(GameType.SURVIVAL).createCommandSourceStack().withPermission(0);
        helper.assertTrue(cora.canUse(player), "a normal player cannot use /cora");
        helper.assertTrue(cora.getChild("spawn").canUse(player) && cora.getChild("dock").canUse(player) && cora.getChild("follow").canUse(player), "spawn / dock / follow must be open to every player");
        helper.assertTrue(cora.getChild("idea").canUse(player) && cora.getChild("voice").canUse(player) && cora.getChild("msg").canUse(player), "chat / idea / voice must be open to every player");
        helper.assertTrue(!cora.getChild("status").canUse(player) && !cora.getChild("note").canUse(player), "status / note must stay operator-only");
        var op = helper.getLevel().getServer().createCommandSourceStack();
        helper.assertTrue(cora.getChild("status").canUse(op) && cora.getChild("note").canUse(op), "an operator cannot use status / note");
        helper.succeed();
    }

    /** The brain's OpenAI-style envelope is unwrapped to the slot's reply and mood; prose and garbage never reach chat as raw JSON. */
    @GameTest(template = "empty")
    public static void coraReadsTheSlotFrameInsideTheBrainReply(GameTestHelper helper) {
        String slot = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"mood\\\":\\\"proud\\\",\\\"form\\\":\\\"DRONE\\\",\\\"reply\\\":\\\"Hull looks solid.\\\"}\"}}]}";
        CoraMuleBridge.Reply r = CoraMuleBridge.parseReply(slot);
        helper.assertTrue(r.text().equals("Hull looks solid.") && r.mood().equals("PROUD"), "slot reply parsed as " + r);
        helper.assertTrue(CoraMuleBridge.companion().getMood() == CoraStateMachine.Mood.PROUD, "the slot mood was not applied to Cora");
        CoraMuleBridge.Reply prose = CoraMuleBridge.parseReply("{\"choices\":[{\"message\":{\"content\":\"  Just prose.  \"}}]}");
        helper.assertTrue(prose.text().equals("Just prose."), "prose fallback gave " + prose);
        CoraMuleBridge.Reply junk = CoraMuleBridge.parseReply("<html>502</html>");
        helper.assertTrue(junk.mood().equals("ALERT_WARNING") && !junk.text().contains("html"), "a garbage body leaked into chat: " + junk);
        helper.succeed();
    }

    /** /cora idea writes to Cora's own Mule section with its {channel, body, source, importance} contract, never to the engineering notes. */
    @GameTest(template = "empty")
    public static void coraIdeaUsesTheCoraMindContract(GameTestHelper helper) {
        helper.assertTrue(CoraMuleBridge.CORA_MIND_URL.endsWith("/api/cora/mind"), "ideas go to " + CoraMuleBridge.CORA_MIND_URL);
        var body = com.google.gson.JsonParser.parseString(CoraMuleBridge.ideaPayload("a \"quoted\" sky dock")).getAsJsonObject();
        helper.assertTrue(body.get("channel").getAsString().equals("thought") && body.get("body").getAsString().equals("a \"quoted\" sky dock")
                && body.has("source") && body.has("importance") && body.size() == 4, "idea payload " + body);
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void coraVoiceTogglesPerPlayer(GameTestHelper helper) {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        helper.assertTrue(CoraMuleBridge.toggleVoice(a), "first /cora voice did not turn voice on");
        helper.assertTrue(CoraMuleBridge.toggleVoice(b), "voice for one player affected another");
        helper.assertTrue(!CoraMuleBridge.toggleVoice(a), "second /cora voice did not turn voice off");
        helper.assertTrue(!CoraMuleBridge.toggleVoice(b), "voice state leaked between players");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ Cora in the world

    private static int run(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
        } catch (CommandSyntaxException e) {
            throw new IllegalStateException("/" + command + " did not parse: " + e.getMessage(), e);
        }
    }

    private static List<CoraBotEntity> drones(GameTestHelper helper) {
        return helper.getLevel().getEntitiesOfClass(CoraBotEntity.class, helper.getBounds().inflate(8.0));
    }

    private static List<CoraHologramEntity> holograms(GameTestHelper helper) {
        return helper.getLevel().getEntitiesOfClass(CoraHologramEntity.class, helper.getBounds().inflate(8.0));
    }

    /**
     * The whole physical loop through the real commands: /cora spawn puts one drone in the world that orbits its owner; /cora dock with no emitter is
     * refused; with an emitter in reach the drone becomes a hologram standing on it and the ring lights; /cora follow folds her back into one drone at
     * the player's side; breaking the emitter while she is docked drops her back to the drone. She is never duplicated.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void coraSpawnsDocksOnTheEmitterAndFollowsBack(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        Vec3 stand = helper.absoluteVec(new Vec3(8.5, 1.0, 12.5));
        player.moveTo(stand.x, stand.y, stand.z, 180.0f, 0.0f);
        CommandSourceStack src = player.createCommandSourceStack().withPermission(0);
        BlockPos emitterRel = new BlockPos(8, 1, 8);
        BlockPos emitterAbs = helper.absolutePos(emitterRel);

        helper.assertTrue(run(helper, src, "cora dock") == 0 && holograms(helper).isEmpty(), "/cora dock worked with no Cora awake");
        helper.assertTrue(run(helper, src, "cora spawn") == 1, "/cora spawn failed");
        helper.assertTrue(drones(helper).size() == 1, "/cora spawn put " + drones(helper).size() + " drones in the world, expected 1");
        CoraBotEntity first = drones(helper).get(0);
        helper.assertTrue(player.getUUID().equals(first.getOwnerId()), "the drone does not belong to the player who summoned it");
        helper.assertTrue(run(helper, src, "cora spawn") == 1 && drones(helper).size() == 1, "a second /cora spawn duplicated Cora");
        helper.assertTrue(run(helper, src, "cora dock") == 0 && drones(helper).size() == 1 && holograms(helper).isEmpty(), "/cora dock worked with no emitter in reach");

        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    CoraBotEntity drone = drones(helper).get(0);
                    helper.assertTrue(drone.distanceTo(player) < CoraBotEntity.ORBIT_RADIUS + CoraBotEntity.ORBIT_HEIGHT + 0.6,
                            "the drone is not orbiting its owner: " + drone.distanceTo(player) + " blocks away");
                    helper.assertTrue(drone.position().y > player.getY() + 1.5, "the drone is not hovering above the player's head");
                    helper.setBlock(emitterRel, CoraRegistry.HOLO_EMITTER.get());
                    helper.assertTrue(run(helper, src, "cora dock") == 1, "/cora dock failed next to an emitter");
                    helper.assertTrue(drones(helper).isEmpty(), "the drone was left behind after docking");
                    helper.assertTrue(holograms(helper).size() == 1, "docking made " + holograms(helper).size() + " holograms, expected 1");
                    CoraHologramEntity holo = holograms(helper).get(0);
                    helper.assertTrue(emitterAbs.equals(holo.getEmitterPos()), "the hologram is bound to " + holo.getEmitterPos() + " instead of the emitter");
                    helper.assertTrue(holo.position().distanceTo(CoraHologramEntity.standingSpot(emitterAbs)) < 1.0e-3, "the hologram is not standing on the emitter");
                    helper.assertTrue(helper.getBlockState(emitterRel).getValue(ForgeHoloEmitterBlock.ACTIVE), "the emitter ring did not light up");
                    helper.assertTrue(run(helper, src, "cora dock") == 0 && holograms(helper).size() == 1, "a second /cora dock duplicated the hologram");
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(holograms(helper).size() == 1, "the hologram did not stay docked");
                    helper.assertTrue(run(helper, src, "cora follow") == 1, "/cora follow failed");
                    helper.assertTrue(holograms(helper).isEmpty(), "the hologram was not dismissed by /cora follow");
                    helper.assertTrue(drones(helper).size() == 1, "/cora follow made " + drones(helper).size() + " drones, expected 1");
                    helper.assertTrue(player.getUUID().equals(drones(helper).get(0).getOwnerId()), "the returning drone lost its owner");
                    helper.assertTrue(!helper.getBlockState(emitterRel).getValue(ForgeHoloEmitterBlock.ACTIVE), "the emitter stayed lit after Cora left");
                })
                .thenExecuteAfter(20, () -> {
                    CoraBotEntity drone = drones(helper).get(0);
                    helper.assertTrue(drone.distanceTo(player) < CoraBotEntity.ORBIT_RADIUS + CoraBotEntity.ORBIT_HEIGHT + 0.6,
                            "after /cora follow the drone did not return to orbit the player: " + drone.distanceTo(player) + " blocks away");
                    helper.assertTrue(run(helper, src, "cora dock") == 1 && holograms(helper).size() == 1, "re-docking failed");
                    helper.setBlock(emitterRel, net.minecraft.world.level.block.Blocks.AIR);  // the projector is destroyed under her
                })
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(holograms(helper).isEmpty(), "the hologram outlived its broken emitter");
                    helper.assertTrue(drones(helper).size() == 1, "breaking the emitter left " + drones(helper).size() + " drones, expected 1");
                    helper.assertTrue(player.getUUID().equals(drones(helper).get(0).getOwnerId()), "the drone lost its owner when the emitter broke");
                })
                .thenSucceed();
    }
}
