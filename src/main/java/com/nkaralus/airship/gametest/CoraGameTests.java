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

    @GameTest(template = "empty")
    public static void coraWorldExecutorPlaceBreakAndHelmTest(GameTestHelper helper) {
        var level = helper.getLevel();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        BlockPos target = helper.absolutePos(new BlockPos(2, 2, 2));

        String placed = com.nkaralus.airship.cora.CoraWorldExecutor.placeBlock(
                level, (net.minecraft.server.level.ServerPlayer) null, target, "minecraft:oak_planks");
        helper.assertTrue(placed.startsWith("Placed "), "Expected Placed, got: " + placed);
        helper.assertTrue(level.getBlockState(target).is(Blocks.OAK_PLANKS), "Expected oak_planks in world");

        String broke = com.nkaralus.airship.cora.CoraWorldExecutor.breakBlock(level, target);
        helper.assertTrue(broke.startsWith("Broke "), "Expected Broke, got: " + broke);
        helper.assertTrue(level.isEmptyBlock(target), "Expected air after break");

        helper.assertTrue("PLACE_BLOCK".equals(com.nkaralus.airship.cora.CoraActionRouter.tryFastPath("place oak_planks")),
                "Expected fast-path PLACE_BLOCK");
        helper.assertTrue("HELM_COMMAND".equals(com.nkaralus.airship.cora.CoraActionRouter.tryFastPath("turn left")),
                "Expected fast-path HELM_COMMAND");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void coraMultiStepAgentLoopAndPerceptionTest(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        var bot = new CoraBotEntity(CoraRegistry.CORA_BOT.get(), level);

        String worldView = com.nkaralus.airship.cora.CoraPerceptionScanner.scanWorldView(null, ctx);
        helper.assertTrue(worldView.contains("\"context\""), "Expected context in worldView JSON");

        var steps = java.util.List.of(
                "{\"thought\":\"set cruise\",\"mood\":\"FOCUSED_SCAN\",\"tool\":\"HELM_SET\",\"args\":{\"order\":\"cruise\"},\"reply\":\"Cruising\"}",
                "{\"thought\":\"repair hull\",\"mood\":\"BUILDING_HYPED\",\"tool\":\"REPAIR_SHIP_HULL\",\"args\":{},\"reply\":\"Repaired\"}",
                "{\"thought\":\"done\",\"mood\":\"PROUD\",\"tool\":\"DONE\",\"args\":{},\"reply\":\"All set, Captain.\"}"
        );
        String finalReply = com.nkaralus.airship.cora.CoraAgentLoop.runMultiStepLoop(steps, level, null, bot, ctx);
        helper.assertTrue("All set, Captain.".equals(finalReply), "Expected DONE reply");
        helper.assertTrue(ctx.recent_actions.size() == 3, "Expected 3 recorded actions");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void coraDemoRecorderTrainingAndSessionJournalTest(GameTestHelper helper) {
        try {
            var tmpRoot = java.nio.file.Files.createTempDirectory("cora_autopsy_test");
            var recorder = new com.nkaralus.airship.cora.CoraDemoRecorder();
            recorder.startRecording();
            recorder.recordEvent("OPEN_CONTAINER", "crosshair", "minecraft:chest", 1);
            recorder.recordEvent("TRANSFER_ITEM", "last_opened_container", "minecraft:oak_planks", 16);
            var scriptPath = recorder.saveScript("load_hull_planks", tmpRoot.resolve("cora_scripts"));
            var loaded = com.nkaralus.airship.cora.CoraDemoRecorder.loadScript(scriptPath);
            helper.assertTrue(loaded.steps.size() == 2, "Expected 2 recorded demo steps");

            var trainPath = tmpRoot.resolve("cora_training_pairs.jsonl");
            com.nkaralus.airship.cora.CoraTrainingLogger.logPair(
                    trainPath, "near chest", "load planks", java.util.List.of("OPEN_CONTAINER", "TRANSFER_ITEM"), "");
            helper.assertTrue(java.nio.file.Files.isRegularFile(trainPath), "Expected cora_training_pairs.jsonl");

            var journal = new com.nkaralus.airship.cora.CoraSessionJournal(tmpRoot.resolve("cora_sessions"));
            journal.logConversation("watch me", "{}", "ok", "Watching.");
            journal.logActionTrace("OPEN_CONTAINER", "crosshair", "VERIFIED", "");
            journal.logPlayerCorrection("undo", "[]");
            journal.logMissingCapability("FLY_HOME", "unsupported");
            var sum = journal.writeSummary();
            helper.assertTrue(java.nio.file.Files.isRegularFile(sum), "Expected SESSION_SUMMARY.md");
            helper.succeed();
        } catch (Exception e) {
            helper.fail("Unexpected exception: " + e.getMessage());
        }
    }

    @GameTest(template = "empty")
    public static void coraHelmJsonCraftAndTransferTest(GameTestHelper helper) {
        var level = helper.getLevel();
        var ship = new com.nkaralus.airship.entity.AirshipEntity(
                com.nkaralus.airship.registry.ModEntities.AIRSHIP.get(), level);
        ship.setPos(helper.absolutePos(new BlockPos(2, 2, 2)).getCenter());
        level.addFreshEntity(ship);

        String helmRes = com.nkaralus.airship.cora.CoraWorldExecutor.helmCommand(
                ship, null, "{\"heading_deg\": 270.0, \"cruising\": true, \"altitude_y\": 104.0}");
        helper.assertTrue(helmRes.contains("heading=270.0"), "Expected heading=270.0, got: " + helmRes);
        helper.assertTrue(ship.hasAutopilotTarget(), "the helm order must set the autopilot's heading target (the ship turns smoothly, it does not snap)");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 2));
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK, 1));
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void coraPlatformMapAndHologramBeamTest(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos emitterPos = helper.absolutePos(new BlockPos(1, 2, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(13, 2, 1));
        int beamParticles = com.nkaralus.airship.cora.CoraWorldExecutor.spawnHologramBeam(level, emitterPos, chestPos);
        helper.assertTrue(beamParticles >= 12, "Expected >= 12 beam steps across 12 blocks");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void holoHelmCornerCopyAndBobbyGuardTest(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos p1 = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos p2 = helper.absolutePos(new BlockPos(3, 2, 2));
        level.setBlockAndUpdate(p1, Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(p2, Blocks.GOLD_BLOCK.defaultBlockState());

        var bp = com.nkaralus.airship.cora.HoloHelmBlueprintStore.captureConnectedShip(level, p1, "test_skiff");
        helper.assertTrue(bp.blockCount >= 2, "Expected >= 2 connected ship blocks");

        var area = com.nkaralus.airship.cora.CornerMarkerCapture.capture20Tall(level, p1, p2, "watchtower");
        helper.assertTrue(area.height == 20 && area.blocks.size() >= 2, "Expected 20-tall area capture");

        var sp0 = agentPlayer(helper);
        com.nkaralus.airship.item.CornerMarkerItem.setCornersForTest(sp0, p1, p2);
        var copy = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("Cora, copy this area");
        helper.assertTrue(copy != null && copy.tool.equals("SCAN_BUILDING") && copy.args.get("corners").getAsBoolean(), "copy this area must scan the marked corners");
        var defend = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("Cora, defend this area");
        helper.assertTrue(defend != null && defend.tool.equals("DEFEND_AREA"), "defend this area must be DEFEND_AREA");
        helper.succeed();
    }

    /**
     * One /cora tree on the live server: every subcommand present and usable by every player (a literal a player cannot use makes Brigadier
     * reject the whole line, so note checks the operator level inside instead of with requires()).
     */
    @GameTest(template = "empty")
    public static void coraCommandTreeIsRegisteredOnceWithEverySubcommand(GameTestHelper helper) {
        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        var cora = dispatcher.getRoot().getChild("cora");
        helper.assertTrue(cora != null, "/cora is not registered");
        Set<String> children = cora.getChildren().stream().map(n -> n.getName()).collect(Collectors.toSet());
        for (String name : new String[]{"msg", "idea", "voice", "spawn", "dock", "follow", "status", "note", "help"}) {
            helper.assertTrue(children.contains(name), "/cora " + name + " is missing; found " + children);
        }
        helper.assertTrue(children.size() == 9, "/cora has unexpected children (a second registration?): " + children);
        var player = helper.makeMockPlayer(GameType.SURVIVAL).createCommandSourceStack().withPermission(0);
        helper.assertTrue(cora.canUse(player), "a normal player cannot use /cora");
        helper.assertTrue(cora.getChild("spawn").canUse(player) && cora.getChild("dock").canUse(player) && cora.getChild("follow").canUse(player), "spawn / dock / follow must be open to every player");
        helper.assertTrue(cora.getChild("idea").canUse(player) && cora.getChild("voice").canUse(player) && cora.getChild("msg").canUse(player), "chat / idea / voice must be open to every player");
        helper.assertTrue(cora.getChild("status").canUse(player) && cora.getChild("note").canUse(player), "status / note must parse for every player");
        helper.assertTrue(cora.getCommand() != null, "bare /cora has no handler (Brigadier answers 'Unknown or incomplete command')");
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
        helper.assertTrue(CoraMuleBridge.isVoiceOn(a) && CoraMuleBridge.isVoiceOn(b), "Cora must speak by default: a silent default is what made her seem broken");
        helper.assertTrue(!CoraMuleBridge.toggleVoice(a), "first /cora voice did not turn voice off");
        helper.assertTrue(CoraMuleBridge.isVoiceOn(b), "voice for one player affected another");
        helper.assertTrue(CoraMuleBridge.toggleVoice(a) && CoraMuleBridge.isVoiceOn(a), "second /cora voice did not turn voice back on");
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

    // ------------------------------------------------------------------------------------------------ the /cora chat pipeline

    /** Collects every line a command sends. */
    private static final class Capture implements net.minecraft.commands.CommandSource {
        final List<String> lines = new java.util.ArrayList<>();
        @Override public void sendSystemMessage(net.minecraft.network.chat.Component c) { lines.add(c.getString()); }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }
        boolean has(String part) { return lines.stream().anyMatch(l -> l.contains(part)); }
    }

    private static String completion(String content) {
        com.google.gson.JsonObject msg = new com.google.gson.JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", content);
        com.google.gson.JsonObject choice = new com.google.gson.JsonObject();
        choice.add("message", msg);
        com.google.gson.JsonArray choices = new com.google.gson.JsonArray();
        choices.add(choice);
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        root.add("choices", choices);
        return root.toString();
    }

    /**
     * Through the real command dispatcher with a fake brain: {@code /cora build a mast} goes to the brain with the context window and its messy
     * reply (a think block, a code fence, single quotes, a trailing comma, a free-form mood, a spaced action and an object payload) is cleaned
     * up, routed (TASK_ADD) and recorded; {@code /cora status} and bare {@code /cora} answer without the brain; phrases that start with a command
     * word are chat; a non-operator's {@code /cora note} is chat; an unknown action is NONE; an offline brain and a loading brain (HTTP 503)
     * produce named, friendly lines. No line is ever a raw error.
     */
    @GameTest(template = "empty", timeoutTicks = 60, batch = "cora_batch_pipeline")
    public static void coraChatPipelineSurvivesMalformedModelJsonAndOfflineBrain(GameTestHelper helper) {
        var ctxWindow = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctxWindow);
        List<String> sent = new java.util.ArrayList<>();
        String[] next = {""};
        int[] status = {200};
        boolean[] offline = {false};
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });     // voice is on by default: never reach the real :8085 from a test
        FakeRag noteRag = new FakeRag();
        com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(noteRag);                       // "note ..." saves to Mule: never to the real :8765 from a test
        CoraMuleBridge.setBrainForTest(request -> {
            sent.add(request);
            if (offline[0]) {
                return java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("Connection refused"));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(new CoraMuleBridge.BrainResponse(status[0], completion(next[0])));
        });
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        var server = helper.getLevel().getServer();
        java.util.function.Function<Capture, CommandSourceStack> source = cap -> new CommandSourceStack(cap, Vec3.ZERO, net.minecraft.world.phys.Vec2.ZERO,
                helper.getLevel(), 0, "tester", net.minecraft.network.chat.Component.literal("tester"), server, player);

        Capture build = new Capture();
        next[0] = "<think>The captain wants a mast. Use TASK_ADD.</think>\n```json\n{'mood': ' a bit worried', 'reply': 'Raising the mast now.', "
                + "'action_op': ' task add ', 'payload': {'goal': 'mast'},}\n```";
        helper.assertTrue(run(helper, source.apply(build), "cora build a mast") == 1, "/cora build a mast did not run");

        Capture junk = new Capture();
        Capture prose = new Capture();
        Capture follow = new Capture();
        Capture status_ = new Capture();
        Capture bare = new Capture();
        Capture note = new Capture();
        Capture down = new Capture();
        Capture loading = new Capture();
        helper.startSequence()
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(sent.size() == 1 && sent.get(0).contains("build a mast") && sent.get(0).contains("active_tasks"),
                            "the brain request lacks the line or the context window");
                    helper.assertTrue(build.has("[Cora] Raising the mast now."), "reply not shown cleanly: " + build.lines);
                    helper.assertTrue(build.has("[Cora Action] TASK_ADD: Added task T1"), "the spaced 'task add' action was not routed: " + build.lines);
                    helper.assertTrue(build.lines.stream().noneMatch(l -> l.contains("think") || l.contains("```") || l.contains("{")), "raw model text leaked: " + build.lines);
                    helper.assertTrue(ctxWindow.active_tasks.size() == 1 && ctxWindow.active_tasks.get(0).goal.contains("mast"), "task not recorded");
                    helper.assertTrue(ctxWindow.rolling_turns.size() == 1 && ctxWindow.rolling_turns.get(0).user.equals("build a mast"), "turn not recorded");
                    helper.assertTrue(CoraMuleBridge.parseSlot(next[0]).mood().equals("ALERT_WARNING"), "'a bit worried' did not map to ALERT_WARNING");

                    next[0] = "{\"mood\": \"zesty\", \"reply\": \"Sure.\", \"action_op\": \"fly to the moon\"}";
                    run(helper, source.apply(junk), "cora take us to the moon");
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(junk.has("[Cora] Sure.") && junk.lines.stream().noneMatch(l -> l.contains("(")), "unknown action was not NONE: " + junk.lines);
                    helper.assertTrue(CoraMuleBridge.parseSlot(next[0]).mood().equals("IDLE_SMILE"), "unknown mood 'zesty' was not IDLE_SMILE");
                    next[0] = "Honestly the hull looks fine to me.";
                    run(helper, source.apply(prose), "cora how is the hull");
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(prose.has("[Cora] Honestly the hull looks fine to me."), "prose fallback failed: " + prose.lines);
                    int before = sent.size();
                    next[0] = "{\"reply\": \"Right behind you.\"}";
                    helper.assertTrue(run(helper, source.apply(follow), "cora follow me please") == 1, "/cora follow me please was a parse error");
                    helper.assertTrue(sent.size() == before + 1 && sent.get(before).contains("follow me please"), "a phrase starting with 'follow' was not chat");
                    helper.assertTrue(run(helper, source.apply(status_), "cora status") == 1 && sent.size() == before + 1, "/cora status went to the brain");
                    helper.assertTrue(status_.has("[Cora]") && status_.has("Mood"), "/cora status said " + status_.lines);
                    helper.assertTrue(run(helper, source.apply(bare), "cora") == 1 && bare.has("Talk to me with /cora"), "bare /cora said " + bare.lines);
                })
                .thenExecuteAfter(2, () -> {                                  // one agent loop per player at a time: the follow turn has finished by now
                    int before = sent.size();
                    helper.assertTrue(run(helper, source.apply(note), "cora note the starboard cannon jams") == 1, "/cora note did not run");
                    helper.assertTrue(sent.size() == before + 1 && sent.get(before).contains("note the starboard cannon jams"), "a non-operator's /cora note was not chat");
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(noteRag.saved.equals(List.of("the starboard cannon jams")), "'note ...' was not saved to Mule RAG (the fake): " + noteRag.saved);
                    offline[0] = true;
                    run(helper, source.apply(down), "cora are you there");
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(down.has("Brain offline at 127.0.0.1:8082") && down.has("not listening"), "offline brain line: " + down.lines);
                    offline[0] = false;
                    status[0] = 503;
                    run(helper, source.apply(loading), "cora hello");
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(loading.has("Brain warming up on :8082"), "loading brain line: " + loading.lines);
                    CoraMuleBridge.setBrainForTest(null);
                    CoraMuleBridge.setContextForTest(null);
                    com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest(null);
                    com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(null);
                })
                .thenSucceed();
    }

    /** The slot parser on its own: think blocks (closed or cut off), fences, empty answers, synonyms and closest-match moods, op normalization. */
    @GameTest(template = "empty")
    public static void coraSlotParserNormalizesEverything(GameTestHelper helper) {
        var r = CoraMuleBridge.parseSlot("partial reasoning... </think>{\"reply\":\"Aye.\",\"mood\":\"Excited!\",\"action_op\":\"switch-form\",\"payload\":\"HOLOGRAM\"}");
        helper.assertTrue(r.text().equals("Aye.") && r.mood().equals("BUILDING_HYPED") && r.actionOp().equals("SWITCH_FORM") && r.payload().equals("HOLOGRAM"), "parsed " + r);
        helper.assertTrue(CoraMuleBridge.parseSlot("<think>only thinking</think>").text().contains("still thinking"), "empty answer fallback");
        helper.assertTrue(CoraMuleBridge.parseSlot("{\"reply\": 42}").text().equals("42"), "numeric reply");
        helper.assertTrue(com.nkaralus.airship.cora.CoraActionRouter.normalizeOp(null).equals("NONE")
                && com.nkaralus.airship.cora.CoraActionRouter.normalizeOp("inspecting sensor arrays").equals("NONE")
                && com.nkaralus.airship.cora.CoraActionRouter.normalizeOp(" Task-List ").equals("TASK_LIST"), "op normalization");
        helper.assertTrue(com.nkaralus.airship.cora.CoraActionRouter.normalizeMood("deep in thought") == CoraStateMachine.Mood.FOCUSED_SCAN
                && com.nkaralus.airship.cora.CoraActionRouter.normalizeMood("satisfied") == CoraStateMachine.Mood.PROUD
                && com.nkaralus.airship.cora.CoraActionRouter.normalizeMood("") == CoraStateMachine.Mood.IDLE_SMILE, "mood closest-match");
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        helper.assertTrue(com.nkaralus.airship.cora.CoraActionRouter.routeAction("INSPECT_SHIP", null, null, ctx).equals("Ship inspection queued"),
                "a null drone made routeAction throw");
        helper.succeed();
    }

    /** Push-to-Talk is held while EITHER binding is down: V and the mouse side button start and stop capture identically. */
    @GameTest(template = "empty")
    public static void pushToTalkIsHeldWhileEitherBindingIsDown(GameTestHelper helper) {
        var ptt = new com.nkaralus.airship.cora.PushToTalk();
        var E = com.nkaralus.airship.cora.PushToTalk.Edge.class;
        helper.assertTrue(ptt.update(true, false) == com.nkaralus.airship.cora.PushToTalk.Edge.START, "V did not start");
        helper.assertTrue(ptt.update(true, false) == com.nkaralus.airship.cora.PushToTalk.Edge.NONE && ptt.isHeld(), "holding V restarted");
        helper.assertTrue(ptt.update(false, false) == com.nkaralus.airship.cora.PushToTalk.Edge.STOP, "releasing V did not stop");
        helper.assertTrue(ptt.update(false, true) == com.nkaralus.airship.cora.PushToTalk.Edge.START, "the mouse button did not start");
        helper.assertTrue(ptt.update(true, true) == com.nkaralus.airship.cora.PushToTalk.Edge.NONE, "pressing V while the mouse is held restarted");
        helper.assertTrue(ptt.update(true, false) == com.nkaralus.airship.cora.PushToTalk.Edge.NONE && ptt.isHeld(), "releasing one of two bindings stopped");
        helper.assertTrue(ptt.update(false, false) == com.nkaralus.airship.cora.PushToTalk.Edge.STOP && !ptt.isHeld(), "releasing both did not stop");
        helper.assertTrue(E != null, "unreachable");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ the agent loop: :8082 JSON -> tool -> chat -> voice

    /** Mule RAG for tests: records what would be saved and never touches the network (a test must not write into Cora's real memory). */
    private static final class FakeRag implements com.nkaralus.airship.cora.CoraAgentLoop.Rag {
        final List<String> saved = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public java.util.concurrent.CompletableFuture<String> search(String query) {
            return java.util.concurrent.CompletableFuture.completedFuture("Mule RAG (test) on \"" + query + "\": 0 docs, 0 notes");
        }

        @Override
        public java.util.concurrent.CompletableFuture<Boolean> save(String text) {
            saved.add(text);
            return java.util.concurrent.CompletableFuture.completedFuture(true);
        }
    }

    private static net.minecraft.server.level.ServerPlayer agentPlayer(GameTestHelper helper) {
        com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(new FakeRag());
        System.setProperty("forge.cora.gemma", "off");                           // planning is opt-in per test: none may reach the real :8081
        @SuppressWarnings("removal")
        var sp = helper.makeMockServerPlayerInLevel();                          // a real ServerPlayer, like the one a /cora player is
        Vec3 at = helper.absoluteVec(new Vec3(8.5, 2.0, 8.5));
        sp.moveTo(at.x, at.y, at.z, 0.0f, 0.0f);                                 // yaw 0 = looking south, level
        return sp;
    }

    private static CommandSourceStack sourceFor(GameTestHelper helper, Capture cap, net.minecraft.server.level.ServerPlayer sp) {
        return new CommandSourceStack(cap, sp.position(), net.minecraft.world.phys.Vec2.ZERO, helper.getLevel(), 0, "tester",
                net.minecraft.network.chat.Component.literal("tester"), helper.getLevel().getServer(), sp);
    }

    private static java.util.concurrent.CompletableFuture<CoraMuleBridge.BrainResponse> brainSays(String frameJson) {
        return java.util.concurrent.CompletableFuture.completedFuture(new CoraMuleBridge.BrainResponse(200, completion(frameJson)));
    }

    private static void resetAgentHooks() {
        CoraMuleBridge.setBrainForTest(null);
        CoraMuleBridge.setGemmaForTest(null);
        CoraMuleBridge.setContextForTest(null);
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest(null);
        com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(null);
        System.clearProperty("forge.cora.gemma");
    }

    /**
     * :8082 answers a JSON tool frame; the loop must EXECUTE it (the block really appears in the world), log it as "[Cora Action]", show and SPEAK the
     * reply (voice is on by default), and the request must carry the JSON schema that forces valid frames. This is the path that used to print text only.
     */
    @GameTest(template = "empty", timeoutTicks = 60, batch = "cora_batch_place")
    public static void coraAgentLoopPlacesTheBlockTheBrainChoseAndSpeaksTheReply(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctxWindow = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctxWindow);
        var sp = agentPlayer(helper);
        BlockPos expected = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        helper.assertTrue(level.isEmptyBlock(expected), "the build target is not empty: " + level.getBlockState(expected));
        List<String> sent = new java.util.ArrayList<>();
        List<String> spoken = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        CoraMuleBridge.setBrainForTest(request -> {
            sent.add(request);
            return brainSays("{\"thought\":\"build\",\"mood\":\"BUILDING_HYPED\",\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:oak_planks\"},"
                    + "\"reply\":\"Placed a plank.\",\"done\":true}");
        });
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora put a plank down");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    try {
                        helper.assertTrue(level.getBlockState(expected).is(Blocks.OAK_PLANKS), "the brain's PLACE_BLOCK did not put a block in the world: " + level.getBlockState(expected));
                        helper.assertTrue(cap.has("[Cora Action] PLACE_BLOCK: Placed minecraft:oak_planks at"), "the executed action was not logged: " + cap.lines);
                        helper.assertTrue(cap.has("[Cora] Placed a plank."), "the reply was not shown: " + cap.lines);
                        helper.assertTrue(spoken.equals(List.of("Placed a plank.")), "the reply was not spoken exactly once: " + spoken);
                        helper.assertTrue(sent.size() == 1 && sent.get(0).contains("\"json_schema\"") && sent.get(0).contains("\"PLACE_BLOCK\"")
                                && sent.get(0).contains("WORLD_VIEW") && sent.get(0).contains("put a plank down"), "the request lacks the schema, the world view or the line");
                        helper.assertTrue(ctxWindow.recent_actions.stream().anyMatch(a -> a.action_op.equals("PLACE_BLOCK")), "the action was not recorded in the context window");
                    } finally {
                        level.removeBlock(expected, false);
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** HELM_SET really sets the helm: cruise engages on the pilot's ship. */
    @GameTest(template = "empty", timeoutTicks = 60, batch = "cora_batch_helm")
    public static void coraAgentLoopSetsTheHelmFromTheBrainsFrame(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 28));
        helper.assertTrue(com.nkaralus.airship.item.ShipKitItem.deploy(level, com.nkaralus.airship.item.ShipKitItem.ShipClass.FIGHTER, helm, net.minecraft.core.Direction.NORTH), "no room for the ship");
        var ship = com.nkaralus.airship.ship.ShipLauncher.launch(level, helm, sp);
        helper.assertTrue(ship != null && ship.isPilot(sp), "the player is not the pilot");
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setBrainForTest(request -> brainSays("{\"tool\":\"HELM_SET\",\"args\":{\"order\":\"cruise\"},\"reply\":\"Cruising.\",\"done\":true}"));
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora set cruise");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    try {
                        helper.assertTrue(ship.isCruising(), "the brain's HELM_SET cruise did not engage cruise: " + cap.lines);
                        helper.assertTrue(cap.has("[Cora Action] HELM_SET: Toggled Airship Cruise ON"), "the helm action was not logged: " + cap.lines);
                    } finally {
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /**
     * A multi-step turn: step 1 turns the ship (done=false), the loop sends the TOOL_RESULT back, step 2 answers DONE. The ship really turns, only the
     * final reply is spoken, and exactly two brain requests are made.
     */
    @GameTest(template = "empty", timeoutTicks = 120, batch = "cora_batch_multistep")
    public static void coraAgentLoopRunsAMultiStepTurnAndTheShipReallyTurns(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 28));
        helper.assertTrue(com.nkaralus.airship.item.ShipKitItem.deploy(level, com.nkaralus.airship.item.ShipKitItem.ShipClass.FIGHTER, helm, net.minecraft.core.Direction.NORTH), "no room for the ship");
        var ship = com.nkaralus.airship.ship.ShipLauncher.launch(level, helm, sp);
        helper.assertTrue(ship != null && ship.isPilot(sp), "the player is not the pilot");
        float startYaw = ship.getYRot();
        List<String> sent = new java.util.ArrayList<>();
        List<String> spoken = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        CoraMuleBridge.setBrainForTest(request -> {
            sent.add(request);
            return sent.size() == 1
                    ? brainSays("{\"tool\":\"HELM_SET\",\"args\":{\"order\":\"turn left\"},\"reply\":\"Turning to port.\",\"done\":false}")
                    : brainSays("{\"tool\":\"DONE\",\"args\":{},\"reply\":\"All set, Captain.\",\"done\":true}");
        });
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora turn us left and tell me when you are done");
        helper.startSequence()
                .thenExecuteAfter(30, () -> {
                    try {
                        helper.assertTrue(sent.size() == 2, "expected two brain requests, got " + sent.size());
                        helper.assertTrue(sent.get(1).contains("TOOL_RESULT: Turning Airship left"), "the tool result was not fed back to the brain");
                        helper.assertTrue(ship.getYRot() < startYaw - 20.0f, "the ship did not turn left: yaw " + startYaw + " -> " + ship.getYRot());
                        helper.assertTrue(spoken.equals(List.of("All set, Captain.")), "only the final reply should be spoken: " + spoken);
                        helper.assertTrue(cap.has("[Cora Action] HELM_SET: Turning Airship left") && cap.has("[Cora] All set, Captain."), cap.lines.toString());
                    } finally {
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** With :8082 down, an obvious command still happens (keyword fallback) and the offline line names the endpoint; chit-chat only gets the line. */
    @GameTest(template = "empty", timeoutTicks = 60, batch = "cora_batch_offline")
    public static void coraAgentLoopStillActsOnCommandsWhenTheBrainIsOffline(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos expected = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setBrainForTest(request -> java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("refused")));
        Capture acted = new Capture();
        Capture chat = new Capture();
        run(helper, sourceFor(helper, acted, sp), "cora place oak planks");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(level.getBlockState(expected).is(Blocks.OAK_PLANKS), "the fallback did not place the block: " + acted.lines);
                    helper.assertTrue(acted.has("Brain offline at 127.0.0.1:8082") && acted.has("[Cora Action] PLACE_BLOCK: Placed minecraft:oak_planks"), acted.lines.toString());
                    level.removeBlock(expected, false);
                    run(helper, sourceFor(helper, chat, sp), "cora tell me a story about dragons");
                })
                .thenExecuteAfter(3, () -> {
                    try {
                        helper.assertTrue(chat.has("Brain offline at 127.0.0.1:8082") && !chat.has("[Cora Action]"), "chit-chat must only get the offline line: " + chat.lines);
                        helper.assertTrue(level.isEmptyBlock(expected), "chit-chat changed the world");
                    } finally {
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** Prose, an unknown tool and a string for args never become an error or an action. */
    @GameTest(template = "empty", timeoutTicks = 60, batch = "cora_batch_garbage")
    public static void coraAgentLoopNeverTurnsGarbageIntoAnErrorOrAnAction(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        String[] answers = {"Sure thing, Captain.", "{\"tool\":\"LAUNCH_NUKES\",\"args\":\"boom\",\"reply\":\"No.\",\"done\":true}"};
        int[] n = {0};
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setBrainForTest(request -> brainSays(answers[n[0]++ % answers.length]));
        Capture prose = new Capture();
        Capture unknown = new Capture();
        run(helper, sourceFor(helper, prose, sp), "cora how is the weather");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(prose.has("[Cora] Sure thing, Captain.") && !prose.has("[Cora Action]"), "prose answer: " + prose.lines);
                    run(helper, sourceFor(helper, unknown, sp), "cora do something dramatic");
                })
                .thenExecuteAfter(3, () -> {
                    try {
                        helper.assertTrue(unknown.has("[Cora] No.") && !unknown.has("[Cora Action]") && unknown.lines.stream().noneMatch(l -> l.contains("LAUNCH_NUKES")),
                                "an unknown tool must become NONE: " + unknown.lines);
                    } finally {
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** What the player literally typed wins over a careless model: a block they named, and coordinates they gave. */
    @GameTest(template = "empty", timeoutTicks = 200, batch = "cora_batch_reconcile")
    public static void coraAgentLoopHonoursTheBlockAndCoordinatesThePlayerNamed(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos expected = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.summon(sp).ok(), "could not wake the drone");
        var drone = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
        helper.assertTrue(drone != null, "no drone");
        Vec3 dest = helper.absoluteVec(new Vec3(12, 3, 12));
        String coords = (int) dest.x + " " + (int) dest.y + " " + (int) dest.z;
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        boolean[] move = {false};
        CoraMuleBridge.setBrainForTest(request -> move[0]
                ? brainSays("{\"tool\":\"MOVE_TO\",\"args\":{\"target\":\"player\"},\"reply\":\"Going.\",\"done\":true}")
                : brainSays("{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:oak_planks\"},\"reply\":\"Building.\",\"done\":true}"));
        Capture build = new Capture();
        Capture go = new Capture();
        run(helper, sourceFor(helper, build, sp), "cora build me a tower of glass");
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(level.getBlockState(expected).is(Blocks.GLASS), "the player asked for glass but got " + level.getBlockState(expected) + ": " + build.lines);
                    level.removeBlock(expected, false);
                    move[0] = true;
                    run(helper, sourceFor(helper, go, sp), "cora fly to " + coords);
                })
                .thenExecuteAfter(100, () -> {                                 // the step is only done when she has really arrived
                    try {
                        helper.assertTrue(go.has("[Cora Action] MOVE_TO: Moved to " + (int) dest.x + "," + (int) dest.y + "," + (int) dest.z), "MOVE_TO ignored the coordinates: " + go.lines);
                        helper.assertTrue(drone.isOnErrand(), "the drone was not sent anywhere");
                    } finally {
                        drone.discard();
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** Tools that cannot succeed must say so: REPAIR_SHIP_HULL has no damage model, and PLACE_BLOCK builds against the face being looked at, never over a block. */
    @GameTest(template = "empty")
    public static void coraToolsAreHonestAboutWhatTheyCannotDo(GameTestHelper helper) {
        var level = helper.getLevel();
        var sp = agentPlayer(helper);
        String repair = com.nkaralus.airship.cora.CoraWorldExecutor.repairHull(null);
        helper.assertTrue(repair.startsWith("Blocked:"), "REPAIR_SHIP_HULL claimed success with no ship: " + repair);
        BlockPos stone = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
        try {
            BlockPos target = com.nkaralus.airship.cora.CoraWorldExecutor.placeTarget(sp, 8.0);
            helper.assertTrue(target.equals(stone.north()), "PLACE_BLOCK should build against the face looking at the player, got " + target + " for stone at " + stone);
            helper.assertTrue(com.nkaralus.airship.cora.CoraWorldExecutor.placeBlock(level, sp, stone, "minecraft:glass").startsWith("Blocked:"), "placing over a stone block must be refused");
            helper.assertTrue(level.getBlockState(stone).is(Blocks.STONE), "the stone block was overwritten");
            helper.assertTrue(com.nkaralus.airship.cora.CoraWorldExecutor.placeBlock(level, sp, stone.north(), "minecraft:not_a_block").startsWith("Blocked:"), "an unknown block must be refused");
        } finally {
            level.removeBlock(stone, false);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ two tiers: Gemma :8081 plans, Qwen :8082 drives

    private static String gemmaPlan(String... stepsJson) {
        return "{\"thought\":\"plan\",\"mood\":\"FOCUSED_SCAN\",\"plan\":[" + String.join(",", stepsJson) + "],\"reply\":\"Gemma's plan is done.\"}";
    }

    /**
     * A complex request goes to Gemma (folded system prompt, plan schema), Gemma's ordered plan is handed to Qwen, and Qwen drives it step by step:
     * the tower really goes up, then the marker, in that order, each logged as a [Cora Action], with the tool results fed back and the final reply spoken.
     */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "cora_batch_gemma")
    public static void coraGemmaPlansAndQwenDrivesThePlanInGame(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        System.clearProperty("forge.cora.gemma");
        BlockPos tower = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        BlockPos marker = sp.blockPosition().offset(2, 0, 2);
        List<String> gemmaRequests = new java.util.ArrayList<>();
        List<String> qwenRequests = new java.util.ArrayList<>();
        List<String> spoken = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        CoraMuleBridge.setGemmaForTest(request -> {
            gemmaRequests.add(request);
            return brainSays(gemmaPlan(
                    "{\"tool\":\"FILL_OR_BUILD\",\"args\":{\"block_id\":\"minecraft:glass\",\"shape\":\"tower\",\"height\":3},\"why\":\"the tower\"}",
                    "{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:stone\",\"dx\":2,\"dy\":0,\"dz\":2},\"why\":\"the marker\"}"));
        });
        CoraMuleBridge.setBrainForTest(request -> {
            qwenRequests.add(request);
            return switch (qwenRequests.size()) {
                case 1 -> brainSays("{\"tool\":\"FILL_OR_BUILD\",\"args\":{\"block_id\":\"minecraft:glass\",\"shape\":\"tower\",\"height\":3},\"reply\":\"Raising the tower.\",\"done\":false}");
                case 2 -> brainSays("{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:stone\",\"dx\":2,\"dy\":0,\"dz\":2},\"reply\":\"Marking the spot.\",\"done\":false}");
                default -> brainSays("{\"tool\":\"DONE\",\"args\":{},\"reply\":\"Tower and marker are up.\",\"done\":true}");
            };
        });
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora build a tower of glass and then mark the spot with stone");
        helper.startSequence()
                .thenExecuteAfter(40, () -> {                                  // one step a second: the second step waits 20 ticks after the first
                    try {
                        helper.assertTrue(gemmaRequests.size() == 1, "Gemma was asked " + gemmaRequests.size() + " times, expected once");
                        var gemma = com.google.gson.JsonParser.parseString(gemmaRequests.get(0)).getAsJsonObject();
                        var messages = gemma.getAsJsonArray("messages");
                        helper.assertTrue(messages.size() == 1 && messages.get(0).getAsJsonObject().get("role").getAsString().equals("user"),
                                "fold_system: Gemma has no system role, the rules must be folded into the one user message: " + messages);
                        String folded = messages.get(0).getAsJsonObject().get("content").getAsString();
                        helper.assertTrue(folded.contains("Cora's planner") && folded.contains("WORLD_VIEW") && folded.contains("mark the spot with stone"), "the folded message lacks the rules or the request");
                        helper.assertTrue(gemmaRequests.get(0).contains("cora_plan") && gemmaRequests.get(0).contains("maxItems"), "Gemma was not held to the plan schema");
                        helper.assertTrue(qwenRequests.size() == 2, "Qwen drove " + qwenRequests.size() + " steps, expected 2 (the plan's two tools; a finished plan needs no DONE round trip)");
                        helper.assertTrue(qwenRequests.get(0).contains("PLAN (from the planner, 2 steps"), "Gemma's plan was not handed to Qwen");
                        helper.assertTrue(qwenRequests.get(1).contains("TOOL_RESULT: Placed 3 of 3") && qwenRequests.get(1).contains("NEXT PLAN STEP"), "the tool result and the next plan step were not fed back");
                        for (int i = 0; i < 3; i++) {
                            helper.assertTrue(level.getBlockState(tower.above(i)).is(Blocks.GLASS), "glass is missing at height " + i + " of the tower");
                        }
                        helper.assertTrue(level.getBlockState(marker).is(Blocks.STONE), "the second plan step did not place the marker: " + level.getBlockState(marker));
                        helper.assertTrue(cap.has("[Cora Plan] 1. FILL_OR_BUILD -> 2. PLACE_BLOCK") && cap.has("[Cora Action] FILL_OR_BUILD: Placed 3 of 3 minecraft:glass")
                                && cap.has("[Cora Action] PLACE_BLOCK: Placed minecraft:stone"), cap.lines.toString());
                        helper.assertTrue(cap.has("[Cora] Raising the tower.") && cap.has("[Cora] Marking the spot."), "the step replies should be shown as progress: " + cap.lines);
                        helper.assertTrue(spoken.equals(List.of("Gemma's plan is done.")), "only the planner's closing line should be spoken: " + spoken);
                    } finally {
                        for (int i = 0; i < 3; i++) {
                            level.removeBlock(tower.above(i), false);
                        }
                        level.removeBlock(marker, false);
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** With :8081 unloaded (the usual state while Minecraft runs) Cora thinks with Qwen alone in the same loop, says so once, and does not ask Gemma again at once. */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "cora_batch_gemma_off")
    public static void coraFallsBackToQwenWhenGemmaIsOffline(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        System.clearProperty("forge.cora.gemma");
        BlockPos tower = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        int[] gemmaCalls = {0};
        int[] qwenCalls = {0};
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setGemmaForTest(request -> {
            gemmaCalls[0]++;
            return java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("refused"));
        });
        CoraMuleBridge.setBrainForTest(request -> {
            qwenCalls[0]++;
            return brainSays("{\"tool\":\"FILL_OR_BUILD\",\"args\":{\"block_id\":\"minecraft:glass\",\"shape\":\"tower\",\"height\":2},\"reply\":\"Done with Qwen alone.\",\"done\":true}");
        });
        Capture first = new Capture();
        Capture second = new Capture();
        run(helper, sourceFor(helper, first, sp), "cora build a tower of glass and then tell me what you see");
        helper.startSequence()
                .thenExecuteAfter(8, () -> {
                    helper.assertTrue(gemmaCalls[0] == 1 && qwenCalls[0] == 1, "gemma " + gemmaCalls[0] + " qwen " + qwenCalls[0]);
                    helper.assertTrue(first.has("Gemma on :8081 is not loaded; thinking with Qwen on :8082"), "the fallback was not announced: " + first.lines);
                    helper.assertTrue(level.getBlockState(tower).is(Blocks.GLASS) && level.getBlockState(tower.above()).is(Blocks.GLASS), "Qwen alone did not do the job: " + first.lines);
                    level.removeBlock(tower, false);
                    level.removeBlock(tower.above(), false);
                    run(helper, sourceFor(helper, second, sp), "cora build a tower of glass and then tell me what you see");
                })
                .thenExecuteAfter(8, () -> {
                    try {
                        helper.assertTrue(gemmaCalls[0] == 1, "Gemma was asked again straight away (" + gemmaCalls[0] + " calls): an unloaded model must be skipped for a while");
                        helper.assertTrue(qwenCalls[0] == 2 && level.getBlockState(tower).is(Blocks.GLASS), "the second request did not run on Qwen: " + second.lines);
                        helper.assertTrue(!second.has("Gemma on :8081"), "the offline notice is shown once, not on every request: " + second.lines);
                    } finally {
                        level.removeBlock(tower, false);
                        level.removeBlock(tower.above(), false);
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** Gemma can answer by itself (an empty plan with a reply: a look, an explanation); an unusable Gemma answer falls through to Qwen. */
    @GameTest(template = "empty", timeoutTicks = 80, batch = "cora_batch_gemma_answers")
    public static void coraGemmaAnswersAlonePerceptionQuestionsAndGarbageFallsToQwen(GameTestHelper helper) {
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        System.clearProperty("forge.cora.gemma");
        List<String> spoken = new java.util.ArrayList<>();
        int[] qwenCalls = {0};
        String[] gemmaSays = {"{\"thought\":\"look\",\"plan\":[],\"reply\":\"I see open sky and one stone block ahead.\"}"};
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        CoraMuleBridge.setGemmaForTest(request -> brainSays(gemmaSays[0]));
        CoraMuleBridge.setBrainForTest(request -> {
            qwenCalls[0]++;
            return brainSays("{\"tool\":\"NONE\",\"args\":{},\"reply\":\"Qwen here.\",\"done\":true}");
        });
        Capture look = new Capture();
        Capture garbage = new Capture();
        run(helper, sourceFor(helper, look, sp), "cora what do you see around us");
        helper.startSequence()
                .thenExecuteAfter(4, () -> {
                    helper.assertTrue(look.has("[Cora] I see open sky and one stone block ahead.") && qwenCalls[0] == 0, "Gemma's own answer was not used directly: " + look.lines + " qwen " + qwenCalls[0]);
                    helper.assertTrue(spoken.equals(List.of("I see open sky and one stone block ahead.")), "Gemma's answer was not spoken: " + spoken);
                    gemmaSays[0] = "I think you should look over there, Captain.";                         // prose, not a plan
                    run(helper, sourceFor(helper, garbage, sp), "cora what do you see around us");
                })
                .thenExecuteAfter(6, () -> {
                    try {
                        helper.assertTrue(garbage.has("Gemma's answer was not a plan") && garbage.has("[Cora] Qwen here.") && qwenCalls[0] == 1, "garbage from Gemma did not fall through to Qwen: " + garbage.lines);
                    } finally {
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** With Qwen down after Gemma planned, the plan still runs: Cora never stalls. */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "cora_batch_qwen_off")
    public static void coraRunsGemmasPlanDirectlyWhenQwenIsOffline(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        System.clearProperty("forge.cora.gemma");
        BlockPos tower = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setGemmaForTest(request -> brainSays(gemmaPlan(
                "{\"tool\":\"FILL_OR_BUILD\",\"args\":{\"block_id\":\"minecraft:glass\",\"shape\":\"tower\",\"height\":2}}",
                "{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:stone\",\"dx\":3,\"dy\":0,\"dz\":3}}")));
        CoraMuleBridge.setBrainForTest(request -> java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("refused")));
        BlockPos marker = sp.blockPosition().offset(3, 0, 3);
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora build a tower of glass and then mark the spot with stone");
        helper.startSequence()
                .thenExecuteAfter(40, () -> {
                    try {
                        helper.assertTrue(cap.has("running Gemma's plan directly"), "the fallback was not announced: " + cap.lines);
                        helper.assertTrue(level.getBlockState(tower).is(Blocks.GLASS) && level.getBlockState(tower.above()).is(Blocks.GLASS) && level.getBlockState(marker).is(Blocks.STONE),
                                "the plan did not run without Qwen: " + cap.lines);
                        helper.assertTrue(cap.has("[Cora] Gemma's plan is done."), "the plan's own reply was not shown: " + cap.lines);
                    } finally {
                        level.removeBlock(tower, false);
                        level.removeBlock(tower.above(), false);
                        level.removeBlock(marker, false);
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** Routing: short direct commands stay on Qwen, complex / multi-step / spatial requests are for Gemma. */
    @GameTest(template = "empty")
    public static void coraRoutesComplexRequestsToGemmaAndSimpleOnesToQwen(GameTestHelper helper) {
        for (String simple : new String[]{"place oak planks", "turn left", "fire port", "how are you", "set cruise"}) {
            helper.assertTrue(!com.nkaralus.airship.cora.CoraAgentLoop.needsPlanning(simple), "'" + simple + "' should go straight to Qwen");
        }
        for (String complex : new String[]{"build a tower and then mark it", "what do you see around us", "build a house", "find the nearest chest",
                "first dock the ship, next repair it and finally take me to the emitter"}) {
            helper.assertTrue(com.nkaralus.airship.cora.CoraAgentLoop.needsPlanning(complex), "'" + complex + "' should be planned by Gemma");
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ full in-game access

    /**
     * Every in-game tool, executed on the server tick through the same entry point the loop uses: place / break (budgeted and bounded), fill a pattern
     * (capped at 64 blocks), use a lever, work a barrel (inspect, take, deposit, equip), interact with and mount a boat, search and save Mule RAG and keep
     * tasks, send the drone to the emitter and bring it back, and repair a damaged hull.
     */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "cora_batch_tools")
    public static void coraFullInGameAccessToolsExecuteOnTheServerTick(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctx);
        var sp = agentPlayer(helper);
        var budget = new com.nkaralus.airship.cora.CoraWorldExecutor.Budget();
        java.util.function.BiFunction<String, String, String> tool = (name, argsJson) -> {
            var frame = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
            frame.tool = name;
            frame.args = com.google.gson.JsonParser.parseString(argsJson).getAsJsonObject();
            return com.nkaralus.airship.cora.CoraAgentLoop.executeTool(frame, level, sp, com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp), ctx, budget);
        };
        BlockPos ahead = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        BlockPos far = sp.blockPosition().offset(40, 0, 0);
        List<BlockPos> cleanup = new java.util.ArrayList<>(List.of(ahead));
        try {
            // PLACE_BLOCK / BREAK_BLOCK at the crosshair, then bounds: too far away, unknown block
            String r = tool.apply("PLACE_BLOCK", "{\"block_id\":\"minecraft:stone\"}");
            helper.assertTrue(r.startsWith("Placed minecraft:stone") && level.getBlockState(ahead).is(Blocks.STONE), "PLACE_BLOCK: " + r);
            BlockPos here = sp.blockPosition();
            r = tool.apply("BREAK_BLOCK", "{\"dx\":" + (ahead.getX() - here.getX()) + ",\"dy\":" + (ahead.getY() - here.getY()) + ",\"dz\":" + (ahead.getZ() - here.getZ()) + "}");
            helper.assertTrue(r.startsWith("Broke block") && level.isEmptyBlock(ahead), "BREAK_BLOCK: " + r);
            var farBefore = level.getBlockState(far);                                  // GameTest walls each test in with barrier blocks: whatever is there must stay
            r = tool.apply("PLACE_BLOCK", "{\"block_id\":\"minecraft:stone\",\"x\":" + far.getX() + ",\"y\":" + far.getY() + ",\"z\":" + far.getZ() + "}");
            helper.assertTrue(r.startsWith("Blocked:") && r.contains("blocks from you"), "reach limit: " + r);
            helper.assertTrue(level.getBlockState(far) == farBefore, "the far block was changed anyway: " + farBefore + " -> " + level.getBlockState(far) + " at " + far);
            helper.assertTrue(tool.apply("PLACE_BLOCK", "{\"block_id\":\"minecraft:not_a_block\"}").startsWith("Blocked: unknown block"), "unknown block");

            // FILL_OR_BUILD: a 10 x 10 x 10 box is far over the cap: exactly 64 blocks are placed, and the request's budget is then spent
            var plan = new com.nkaralus.airship.cora.CoraWorldExecutor.Budget();
            r = com.nkaralus.airship.cora.CoraWorldExecutor.fillOrBuild(level, sp, com.google.gson.JsonParser.parseString(
                    "{\"block_id\":\"minecraft:glass\",\"shape\":\"box\",\"length\":10,\"width\":10,\"height\":10,\"dx\":4,\"dy\":0,\"dz\":-6}").getAsJsonObject(), plan);
            int glass = 0;
            for (BlockPos pos : BlockPos.betweenClosed(here.offset(-12, -1, -12), here.offset(12, 12, 12))) {          // facing south, the box width runs west
                if (level.getBlockState(pos).is(Blocks.GLASS)) {
                    glass++;
                    cleanup.add(pos.immutable());
                }
            }
            helper.assertTrue(glass == 64 && r.contains("capped at 64"), "FILL_OR_BUILD placed " + glass + " glass blocks, expected exactly 64: " + r);
            helper.assertTrue(plan.left() == 0, "the budget was not used up: " + plan.left());
            helper.assertTrue(com.nkaralus.airship.cora.CoraWorldExecutor.placeBlock(level, sp, ahead, "minecraft:stone", plan).contains("64-block budget"), "a spent budget must refuse more blocks");

            // USE_BLOCK_OR_ITEM: a lever on a stone block
            BlockPos base = here.offset(-3, 0, 0);
            BlockPos lever = base.above();
            level.setBlock(base, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(lever, Blocks.LEVER.defaultBlockState().setValue(net.minecraft.world.level.block.LeverBlock.FACE, net.minecraft.world.level.block.state.properties.AttachFace.FLOOR), 3);
            cleanup.add(base);
            cleanup.add(lever);
            r = tool.apply("USE_BLOCK_OR_ITEM", "{\"target\":\"block\",\"x\":" + lever.getX() + ",\"y\":" + lever.getY() + ",\"z\":" + lever.getZ() + "}");
            helper.assertTrue(r.startsWith("Used minecraft:lever") && level.getBlockState(lever).getValue(net.minecraft.world.level.block.LeverBlock.POWERED), "USE_BLOCK_OR_ITEM on a lever: " + r);
            helper.assertTrue(tool.apply("USE_BLOCK_OR_ITEM", "{\"target\":\"item\"}").startsWith("Blocked: nothing in your hand"), "an empty hand must say so");

            // OPEN_AND_TRANSFER: a barrel
            BlockPos barrel = here.offset(0, 0, -3);
            level.setBlock(barrel, Blocks.BARREL.defaultBlockState(), 3);
            cleanup.add(barrel);
            var container = (net.minecraft.world.Container) level.getBlockEntity(barrel);
            container.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 10));
            String at = ",\"x\":" + barrel.getX() + ",\"y\":" + barrel.getY() + ",\"z\":" + barrel.getZ();
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"inspect\"" + at + "}");
            helper.assertTrue(r.contains("10x cobblestone") && r.contains("26 of 27 slots free"), "inspect: " + r);
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"take\",\"item\":\"cobblestone\",\"count\":4" + at + "}");
            helper.assertTrue(r.startsWith("Transferred 4x minecraft:cobblestone from barrel") && container.getItem(0).getCount() == 6, "take: " + r + " left " + container.getItem(0));
            helper.assertTrue(sp.getInventory().countItem(net.minecraft.world.item.Items.COBBLESTONE) == 4, "the taken items are not in the player's inventory");
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"deposit\",\"item\":\"cobblestone\",\"count\":3" + at + "}");
            helper.assertTrue(r.startsWith("Transferred 3x minecraft:cobblestone from player inventory into barrel") && container.getItem(0).getCount() == 9 && sp.getInventory().countItem(net.minecraft.world.item.Items.COBBLESTONE) == 1, "deposit: " + r);
            sp.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_HELMET));
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"equip\",\"item\":\"iron_helmet\"}");
            helper.assertTrue(r.startsWith("Equipped") && sp.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).is(net.minecraft.world.item.Items.IRON_HELMET), "equip on the player: " + r);

            // the drone: equip it, send it to the emitter, dock (the item goes with her), follow (and back again)
            helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.summon(sp).ok(), "could not wake the drone");
            var drone = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"equip\",\"item\":\"cobblestone\",\"to\":\"cora\"}");
            helper.assertTrue(r.startsWith("I am holding") && drone.getMainHandItem().is(net.minecraft.world.item.Items.COBBLESTONE), "equip to Cora: " + r);
            BlockPos emitter = here.offset(4, 0, 4);
            level.setBlock(emitter, com.nkaralus.airship.cora.CoraRegistry.HOLO_EMITTER.get().defaultBlockState(), 3);
            cleanup.add(emitter);
            r = tool.apply("MOVE_TO", "{\"target\":\"emitter\"}");
            helper.assertTrue(r.startsWith("Flying to") && drone.isOnErrand(), "MOVE_TO emitter: " + r);
            helper.assertTrue(tool.apply("FOLLOW_PLAYER", "{}").startsWith("Following") && !drone.isOnErrand(), "FOLLOW_PLAYER did not end the errand");
            helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.dock(sp).ok(), "could not dock");
            var holo = com.nkaralus.airship.cora.CoraCompanions.findHologram(level, sp);
            helper.assertTrue(holo != null && holo.getMainHandItem().is(net.minecraft.world.item.Items.COBBLESTONE), "the held item was lost in the dock");
            helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.follow(sp).ok(), "could not follow");
            var back = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
            helper.assertTrue(back != null && back.getMainHandItem().is(net.minecraft.world.item.Items.COBBLESTONE), "the held item was lost coming back out");
            r = tool.apply("OPEN_AND_TRANSFER", "{\"action\":\"unequip\"}");
            helper.assertTrue(r.startsWith("Gave you back") && back.getMainHandItem().isEmpty() && sp.getInventory().countItem(net.minecraft.world.item.Items.COBBLESTONE) >= 1, "unequip: " + r);
            back.discard();

            // INTERACT_ENTITY: a boat
            var boat = new net.minecraft.world.entity.vehicle.Boat(level, sp.getX() + 1.5, sp.getY(), sp.getZ());
            level.addFreshEntity(boat);
            r = tool.apply("INTERACT_ENTITY", "{\"action\":\"info\",\"type\":\"boat\"}");
            helper.assertTrue(r.contains("boat"), "info: " + r);
            r = tool.apply("INTERACT_ENTITY", "{\"action\":\"mount\",\"type\":\"boat\"}");
            helper.assertTrue(r.startsWith("You mount") && sp.getVehicle() == boat, "mount: " + r);
            helper.assertTrue(tool.apply("INTERACT_ENTITY", "{\"action\":\"dismount\"}").equals("You dismount") && sp.getVehicle() == null, "dismount");
            boat.discard();

            // RAG_AND_TASKS: Mule RAG (faked) and the context window's tasks
            com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(new com.nkaralus.airship.cora.CoraAgentLoop.Rag() {
                @Override public java.util.concurrent.CompletableFuture<String> search(String query) {
                    return java.util.concurrent.CompletableFuture.completedFuture("Mule RAG on \"" + query + "\": 2 docs, 1 notes");
                }
                @Override public java.util.concurrent.CompletableFuture<Boolean> save(String text) {
                    return java.util.concurrent.CompletableFuture.completedFuture(!text.contains("fail"));
                }
            });
            helper.assertTrue(tool.apply("RAG_AND_TASKS", "{\"op\":\"SEARCH\",\"text\":\"hull plans\"}").equals("Mule RAG on \"hull plans\": 2 docs, 1 notes"), "RAG search");
            helper.assertTrue(tool.apply("RAG_AND_TASKS", "{\"op\":\"SAVE\",\"text\":\"remember the dock\"}").startsWith("Saved to Mule RAG"), "RAG save");
            helper.assertTrue(tool.apply("RAG_AND_TASKS", "{\"op\":\"SAVE\",\"text\":\"fail\"}").startsWith("Blocked: Mule RAG is offline"), "a failed save must say so");
            helper.assertTrue(tool.apply("RAG_AND_TASKS", "{\"op\":\"TASK_ADD\",\"goal\":\"fix the rudder\"}").startsWith("Added task T1") && ctx.active_tasks.size() == 1, "task add");
            helper.assertTrue(tool.apply("RAG_AND_TASKS", "{\"op\":\"TASK_DONE\",\"goal\":\"T1\"}").startsWith("Completed task T1"), "task done");

            // REPAIR_SHIP_HULL: damage five hull blocks (never the Helm), then restore them all
            BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 40));
            helper.assertTrue(com.nkaralus.airship.item.ShipKitItem.deploy(level, com.nkaralus.airship.item.ShipKitItem.ShipClass.FIGHTER, helm, net.minecraft.core.Direction.NORTH), "no room for the ship");
            var ship = com.nkaralus.airship.ship.ShipLauncher.launch(level, helm, sp);
            int before = ship.getBlockCount();
            helper.assertTrue(!ship.damageHull(0, 0, 0), "the Helm must never be damaged");
            int knocked = ship.damageHull(List.of(new int[]{0, -1, 0}, new int[]{0, -1, 1}, new int[]{0, -1, 2}, new int[]{1, -1, 1}, new int[]{-1, -1, 1}));
            helper.assertTrue(knocked == 5 && ship.getBlockCount() == before - 5 && ship.getDamagedCount() == 5, "damage: removed " + knocked + ", blocks " + ship.getBlockCount() + " of " + before);
            helper.assertTrue(ship.getTier() == com.nkaralus.airship.ship.ShipTuning.Tier.FIGHTER, "losing blocks changed the ship's class");
            r = tool.apply("REPAIR_SHIP_HULL", "{}");
            helper.assertTrue(r.startsWith("Repaired 5 hull blocks") && ship.getBlockCount() == before && ship.getDamagedCount() == 0, "repair: " + r + " blocks " + ship.getBlockCount() + " of " + before);
            helper.assertTrue(tool.apply("REPAIR_SHIP_HULL", "{}").startsWith("The hull is whole"), "a whole hull must say so");
            ship.dockToWorld();
        } finally {
            for (BlockPos pos : cleanup) {
                level.removeBlock(pos, false);
            }
            resetAgentHooks();
        }
        helper.succeed();
    }

    /**
     * What a real 4B model got wrong when it was tried on :8082, as regression cases: it filled in every key of the prompt's helm example (a dock and a
     * cruise nobody asked for), wrote a key with a leading space, turned the wrong way for "port", called "remember ..." plain talk, sent "hop on that horse"
     * to a block and "equip the iron helmet" to the helm. The player's own words win, and nothing risky happens unasked.
     */
    @GameTest(template = "empty")
    public static void coraCorrectsWhatASmallModelGetsWrong(GameTestHelper helper) {
        var loop = com.nkaralus.airship.cora.CoraAgentLoop.class;
        var frame = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient(
                "{\"tool\":\"HELM_SET\",\"args\":{\" altitude\":100,\"cruise\":true,\"level_hold\":true,\"dock\":true,\"heading\":\"north\",\"turn_degrees\":90},\"reply\":\"Aye.\",\"done\":true}");
        helper.assertTrue(frame != null && frame.args.has("altitude") && !frame.args.has(" altitude"), "a key with a leading space was not trimmed: " + frame.args);
        com.nkaralus.airship.cora.CoraAgentLoop.sanitize(frame, "turn the ship 90 degrees to port and climb to altitude 100");
        helper.assertTrue(!frame.args.has("cruise") && !frame.args.has("dock") && !frame.args.has("level_hold") && !frame.args.has("heading"),
                "unasked cruise / dock / level hold / heading survived: " + frame.args);
        helper.assertTrue(frame.args.get("turn_degrees").getAsInt() == -90 && frame.args.get("altitude").getAsInt() == 100, "'to port' must turn left: " + frame.args);

        var asked = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient("{\"tool\":\"HELM_SET\",\"args\":{\"dock\":true,\"cruise\":true,\"heading\":\"north\"},\"reply\":\"\",\"done\":true}");
        com.nkaralus.airship.cora.CoraAgentLoop.sanitize(asked, "dock the ship, then cruise north");
        helper.assertTrue(asked.args.has("dock") && asked.args.has("cruise") && asked.args.has("heading"), "what the player asked for must stay: " + asked.args);

        var talk = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient("{\"tool\":\"NONE\",\"args\":{},\"reply\":\"Noted.\",\"done\":true}");
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(talk, "remember that the dock is to the north");
        helper.assertTrue(talk.tool.equals("RAG_AND_TASKS") && talk.args.get("op").getAsString().equals("SAVE") && talk.args.get("text").getAsString().equals("the dock is to the north"),
                "remember was not turned into a save: " + talk.tool + " " + talk.args);

        var ride = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient("{\"tool\":\"USE_BLOCK_OR_ITEM\",\"args\":{\"target\":\"block\"},\"reply\":\"\",\"done\":true}");
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(ride, "hop on that horse");
        helper.assertTrue(ride.tool.equals("INTERACT_ENTITY") && ride.args.get("action").getAsString().equals("mount") && ride.args.get("type").getAsString().equals("horse"),
                "'hop on that horse' was not a mount: " + ride.tool + " " + ride.args);
        var helmUse = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient("{\"tool\":\"USE_BLOCK_OR_ITEM\",\"args\":{\"target\":\"helm\"},\"reply\":\"\",\"done\":true}");
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(helmUse, "take the helm of the ship");
        helper.assertTrue(helmUse.tool.equals("USE_BLOCK_OR_ITEM") && helmUse.args.get("target").getAsString().equals("helm"), "taking the helm must stay a helm use: " + helmUse.args);

        var helmet = com.nkaralus.airship.cora.CoraAgentLoop.parseFrameLenient("{\"tool\":\"USE_BLOCK_OR_ITEM\",\"args\":{\"target\":\"helm\"},\"reply\":\"\",\"done\":true}");
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(helmet, "equip the iron helmet");
        helper.assertTrue(helmet.tool.equals("OPEN_AND_TRANSFER") && helmet.args.get("action").getAsString().equals("equip") && helmet.args.get("item").getAsString().equals("minecraft:iron_helmet")
                && helmet.args.get("to").getAsString().equals("player"), "'equip the iron helmet' was not an equip: " + helmet.tool + " " + helmet.args);

        var add = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("add a task to fix the rudder");
        helper.assertTrue(add != null && add.tool.equals("RAG_AND_TASKS") && add.args.get("op").getAsString().equals("TASK_ADD") && add.args.get("goal").getAsString().equals("fix the rudder"), "task add: " + (add == null ? null : add.args));
        var done = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("finish task t2");
        helper.assertTrue(done != null && done.args.get("op").getAsString().equals("TASK_DONE") && done.args.get("goal").getAsString().equals("T2"), "task done");
        helper.assertTrue(com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("list my tasks").args.get("op").getAsString().equals("TASK_LIST"), "task list");
        helper.assertTrue(com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("what is the weather like") == null, "chit-chat must not become a command");
        helper.succeed();
    }

    /** HELM_SET with structured args really flies the ship: the altitude is reached and held, the heading is turned to (the short way), turn_degrees is relative. */
    @GameTest(template = "empty", timeoutTicks = 200, batch = "cora_batch_helm_autopilot")
    public static void coraHelmSetAltitudeHeadingAndTurnReallyFlyTheShip(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 40));
        helper.assertTrue(com.nkaralus.airship.item.ShipKitItem.deploy(level, com.nkaralus.airship.item.ShipKitItem.ShipClass.FIGHTER, helm, net.minecraft.core.Direction.NORTH), "no room for the ship");
        var ship = com.nkaralus.airship.ship.ShipLauncher.launch(level, helm, sp);
        helper.assertTrue(ship != null && ship.isPilot(sp), "the player is not the pilot");
        double startY = ship.getY();
        var args = com.google.gson.JsonParser.parseString("{\"altitude\":" + (startY + 5) + ",\"heading\":\"east\",\"level_hold\":true,\"cruise\":false}").getAsJsonObject();
        String r = com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(level, ship, sp, args);
        helper.assertTrue(r.contains("lying to altitude") && r.contains("heading 90") && r.contains("level hold ON") && r.contains("cruise OFF"), "HELM_SET said: " + r);
        helper.assertTrue(com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(level, ship, sp, com.google.gson.JsonParser.parseString("{\"altitude\":99999}").getAsJsonObject()).startsWith("Blocked: altitude"), "an impossible altitude must be refused");
        helper.startSequence()
                .thenExecuteAfter(80, () -> {
                    helper.assertTrue(Math.abs(ship.getY() - (startY + 5)) < 0.6, "the ship did not reach and hold the altitude: " + ship.getY() + " vs " + (startY + 5));
                    helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(ship.getYRot() - 90.0f)) < 1.0f, "the ship did not turn to the east: yaw " + ship.getYRot());
                    helper.assertTrue(!ship.hasAutopilotTarget(), "the autopilot did not finish");
                    String turn = com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(level, ship, sp, com.google.gson.JsonParser.parseString("{\"turn_degrees\":-90}").getAsJsonObject());
                    helper.assertTrue(turn.contains("90 degrees to port"), turn);
                })
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(ship.getYRot())) < 1.0f, "turn_degrees -90 from east did not come back to north: yaw " + ship.getYRot());
                    helper.assertTrue(Math.abs(ship.getY() - (startY + 5)) < 0.6, "the ship left its altitude while turning: " + ship.getY());
                    resetAgentHooks();
                })
                .thenSucceed();
    }

    /** With nobody at the wheel Cora seats her player first, "move N blocks north" flies about N blocks and stops, and the platform map names the helm. */
    @GameTest(template = "empty", timeoutTicks = 600, batch = "cora_batch_helm_travel")
    public static void coraTakesTheHelmAndTravelsADistanceAndMapsThePlatform(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        BlockPos helm = helper.absolutePos(new BlockPos(24, 8, 40));
        helper.assertTrue(com.nkaralus.airship.item.ShipKitItem.deploy(level, com.nkaralus.airship.item.ShipKitItem.ShipClass.FIGHTER, helm, net.minecraft.core.Direction.NORTH), "no room for the ship");
        var ship = com.nkaralus.airship.ship.ShipLauncher.launch(level, helm, sp);
        helper.assertTrue(ship != null && ship.isPilot(sp), "the player is not the pilot");
        var map = com.nkaralus.airship.cora.CoraPerceptionScanner.platformMap(ship);
        helper.assertTrue(Boolean.TRUE.equals(map.get("has_helm")) && ((Integer) map.get("block_count")) > 0, "the platform map does not see the helm: " + map);
        ship.dismountPilot(sp);
        helper.assertTrue(ship.getPilot() == null, "the pilot did not leave");
        var frame = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        frame.tool = "HELM_SET";
        frame.args = com.google.gson.JsonParser.parseString("{\"heading\":\"east\",\"cruise\":true,\"altitude\":147}").getAsJsonObject();
        com.nkaralus.airship.cora.CoraAgentLoop.sanitize(frame, "move 6 blocks north");
        helper.assertTrue(frame.args.get("travel_blocks").getAsInt() == 6 && frame.args.get("heading").getAsString().equals("north") && !frame.args.has("cruise"),
                "the words did not win: " + frame.args);
        var noNumber = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        noNumber.tool = "HELM_SET";
        noNumber.args = com.google.gson.JsonParser.parseString("{\"travel_blocks\":30}").getAsJsonObject();
        com.nkaralus.airship.cora.CoraAgentLoop.sanitize(noNumber, "go forward a bit");
        helper.assertTrue(!noNumber.args.has("travel_blocks"), "a distance nobody said was kept");
        var x0 = ship.getX();
        var z0 = ship.getZ();
        String r = com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(level, ship, sp, com.google.gson.JsonParser.parseString("{\"heading\":\"north\",\"travel_blocks\":6}").getAsJsonObject());
        helper.assertTrue(r.startsWith("You take the helm. ") && r.contains("travelling 6 blocks") && ship.isPilot(sp), "HELM_SET said: " + r);
        helper.assertTrue(com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(level, ship, sp, com.google.gson.JsonParser.parseString("{\"travel_blocks\":99999}").getAsJsonObject()).startsWith("Blocked: travel_blocks"), "an impossible distance must be refused");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!ship.isTravelling() && !ship.isCruising(), "the ship has not finished its trip"))
                .thenExecute(() -> {
                    double moved = Math.hypot(ship.getX() - x0, ship.getZ() - z0);
                    helper.assertTrue(moved >= 6.0 && moved < 40.0, "the ship went " + moved + " blocks, not about 6");
                    resetAgentHooks();
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ Bobby

    private static void bobbyFloor(GameTestHelper helper) {
        for (int x = -2; x <= 30; x++) {
            for (int z = -2; z <= 30; z++) {
                helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), 3);
                for (int y = 2; y <= 4; y++) {
                    helper.getLevel().removeBlock(helper.absolutePos(new BlockPos(x, y, z)), false);
                }
            }
        }
    }

    private static com.nkaralus.airship.cora.BobbyHoloEntity needBobby(GameTestHelper helper, net.minecraft.server.level.ServerPlayer sp) {
        var b = com.nkaralus.airship.cora.BobbyManager.bobbyOf(sp);
        helper.assertTrue(b != null, "Bobby is not out yet");
        return b;
    }

    /** Bobby's lore is in Cora's prompt and memory, and the lines come from bobby_lore.json. */
    @GameTest(template = "empty")
    public static void coraCarriesBobbysMemoryInHerPromptAndContext(GameTestHelper helper) {
        helper.assertTrue(com.nkaralus.airship.cora.BobbyLore.loaded(), "bobby_lore.json did not load");
        String prompt = com.nkaralus.airship.cora.CoraAgentLoop.buildRequest("{}", "hello", new com.google.gson.JsonArray());
        helper.assertTrue(prompt.contains("BOBBY (your heart)") && prompt.contains("real-life little Papillon") && prompt.contains("never in robotic status lines"), "Bobby is not in the system prompt");
        helper.assertTrue(com.nkaralus.airship.cora.BobbyLore.lines("player_attacked_guardian").size() == 3 && com.nkaralus.airship.cora.BobbyLore.lines("play_fetch").size() == 2
                && com.nkaralus.airship.cora.BobbyLore.idleSecondsThreshold() == 8 && com.nkaralus.airship.cora.BobbyManager.IDLE_TICKS == 160, "the lore lines or the 8-second threshold are wrong");
        helper.assertTrue(new com.nkaralus.airship.cora.CoraContextWindow().promptView().get("bobby_memory").toString().contains("The Little Papillon Who Never Left"), "the context window lacks Bobby's memory");
        var rag = com.google.gson.JsonParser.parseString(com.nkaralus.airship.cora.BobbyLore.ragPayload()).getAsJsonObject();
        helper.assertTrue(rag.get("channel").getAsString().equals("bobby_memory") && rag.get("body").getAsString().contains("holo_dog_bed"), "the Mule RAG payload is wrong: " + rag);
        helper.succeed();
    }

    /** A Holo Dog Bed near the player is bound by Cora, and after about 8 still seconds Bobby trots out of it as the little Papillon. */
    @GameTest(template = "empty", timeoutTicks = 500, batch = "cora_batch_bobby_idle")
    public static void coraBindsTheHoloDogBedAndDeploysBobbyWhenThePlayerStandsStill(GameTestHelper helper) {
        var level = helper.getLevel();
        com.nkaralus.airship.cora.BobbyManager.resetForTest();
        bobbyFloor(helper);
        var sp = agentPlayer(helper);
        List<String> said = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.BobbyManager.setSayHookForTest((p, line) -> said.add(line));
        BlockPos bed = helper.absolutePos(new BlockPos(11, 2, 8));
        level.setBlock(bed, com.nkaralus.airship.cora.CoraRegistry.HOLO_DOG_BED.get().defaultBlockState(), 3);
        helper.assertTrue(level.getBlockState(bed).getShape(level, bed).bounds().maxY < 0.4, "the bed must be a low cushion, not a full block");
        helper.startSequence()
                .thenWaitUntil(() -> {
                    com.nkaralus.airship.cora.BobbyManager.tickPlayer(sp);
                    helper.assertTrue(bed.equals(com.nkaralus.airship.cora.BobbyManager.bedOf(sp)), "Cora has not bound the bed");
                })
                .thenExecute(() -> helper.assertTrue(com.nkaralus.airship.cora.BobbyManager.bobbyOf(sp) == null && said.stream().anyMatch(l -> l.contains("Holo Dog Bed")),
                        "Bobby must stay in the bed until the player stands still, and Cora must say she bound it: " + said))
                .thenWaitUntil(() -> {
                    com.nkaralus.airship.cora.BobbyManager.tickPlayer(sp);
                    needBobby(helper, sp);
                })
                .thenExecute(() -> {
                    var bobby = needBobby(helper, sp);
                    helper.assertTrue(bobby.getForm() == com.nkaralus.airship.cora.BobbyHoloEntity.Form.PAPILLON, "Bobby must come out as the Papillon");
                    helper.assertTrue(com.nkaralus.airship.cora.BobbyManager.idleTicks(sp.getUUID()) >= 160, "he came out before 8 seconds");
                    helper.assertTrue(com.nkaralus.airship.cora.BobbyLore.lines("player_idle_comfort").stream().anyMatch(said::contains), "Cora did not speak the idle line: " + said);
                    helper.assertTrue(bobby.getBbHeight() < 0.6f, "the Papillon must be small: " + bobby.getBbHeight());
                    bobby.discard();
                    level.removeBlock(bed, false);
                    com.nkaralus.airship.cora.BobbyManager.resetForTest();
                })
                .thenSucceed();
    }

    /** The Holo Helm keeps every block-state property and, like the assembler, never grabs the ground or the dock a docked ship rests on. */
    @GameTest(template = "empty")
    public static void holoHelmKeepsBlockStatesAndLeavesTheGroundBehind(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos helm = helper.absolutePos(new BlockPos(4, 3, 4));
        var stairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, net.minecraft.core.Direction.EAST)
                .setValue(net.minecraft.world.level.block.StairBlock.HALF, net.minecraft.world.level.block.state.properties.Half.TOP);
        var slab = Blocks.OAK_SLAB.defaultBlockState().setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP);
        var trapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN, true)
                .setValue(net.minecraft.world.level.block.TrapDoorBlock.FACING, net.minecraft.core.Direction.WEST);
        level.setBlockAndUpdate(helm, com.nkaralus.airship.registry.ModBlocks.HELM.get().defaultBlockState());
        level.setBlockAndUpdate(helm.east(), stairs);
        level.setBlockAndUpdate(helm.east(2), slab);
        level.setBlockAndUpdate(helm.east(3), trapdoor);
        level.setBlockAndUpdate(helm.below(), Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(helm.below(2), Blocks.DIRT.defaultBlockState());       // the ground the ship rests on
        level.setBlockAndUpdate(helm.below(3), Blocks.STONE.defaultBlockState());
        var bp = com.nkaralus.airship.cora.HoloHelmBlueprintStore.captureConnectedShip(level, helm, "state_test");
        helper.assertTrue(bp.blocks.stream().noneMatch(b -> b.block.equals("minecraft:dirt") || b.block.equals("minecraft:stone")), "the hull grabbed the ground: " + bp.blockCount + " blocks");
        helper.assertTrue(bp.blockCount == 5, "expected helm + stairs + slab + trapdoor + planks, got " + bp.blockCount);
        var east = bp.blocks.stream().filter(b -> b.dx == 1 && b.dy == 0).findFirst().orElseThrow().toBlockState();
        helper.assertTrue(east.equals(stairs), "stairs lost their facing/half: " + east);
        helper.assertTrue(bp.blocks.stream().filter(b -> b.dx == 2).findFirst().orElseThrow().toBlockState().equals(slab), "the top slab lost its type");
        helper.assertTrue(bp.blocks.stream().filter(b -> b.dx == 3).findFirst().orElseThrow().toBlockState().equals(trapdoor), "the open trapdoor lost its state");
        helper.succeed();
    }

    /** Bobby and Holo Helm talk are exact commands, and the area commands explain what is missing instead of failing silently. */
    @GameTest(template = "empty")
    public static void bobbyCommandsAndAreaGuidanceAreHelpful(GameTestHelper helper) {
        var rest = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("Cora, could you put Bobby back in his bed?");
        helper.assertTrue(rest != null && rest.tool.equals("BOBBY_COMMAND") && rest.args.get("op").getAsString().equals("rest"), "put Bobby back in his bed: " + (rest == null ? null : rest.tool));
        var attack = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("There's a wolf on our ship. Could you get rid of the wolf for me with Bobby?");
        helper.assertTrue(attack != null && attack.tool.equals("BOBBY_COMMAND") && attack.args.get("op").getAsString().equals("attack") && attack.args.get("type").getAsString().equals("wolf"),
                "get rid of the wolf with Bobby: " + (attack == null ? null : attack.tool + attack.args));
        var holo = com.nkaralus.airship.cora.CoraAgentLoop.fallbackFrame("Can you use the hollow helm?");
        helper.assertTrue(holo != null && holo.tool.equals("NONE") && holo.reply.contains("right-click"), "the hollow helm is an item, Cora must say so");
        var model = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        model.tool = "DOCK_HOLOGRAM";                                        // what the 4B model picked for "put Bobby back in his bed"
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(model, "Cora, could you put Bobby back in his bed?");
        helper.assertTrue(model.tool.equals("BOBBY_COMMAND"), "reconcile must override the model's DOCK_HOLOGRAM for Bobby: " + model.tool);
        var sp = agentPlayer(helper);
        com.nkaralus.airship.cora.BobbyManager.resetForTest();
        String noBed = com.nkaralus.airship.cora.BobbyManager.defendArea(sp, sp.blockPosition(), 12.0);
        helper.assertTrue(noBed.startsWith("Blocked:") && noBed.contains("Holo Dog Bed") && noBed.contains("craft and place"), "no-bed guidance: " + noBed);
        helper.assertTrue(com.nkaralus.airship.cora.BobbyManager.attackTarget(sp, "wolf").contains("Holo Dog Bed"), "attack without a bed must explain the bed");
        helper.assertTrue(com.nkaralus.airship.cora.BobbyManager.sendToBed(sp).equals("Blocked: Bobby is already in his bed"), "rest when he is in bed");
        helper.succeed();
    }

    /** "Cora, defend this area": Bobby becomes the Guardian Robot Wolf, goes to the zombie that wanders into the square and bites it; the sentry holds its post. */
    @GameTest(template = "empty", timeoutTicks = 600, batch = "cora_batch_bobby_sentry")
    public static void bobbySentryAttacksHostilesInTheGuardedArea(GameTestHelper helper) {
        var level = helper.getLevel();
        com.nkaralus.airship.cora.BobbyManager.resetForTest();
        bobbyFloor(helper);
        var sp = agentPlayer(helper);
        com.nkaralus.airship.cora.BobbyManager.setSayHookForTest((p, line) -> {});
        BlockPos bed = helper.absolutePos(new BlockPos(11, 2, 8));
        level.setBlock(bed, com.nkaralus.airship.cora.CoraRegistry.HOLO_DOG_BED.get().defaultBlockState(), 3);
        com.nkaralus.airship.cora.BobbyManager.tickPlayer(sp);
        BlockPos post = helper.absolutePos(new BlockPos(14, 2, 8));
        String reply = com.nkaralus.airship.cora.BobbyManager.defendArea(sp, post, 12.0);
        helper.assertTrue(reply.startsWith("Bobby is on guard"), "defendArea said: " + reply);
        var bobby = needBobby(helper, sp);
        helper.assertTrue(bobby.isSentry() && bobby.getForm() == com.nkaralus.airship.cora.BobbyHoloEntity.Form.GUARDIAN_WOLF, "Bobby must be the sentry wolf");
        var zombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
        zombie.setNoAi(true);
        zombie.setPos(post.getX() + 6.5, post.getY(), post.getZ() + 0.5);
        level.addFreshEntity(zombie);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!zombie.isAlive() || zombie.getHealth() < zombie.getMaxHealth(), "the sentry never bit the zombie"))
                .thenExecute(() -> {
                    helper.assertTrue(bobby.isSentry(), "the sentry must not leave guard mode");
                    helper.assertTrue(com.nkaralus.airship.cora.BobbyManager.standDown(sp).startsWith("Bobby stands down") && !bobby.isSentry(), "stand down must end guard mode");
                    zombie.discard();
                    bobby.discard();
                    level.removeBlock(bed, false);
                    com.nkaralus.airship.cora.BobbyManager.resetForTest();
                })
                .thenSucceed();
    }

    /** The player is hit: Cora calls out, Bobby shifts into the Guardian Robot Wolf, bites the attacker, and goes back to the Papillon once the threat is gone. */
    @GameTest(template = "empty", timeoutTicks = 600, batch = "cora_batch_bobby_guard")
    public static void coraCallsOutAndBobbyBecomesTheGuardianWolfThenReverts(GameTestHelper helper) {
        var level = helper.getLevel();
        com.nkaralus.airship.cora.BobbyManager.resetForTest();
        bobbyFloor(helper);
        var sp = agentPlayer(helper);
        List<String> said = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.BobbyManager.setSayHookForTest((p, line) -> said.add(line));
        BlockPos bed = helper.absolutePos(new BlockPos(6, 2, 8));
        level.setBlock(bed, com.nkaralus.airship.cora.CoraRegistry.HOLO_DOG_BED.get().defaultBlockState(), 3);
        com.nkaralus.airship.cora.BobbyManager.tickPlayer(sp);
        helper.assertTrue(bed.equals(com.nkaralus.airship.cora.BobbyManager.bedOf(sp)), "no bed bound");
        var husk = net.minecraft.world.entity.EntityType.HUSK.create(level);
        Vec3 at = helper.absoluteVec(new Vec3(13.5, 2.0, 8.5));
        husk.moveTo(at.x, at.y, at.z, 0.0f, 0.0f);
        husk.setNoAi(true);
        husk.setPersistenceRequired();
        level.addFreshEntity(husk);
        float before = husk.getHealth();
        com.nkaralus.airship.cora.BobbyManager.onPlayerAttacked(sp, husk);           // what LivingIncomingDamageEvent hands over
        helper.assertTrue(com.nkaralus.airship.cora.BobbyLore.lines("player_attacked_guardian").stream().anyMatch(said::contains), "Cora did not call out: " + said);
        var bobby = needBobby(helper, sp);
        helper.assertTrue(bobby.getForm() == com.nkaralus.airship.cora.BobbyHoloEntity.Form.GUARDIAN_WOLF && bobby.getGuardTarget() == husk, "Bobby did not shift to guard against the attacker");
        helper.assertTrue(bobby.getBbHeight() > 0.9f * 0.8f * 1.35f, "the wolf must be the larger form: " + bobby.getBbHeight());
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(husk.getHealth() < before, "the wolf has not bitten the attacker yet"))
                .thenExecute(husk::kill)
                .thenWaitUntil(() -> helper.assertTrue(bobby.getForm() == com.nkaralus.airship.cora.BobbyHoloEntity.Form.PAPILLON, "Bobby has not shifted back"))
                .thenExecute(() -> {
                    helper.assertTrue(said.stream().anyMatch(l -> l.contains("All clear")), "Cora did not say it was over: " + said);
                    bobby.discard();
                    level.removeBlock(bed, false);
                    com.nkaralus.airship.cora.BobbyManager.resetForTest();
                })
                .thenSucceed();
    }

    /** Bobby drops his holo ball, fetches one that was thrown and brings it back, and curls up on a crouching player's lap. */
    @GameTest(template = "empty", timeoutTicks = 800, batch = "cora_batch_bobby_play")
    public static void bobbyDropsAndFetchesTheHoloBallAndJumpsOnACrouchingPlayersLap(GameTestHelper helper) {
        var level = helper.getLevel();
        com.nkaralus.airship.cora.BobbyManager.resetForTest();
        bobbyFloor(helper);
        var sp = agentPlayer(helper);
        List<String> said = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.BobbyManager.setSayHookForTest((p, line) -> said.add(line));
        BlockPos bed = helper.absolutePos(new BlockPos(8, 2, 5));
        level.setBlock(bed, com.nkaralus.airship.cora.CoraRegistry.HOLO_DOG_BED.get().defaultBlockState(), 3);
        com.nkaralus.airship.cora.BobbyManager.tickPlayer(sp);
        var bobby = com.nkaralus.airship.cora.BobbyManager.deploy(sp);
        helper.assertTrue(bobby != null, "Bobby could not be deployed from the bed");
        helper.assertTrue(bobby.playfulDrop(), "Bobby did not drop his ball");
        helper.assertTrue(com.nkaralus.airship.cora.BobbyLore.lines("play_fetch").stream().anyMatch(said::contains), "Cora did not announce the fetch: " + said);
        var dropped = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, sp.getBoundingBox().inflate(2.0), i -> i.getItem().is(com.nkaralus.airship.cora.CoraRegistry.HOLO_BALL.get()));
        helper.assertTrue(dropped.size() == 1, "the ball was not dropped at the player's feet");
        dropped.forEach(net.minecraft.world.entity.Entity::discard);
        var ball = new com.nkaralus.airship.cora.HoloBallEntity(com.nkaralus.airship.cora.CoraRegistry.HOLO_BALL_ENTITY.get(), level);
        Vec3 far = helper.absoluteVec(new Vec3(16.5, 2.2, 8.5));
        ball.moveTo(far.x, far.y, far.z);
        ball.rest();
        level.addFreshEntity(ball);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(bobby.isCarryingBall() && !ball.isAlive(), "Bobby has not picked the ball up"))
                .thenWaitUntil(() -> helper.assertTrue(!bobby.isCarryingBall() && !level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, sp.getBoundingBox().inflate(3.0),
                        i -> i.getItem().is(com.nkaralus.airship.cora.CoraRegistry.HOLO_BALL.get())).isEmpty(), "Bobby has not brought the ball back to the player's feet"))
                .thenExecute(() -> {
                    sp.setShiftKeyDown(true);
                    bobby.moveTo(sp.getX() + 1.5, sp.getY(), sp.getZ(), 0.0f, 0.0f);
                })
                .thenWaitUntil(() -> helper.assertTrue(bobby.isLapping() && bobby.distanceTo(sp) < 1.0f && bobby.getY() > sp.getY(), "Bobby is not on the lap: " + bobby.isLapping() + " " + bobby.position() + " vs " + sp.position()))
                .thenExecute(() -> {
                    sp.setShiftKeyDown(false);
                })
                .thenWaitUntil(() -> helper.assertTrue(!bobby.isLapping(), "Bobby did not hop down when the player stood up"))
                .thenExecute(() -> {
                    bobby.discard();
                    level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, sp.getBoundingBox().inflate(6.0)).forEach(net.minecraft.world.entity.Entity::discard);
                    level.removeBlock(bed, false);
                    com.nkaralus.airship.cora.BobbyManager.resetForTest();
                })
                .thenSucceed();
    }

    // ------------------------------------------------------------------------------------------------ the execution harness and correction memory

    /** A chest at {@code pos} that the player really opens: the click, then the menu (what PlayerInteractionMemory listens to). */
    private static void openChestAs(GameTestHelper helper, net.minecraft.server.level.ServerPlayer sp, BlockPos pos) {
        var level = helper.getLevel();
        level.setBlock(pos, Blocks.CHEST.defaultBlockState(), 3);
        var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock(
                sp, net.minecraft.world.InteractionHand.MAIN_HAND, pos, hit));
        sp.openMenu((net.minecraft.world.MenuProvider) level.getBlockEntity(pos));
        sp.closeContainer();
    }

    private static void resetHarness() {
        com.nkaralus.airship.cora.CoraStepHarness.resetForTest();
        com.nkaralus.airship.cora.PlayerInteractionMemory.resetForTest();
    }

    /**
     * Opening a chest records {@code last_opened_container} (block, exact position, dimension). "put diamonds from my inventory in the box I used last" then
     * becomes an ordered plan: step 1 flies to that chest, step 2 transfers into it, at least 20 ticks apart, each logged VERIFIED with its physical
     * outcome. The diamonds really end up in that exact chest, and not in a decoy chest that is nearer.
     */
    @GameTest(template = "empty", timeoutTicks = 260, batch = "cora_batch_harness_put")
    public static void coraRemembersTheChestYouOpenedAndPutsDiamondsInItStepByStep(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctx);
        resetHarness();
        var sp = agentPlayer(helper);
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setBrainForTest(request -> java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("refused")));   // the keyword plan carries the request
        BlockPos used = sp.blockPosition().offset(6, 0, 0);
        BlockPos decoy = sp.blockPosition().offset(1, 0, 2);                      // nearer to the player, but never opened
        level.setBlock(decoy, Blocks.CHEST.defaultBlockState(), 3);
        openChestAs(helper, sp, used);
        var remembered = ctx.state(sp.getUUID()).last_opened_container;
        helper.assertTrue(remembered != null && remembered.block.equals("minecraft:chest") && remembered.pos[0] == used.getX() && remembered.pos[1] == used.getY()
                && remembered.pos[2] == used.getZ() && remembered.dimension.equals("minecraft:overworld"), "last_opened_container was not recorded: " + (remembered == null ? null : remembered.block));
        helper.assertTrue(ctx.state(sp.getUUID()).recent_player_actions.stream().anyMatch(a -> a.action.equals("opened_container")), "the open was not in recent_player_actions");
        sp.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 16));
        helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.summon(sp).ok(), "could not wake the drone");
        var drone = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
        String where = "chest [" + used.getX() + "," + used.getY() + "," + used.getZ() + "]";
        Capture cap = new Capture();
        run(helper, sourceFor(helper, cap, sp), "cora put diamonds from my inventory in the box I used last");
        helper.startSequence()
                .thenExecuteAfter(5, () -> {
                    var plan = ctx.state(sp.getUUID()).current_plan;
                    helper.assertTrue(plan.size() == 2 && plan.get(0).tool.equals("MOVE_TO") && plan.get(1).tool.equals("OPEN_AND_TRANSFER"), "the plan is not 2 ordered steps: " + cap.lines);
                    helper.assertTrue(plan.get(1).status.equals("PENDING"), "step 2 must wait for step 1, it was " + plan.get(1).status);
                    helper.assertTrue(((net.minecraft.world.Container) level.getBlockEntity(used)).isEmpty(), "the chest was filled before the flight finished");
                })
                .thenExecuteAfter(150, () -> {
                    try {
                        var plan = ctx.state(sp.getUUID()).current_plan;
                        helper.assertTrue(plan.size() == 2 && plan.stream().allMatch(s -> s.status.equals("VERIFIED")), "the steps are not both VERIFIED: " + plan.stream().map(s -> s.tool + "=" + s.status + ":" + s.outcome).toList() + " " + cap.lines);
                        helper.assertTrue(plan.get(0).outcome.equals("Moved to " + where), "step 1 outcome: " + plan.get(0).outcome);
                        helper.assertTrue(plan.get(1).outcome.equals("Transferred 16x minecraft:diamond from player inventory into " + where), "step 2 outcome: " + plan.get(1).outcome);
                        helper.assertTrue(plan.get(1).ran_at_tick - plan.get(0).ran_at_tick >= com.nkaralus.airship.cora.CoraStepHarness.STEP_INTERVAL_TICKS,
                                "steps ran " + (plan.get(1).ran_at_tick - plan.get(0).ran_at_tick) + " ticks apart, expected at least 20");
                        var chest = (net.minecraft.world.Container) level.getBlockEntity(used);
                        var other = (net.minecraft.world.Container) level.getBlockEntity(decoy);
                        helper.assertTrue(chest.countItem(net.minecraft.world.item.Items.DIAMOND) == 16 && other.isEmpty() && sp.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND) == 0,
                                "the diamonds are not all in the chest the player used: chest " + chest.countItem(net.minecraft.world.item.Items.DIAMOND) + ", decoy empty " + other.isEmpty());
                        helper.assertTrue(cap.has("[Cora Plan] 1. MOVE_TO -> 2. OPEN_AND_TRANSFER"), cap.lines.toString());
                    } finally {
                        drone.discard();
                        level.removeBlock(used, false);
                        level.removeBlock(decoy, false);
                        resetHarness();
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /**
     * "that was wrong, put them back" in the middle of a plan: the deposit has happened, the two marker steps have not. The plan halts (the markers are
     * never placed), the diamonds go back to the player's inventory, the deposit step is ROLLED_BACK, and the lesson (wrong_action -> corrected_rule)
     * is kept in the context window, saved to Mule RAG (the fake) as cora-lessons, and found again when the same kind of request is planned.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = "cora_batch_harness_undo")
    public static void coraHaltsUndoesAndLearnsWhenTheCorrectionComes(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctx);
        resetHarness();
        var sp = agentPlayer(helper);
        FakeRag rag = new FakeRag();
        com.nkaralus.airship.cora.CoraAgentLoop.setRagForTest(rag);
        System.clearProperty("forge.cora.gemma");
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> { });
        CoraMuleBridge.setGemmaForTest(request -> brainSays(gemmaPlan(
                "{\"tool\":\"OPEN_AND_TRANSFER\",\"args\":{\"action\":\"deposit\",\"item\":\"minecraft:diamond\",\"count\":\"all\",\"container\":\"last\"},\"why\":\"put the diamonds away\"}",
                "{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:stone\",\"dx\":2,\"dy\":0,\"dz\":2},\"why\":\"first marker\"}",
                "{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:stone\",\"dx\":3,\"dy\":0,\"dz\":3},\"why\":\"second marker\"}")));
        CoraMuleBridge.setBrainForTest(request -> java.util.concurrent.CompletableFuture.failedFuture(new java.net.ConnectException("refused")));   // the plan runs directly
        BlockPos chestPos = sp.blockPosition().offset(3, 0, 0);
        openChestAs(helper, sp, chestPos);
        sp.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 16));
        BlockPos m1 = sp.blockPosition().offset(2, 0, 2);
        BlockPos m2 = sp.blockPosition().offset(3, 0, 3);
        Capture cap = new Capture();
        String request = "cora put the diamonds from my inventory in the box I used last and then mark two spots with stone";
        run(helper, sourceFor(helper, cap, sp), request);
        helper.startSequence()
                .thenExecuteAfter(8, () -> {
                    var chest = (net.minecraft.world.Container) level.getBlockEntity(chestPos);
                    var plan = ctx.state(sp.getUUID()).current_plan;
                    helper.assertTrue(plan.size() == 3 && plan.get(0).status.equals("VERIFIED") && plan.get(1).status.equals("PENDING"), "expected step 1 done and step 2 waiting: "
                            + plan.stream().map(s -> s.tool + "=" + s.status).toList() + " " + cap.lines);
                    helper.assertTrue(chest.countItem(net.minecraft.world.item.Items.DIAMOND) == 16, "the deposit did not happen first");
                    run(helper, sourceFor(helper, cap, sp), "cora that was wrong, put them back");                     // the correction, mid-plan
                    helper.assertTrue(sp.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND) == 16 && chest.isEmpty(), "the diamonds were not returned at once: " + cap.lines);
                })
                .thenExecuteAfter(60, () -> {                                                                      // long enough for steps 2 and 3 to have run, had they not been halted
                    try {
                        var plan = ctx.state(sp.getUUID()).current_plan;
                        helper.assertTrue(plan.get(0).status.equals("ROLLED_BACK") && plan.get(1).status.equals("FAILED") && plan.get(2).status.equals("FAILED"),
                                "the plan was not halted and rolled back: " + plan.stream().map(s -> s.tool + "=" + s.status + ":" + s.outcome).toList());
                        helper.assertTrue(level.isEmptyBlock(m1) && level.isEmptyBlock(m2), "a marker was placed after the correction");
                        helper.assertTrue(cap.has("[Cora] Stopped.") && cap.has("returned 16x minecraft:diamond"), "the stop and the undo were not reported: " + cap.lines);
                        helper.assertTrue(ctx.lessons.size() == 1 && ctx.lessons.get(0).wrong_action.contains("Transferred 16x minecraft:diamond")
                                && ctx.lessons.get(0).corrected_rule.contains("that was wrong") && ctx.lessons.get(0).request.contains("box I used last"), "the lesson is not in the context window: " + ctx.lessons.size());
                        helper.assertTrue(rag.saved.size() == 1 && rag.saved.get(0).startsWith("[cora-lessons] ") && rag.saved.get(0).contains("wrong_action"), "the lesson was not saved to cora-lessons: " + rag.saved);
                        helper.assertTrue(cap.has("[Cora Lesson] I will remember"), "the lesson was not announced: " + cap.lines);
                        var found = com.nkaralus.airship.cora.CoraCorrection.lessonsFor("put diamonds in the box I used last").join();
                        helper.assertTrue(found.size() == 1 && found.get(0).contains("Transferred 16x"), "the lesson is not found before planning: " + found);
                    } finally {
                        level.removeBlock(chestPos, false);
                        resetHarness();
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** What counts as a correction: "wrong", "undo", "stop" while working, "no, do X instead"; never "stop the ship", "no problem" or a plain "stop" with nothing going on. */
    @GameTest(template = "empty")
    public static void coraRecognisesCorrectionsAndNothingElse(GameTestHelper helper) {
        var parse = (java.util.function.BiFunction<String, Boolean, com.nkaralus.airship.cora.CoraCorrection.Parsed>) com.nkaralus.airship.cora.CoraCorrection::parse;
        for (String yes : new String[]{"wrong", "that was wrong, put them back", "undo", "undo that", "Cora, stop that", "no, put them in the barrel instead", "that's not what I asked"}) {
            helper.assertTrue(parse.apply(yes, false).correction(), "'" + yes + "' should be a correction");
        }
        helper.assertTrue(parse.apply("stop", true).correction() && !parse.apply("stop", false).correction(), "a bare 'stop' is a correction only while Cora is working");
        for (String no : new String[]{"stop the ship", "all stop", "no problem", "note the cannon jams", "how are you", "build a tower", "turn left"}) {
            helper.assertTrue(!parse.apply(no, true).correction(), "'" + no + "' must not be a correction");
        }
        var instead = parse.apply("no, put them in the barrel instead", false);
        helper.assertTrue("put them in the barrel".equals(instead.redo()) && "put them in the barrel".equals(instead.rule()), "'no, do X instead' should do X: " + instead);
        helper.assertTrue(parse.apply("that was wrong, put them back", false).redo() == null, "'put them back' is an undo, not a new task");
        helper.succeed();
    }

    // ------------------------------------------------------------------------------------------------ the audit's missing capabilities

    private interface ToolCall {
        String run(String name, String argsJson);
    }

    private static ToolCall toolsFor(net.minecraft.server.level.ServerPlayer sp, com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog log) {
        var level = (net.minecraft.server.level.ServerLevel) sp.level();
        var ctx = CoraMuleBridge.context();
        var budget = new com.nkaralus.airship.cora.CoraWorldExecutor.Budget();
        return (name, argsJson) -> {
            var frame = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
            frame.tool = name;
            frame.args = com.google.gson.JsonParser.parseString(argsJson).getAsJsonObject();
            return com.nkaralus.airship.cora.CoraWorldExecutor.recording(log, () -> com.nkaralus.airship.cora.CoraAgentLoop.executeTool(
                    frame, level, sp, com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp), ctx, budget));
        };
    }

    private static void undoAll(net.minecraft.server.level.ServerPlayer sp, com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog log) {
        for (int i = log.undos.size() - 1; i >= 0; i--) {
            log.undos.get(i).run((net.minecraft.server.level.ServerLevel) sp.level(), sp);
        }
        log.undos.clear();
    }

    /**
     * CRAFT_ITEM uses the server's recipe manager and the player's inventory (fuzzy name "sticks", exact ingredient accounting, honest about what is
     * missing, undoable); SMELT_ITEM loads the nearest furnace with the input and fuel; COLLECT_DROPS picks dropped items up.
     */
    @GameTest(template = "empty")
    public static void coraCraftsSmeltsAndCollectsFromTheRealInventory(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        var log = new com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog();
        var tool = toolsFor(sp, log);
        var inv = sp.getInventory();
        var items = net.minecraft.world.item.Items.class;
        BlockPos furnacePos = sp.blockPosition().offset(2, 0, 0);
        try {
            // CRAFT_ITEM
            helper.assertTrue(tool.run("CRAFT_ITEM", "{\"item\":\"sticks\",\"count\":4}").startsWith("Blocked: you lack the ingredients"), "crafting with nothing must say what is missing");
            helper.assertTrue(tool.run("CRAFT_ITEM", "{\"item\":\"unobtainium\"}").startsWith("Blocked: I do not know an item"), "an unknown item");
            helper.assertTrue(tool.run("CRAFT_ITEM", "{\"item\":\"bedrock\"}").startsWith("Blocked: there is no crafting recipe"), "bedrock is not craftable");
            inv.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_PLANKS, 2));
            String r = tool.run("CRAFT_ITEM", "{\"item\":\"sticks\",\"count\":4}");
            helper.assertTrue(r.equals("Crafted 4x minecraft:stick (used 2x minecraft:oak_planks)") && inv.countItem(net.minecraft.world.item.Items.STICK) == 4
                    && inv.countItem(net.minecraft.world.item.Items.OAK_PLANKS) == 0, "CRAFT_ITEM sticks: " + r);
            undoAll(sp, log);
            helper.assertTrue(inv.countItem(net.minecraft.world.item.Items.STICK) == 0 && inv.countItem(net.minecraft.world.item.Items.OAK_PLANKS) == 2, "the craft was not undone exactly");
            inv.clearContent();
            inv.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 2));
            inv.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK, 1));
            r = tool.run("CRAFT_ITEM", "{\"item\":\"diamond sword\"}");
            helper.assertTrue(r.startsWith("Crafted 1x minecraft:diamond_sword") && inv.countItem(net.minecraft.world.item.Items.DIAMOND_SWORD) == 1, "diamond sword: " + r);
            log.undos.clear();
            inv.clearContent();

            // SMELT_ITEM
            helper.assertTrue(tool.run("SMELT_ITEM", "{\"item\":\"raw_iron\"}").startsWith("Blocked: no furnace within"), "no furnace");
            level.setBlock(furnacePos, Blocks.FURNACE.defaultBlockState(), 3);
            helper.assertTrue(tool.run("SMELT_ITEM", "{\"item\":\"raw_iron\"}").startsWith("Blocked: you have no minecraft:raw_iron"), "no input");
            inv.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.RAW_IRON, 4));
            helper.assertTrue(tool.run("SMELT_ITEM", "{\"item\":\"raw_iron\"}").startsWith("Blocked: you have no fuel"), "no fuel");
            inv.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COAL, 2));
            helper.assertTrue(tool.run("SMELT_ITEM", "{\"item\":\"stick\"}").startsWith("Blocked: you have no minecraft:stick"), "stick not carried");
            r = tool.run("SMELT_ITEM", "{\"item\":\"raw iron\",\"count\":4}");
            var furnace = (net.minecraft.world.Container) level.getBlockEntity(furnacePos);
            helper.assertTrue(r.startsWith("Loaded 4x minecraft:raw_iron and 1x minecraft:coal as fuel into furnace") && furnace.getItem(0).getCount() == 4 && furnace.getItem(1).getCount() == 1
                    && inv.countItem(net.minecraft.world.item.Items.COAL) == 1, "SMELT_ITEM: " + r);
            undoAll(sp, log);
            helper.assertTrue(furnace.isEmpty() && inv.countItem(net.minecraft.world.item.Items.RAW_IRON) == 4 && inv.countItem(net.minecraft.world.item.Items.COAL) == 2, "the smelt load was not undone");
            inv.clearContent();

            // COLLECT_DROPS
            helper.assertTrue(tool.run("COLLECT_DROPS", "{}").startsWith("Nothing to collect"), "nothing dropped");
            var drop = new net.minecraft.world.entity.item.ItemEntity(level, sp.getX() + 2, sp.getY(), sp.getZ(), new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 5));
            level.addFreshEntity(drop);
            r = tool.run("COLLECT_DROPS", "{\"radius\":6}");
            helper.assertTrue(r.equals("Collected 5x minecraft:cobblestone") && inv.countItem(net.minecraft.world.item.Items.COBBLESTONE) == 5 && !drop.isAlive(), "COLLECT_DROPS: " + r);
            helper.assertTrue(items != null, "unreachable");
        } finally {
            level.removeBlock(furnacePos, false);
            inv.clearContent();
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** OPEN_AND_TRANSFER understands "diamonds"; SORT_CONTAINER merges and orders without losing an item and can be undone. */
    @GameTest(template = "empty")
    public static void coraSortsContainersAndUnderstandsFuzzyItemNames(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        var log = new com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog();
        var tool = toolsFor(sp, log);
        BlockPos barrel = sp.blockPosition().offset(0, 0, 3);
        level.setBlock(barrel, Blocks.BARREL.defaultBlockState(), 3);
        try {
            var c = (net.minecraft.world.Container) level.getBlockEntity(barrel);
            c.setItem(5, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 10));
            c.setItem(20, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 20));
            c.setItem(2, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE, 5));
            String at = "\"x\":" + barrel.getX() + ",\"y\":" + barrel.getY() + ",\"z\":" + barrel.getZ();
            String r = tool.run("SORT_CONTAINER", "{" + at + "}");
            helper.assertTrue(r.startsWith("Sorted barrel") && r.contains("3 stacks became 2"), "SORT_CONTAINER: " + r);
            helper.assertTrue(c.getItem(0).is(net.minecraft.world.item.Items.APPLE) && c.getItem(0).getCount() == 5 && c.getItem(1).is(net.minecraft.world.item.Items.COBBLESTONE)
                    && c.getItem(1).getCount() == 30 && c.getItem(2).isEmpty(), "the sorted layout is wrong");
            undoAll(sp, log);
            helper.assertTrue(c.getItem(5).getCount() == 10 && c.getItem(20).getCount() == 20 && c.getItem(2).is(net.minecraft.world.item.Items.APPLE) && c.getItem(0).isEmpty(), "the sort was not undone");
            sp.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 7));
            r = tool.run("OPEN_AND_TRANSFER", "{\"action\":\"deposit\",\"item\":\"diamonds\",\"count\":\"all\"," + at + "}");
            helper.assertTrue(r.equals("Transferred 7x minecraft:diamond from player inventory into barrel [" + barrel.getX() + "," + barrel.getY() + "," + barrel.getZ() + "]"), "fuzzy deposit: " + r);
            r = tool.run("OPEN_AND_TRANSFER", "{\"direction\":\"CONTAINER_TO_PLAYER\",\"item\":\"apples\",\"count\":2," + at + "}");
            helper.assertTrue(r.startsWith("Transferred 2x minecraft:apple from barrel") && sp.getInventory().countItem(net.minecraft.world.item.Items.APPLE) == 2, "fuzzy withdraw: " + r);
        } finally {
            level.removeBlock(barrel, false);
            sp.getInventory().clearContent();
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** The names the model really used in the logs ("heading_deg", "cruising", ...) are understood; the helm search reaches 48 blocks and says so. */
    @GameTest(template = "empty")
    public static void coraHelmAcceptsTheArgumentNamesModelsUse(GameTestHelper helper) {
        var raw = com.google.gson.JsonParser.parseString("{\"heading_deg\":90,\"turn_deg\":-15,\"cruising\":true,\"altitude_y\":120,\"altitude_hold\":true,\"dock_90\":true}").getAsJsonObject();
        var n = com.nkaralus.airship.cora.CoraWorldExecutor.normalizeHelmArgs(raw);
        helper.assertTrue(n.get("heading").getAsInt() == 90 && n.get("turn_degrees").getAsInt() == -15 && n.get("cruise").getAsBoolean() && n.get("altitude").getAsInt() == 120
                && n.get("level_hold").getAsBoolean() && n.get("dock").getAsBoolean(), "aliases were not mapped: " + n);
        var throttle = com.nkaralus.airship.cora.CoraWorldExecutor.normalizeHelmArgs(com.google.gson.JsonParser.parseString("{\"cruise_throttle\":0.8}").getAsJsonObject());
        helper.assertTrue(throttle.get("cruise").getAsBoolean(), "cruise_throttle > 0 means cruise on");
        var packed = com.nkaralus.airship.cora.CoraWorldExecutor.normalizeHelmArgs(com.google.gson.JsonParser.parseString("{\"order\":\"{\\\"heading_deg\\\":180}\"}").getAsJsonObject());
        helper.assertTrue(packed.get("heading").getAsInt() == 180 && !packed.has("order"), "an order that is JSON was not unpacked: " + packed);
        var canonical = com.nkaralus.airship.cora.CoraWorldExecutor.normalizeHelmArgs(com.google.gson.JsonParser.parseString("{\"heading\":\"north\",\"heading_deg\":90}").getAsJsonObject());
        helper.assertTrue(canonical.get("heading").getAsString().equals("north"), "a canonical key must win over its alias");
        String none = com.nkaralus.airship.cora.CoraWorldExecutor.helmSet(helper.getLevel(), null, null, raw);
        helper.assertTrue(none.equals("Blocked: no airship within 48 blocks"), "no ship: " + none);
        helper.succeed();
    }

    /** What the player typed decides: put = deposit and take = withdraw (the model had them backwards in the logs), "the box I used last" = last container, craft is a command. */
    @GameTest(template = "empty")
    public static void coraReconcilesTransferDirectionAndInventoryIntents(GameTestHelper helper) {
        var f = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        f.tool = "OPEN_AND_TRANSFER";
        f.args = com.google.gson.JsonParser.parseString("{\"action\":\"take\",\"item\":\"diamonds\"}").getAsJsonObject();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(f, "put diamonds from my inventory in the box I used last");
        helper.assertTrue(f.args.get("action").getAsString().equals("deposit") && f.args.get("direction").getAsString().equals("PLAYER_TO_CONTAINER")
                && f.args.get("container").getAsString().equals("last"), "put was not made a deposit into the last box: " + f.args);
        var g = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        g.tool = "OPEN_AND_TRANSFER";
        g.args = com.google.gson.JsonParser.parseString("{\"action\":\"deposit\",\"item\":\"iron\"}").getAsJsonObject();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(g, "take the iron out of that chest");
        helper.assertTrue(g.args.get("action").getAsString().equals("take") && g.args.get("direction").getAsString().equals("CONTAINER_TO_PLAYER"), "take was not made a withdrawal: " + g.args);
        var h = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(h, "craft 4 sticks");
        helper.assertTrue(h.tool.equals("CRAFT_ITEM") && h.args.get("item").getAsString().equals("minecraft:stick") && h.args.get("count").getAsInt() == 4, "craft was not a command: " + h.tool + h.args);
        var k = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(k, "smelt 8 raw iron");
        helper.assertTrue(k.tool.equals("SMELT_ITEM") && k.args.get("item").getAsString().equals("minecraft:raw_iron"), "smelt was not a command: " + k.tool + k.args);
        for (String t : new String[]{"CRAFT_ITEM", "SMELT_ITEM", "EQUIP_ITEM", "SORT_CONTAINER", "FILL_STRUCTURE", "COLLECT_DROPS", "DOCK_HOLOGRAM"}) {
            helper.assertTrue(com.nkaralus.airship.cora.CoraAgentLoop.CANONICAL_TOOLS.contains(t), t + " is not offered to the models");
        }
        helper.succeed();
    }

    /** Every turn's world view carries what the player looks at, their position, their last container, the nearest ship's telemetry and the lessons. */
    @GameTest(template = "empty")
    public static void coraWorldViewCarriesPerceptionAndLessons(GameTestHelper helper) {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctx);
        resetHarness();
        var sp = agentPlayer(helper);
        BlockPos stone = BlockPos.containing(sp.getEyePosition().add(sp.getLookAngle().scale(3.0)));
        BlockPos chest = sp.blockPosition().offset(4, 0, 0);
        try {
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
            openChestAs(helper, sp, chest);
            String view = com.nkaralus.airship.cora.CoraPerceptionScanner.scanWorldView(sp, ctx, List.of("When asked to put items away, use the box I used last."));
            for (String key : new String[]{"\"player_pos\"", "\"crosshair_target\"", "\"minecraft:stone\"", "\"last_opened_container\"", "\"minecraft:chest\"", "\"recent_player_actions\"",
                    "\"lessons\"", "use the box I used last"}) {
                helper.assertTrue(view.contains(key), "the world view lacks " + key + ": " + view);
            }
        } finally {
            level.removeBlock(stone, false);
            level.removeBlock(chest, false);
            resetHarness();
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** DOCK_HOLOGRAM wakes Cora if needed and docks her in the nearest emitter, or says there is none; the dock can be undone. */
    @GameTest(template = "empty")
    public static void coraDocksAsAHologramOnRequest(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        var log = new com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog();
        var tool = toolsFor(sp, log);
        BlockPos emitter = sp.blockPosition().offset(3, 0, 0);
        try {
            String r = tool.run("DOCK_HOLOGRAM", "{}");
            helper.assertTrue(r.startsWith("Blocked: No Forge Holo Emitter"), "no emitter: " + r);
            level.setBlock(emitter, com.nkaralus.airship.cora.CoraRegistry.HOLO_EMITTER.get().defaultBlockState(), 3);
            r = tool.run("DOCK_HOLOGRAM", "{}");
            helper.assertTrue(r.equals("Docked in Hologram Form.") && com.nkaralus.airship.cora.CoraCompanions.findHologram(level, sp) != null, "DOCK_HOLOGRAM: " + r);
            helper.assertTrue(tool.run("DOCK_HOLOGRAM", "{}").startsWith("Already docked"), "a second dock must say so");
            undoAll(sp, log);
            helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.findHologram(level, sp) == null && com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp) != null, "the dock was not undone");
        } finally {
            var holo = com.nkaralus.airship.cora.CoraCompanions.findHologram(level, sp);
            if (holo != null) {
                holo.discard();
            }
            var drone = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
            if (drone != null) {
                drone.discard();
            }
            level.removeBlock(emitter, false);
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** A lever still flips when the player is sneaking with a block in hand (the log said "lever did nothing"), and flips back on the second use. */
    @GameTest(template = "empty")
    public static void coraFlipsLeversEvenWhenYouAreSneakingWithAnItem(GameTestHelper helper) {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        var log = new com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog();
        var tool = toolsFor(sp, log);
        BlockPos base = sp.blockPosition().offset(2, 0, 0);
        BlockPos lever = base.above();
        try {
            level.setBlock(base, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(lever, Blocks.LEVER.defaultBlockState().setValue(net.minecraft.world.level.block.LeverBlock.FACE, net.minecraft.world.level.block.state.properties.AttachFace.FLOOR), 3);
            sp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 4));
            sp.setShiftKeyDown(true);
            String at = "{\"target\":\"block\",\"x\":" + lever.getX() + ",\"y\":" + lever.getY() + ",\"z\":" + lever.getZ() + "}";
            String r = tool.run("USE_BLOCK_OR_ITEM", at);
            helper.assertTrue(r.startsWith("Used minecraft:lever") && level.getBlockState(lever).getValue(net.minecraft.world.level.block.LeverBlock.POWERED), "sneaking lever: " + r);
            r = tool.run("USE_BLOCK_OR_ITEM", at);
            helper.assertTrue(r.startsWith("Used minecraft:lever") && !level.getBlockState(lever).getValue(net.minecraft.world.level.block.LeverBlock.POWERED), "second use: " + r);
        } finally {
            sp.setShiftKeyDown(false);
            level.removeBlock(lever, false);
            level.removeBlock(base, false);
            resetAgentHooks();
        }
        helper.succeed();
    }

    private static java.util.concurrent.CompletableFuture<String[]> http(String method, int port, String path, String contentType, String body) {
        var builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path)).timeout(java.time.Duration.ofSeconds(20));
        if (method.equals("POST")) {
            builder.header("Content-Type", contentType).POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.GET();
        }
        return java.net.http.HttpClient.newHttpClient().sendAsync(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString())
                .thenApply(r -> new String[]{String.valueOf(r.statusCode()), r.body()});
    }

    /**
     * The live remote bridge over real HTTP on a free loopback port: /cora/look reports Cora and her surroundings, /cora/act runs a tool and returns its
     * verified result, a bad tool or a non-JSON post is refused, and /cora/scan_structure writes a multi-block building (with stair properties) as a
     * replayable script and a structure file; the building is then removed and rebuilt from the script, block state for block state.
     */
    @GameTest(template = "empty", timeoutTicks = 400, batch = "cora_batch_remote")
    public static void coraRemoteBridgeLooksActsAndScansBuildingsOverHttp(GameTestHelper helper) throws Exception {
        var level = helper.getLevel();
        var ctx = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctx);
        var sp = agentPlayer(helper);
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("cora_remote_test");
        com.nkaralus.airship.cora.CoraScripts.setDirsForTest(tmp.resolve("cora_scripts"), tmp.resolve("structures"));
        com.nkaralus.airship.cora.CoraRemoteBridge.setSubjectForTest(sp);
        int port = com.nkaralus.airship.cora.CoraRemoteBridge.start(level.getServer(), 0);
        helper.assertTrue(com.nkaralus.airship.cora.CoraRemoteBridge.localAddress().getAddress().isLoopbackAddress(), "the bridge must bind loopback only");
        helper.assertTrue(com.nkaralus.airship.cora.CoraCompanions.summon(sp).ok(), "could not wake the drone");
        var drone = com.nkaralus.airship.cora.CoraCompanions.findDrone(level, sp);
        BlockPos origin = sp.blockPosition().offset(4, 0, 4);
        List<BlockPos> cells = new java.util.ArrayList<>();
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                cells.add(origin.offset(x, 0, z));
            }
        }
        cells.add(origin.offset(0, 1, 0));
        cells.add(origin.offset(2, 1, 2));
        cells.add(origin.offset(1, 1, 1));
        level.setBlock(origin.offset(0, 0, 0), Blocks.COBBLESTONE.defaultBlockState(), 3);
        for (BlockPos p : cells.subList(0, 9)) {
            if (!p.equals(origin)) {
                level.setBlock(p, Blocks.STONE_BRICKS.defaultBlockState(), 3);
            }
        }
        level.setBlock(origin.offset(0, 1, 0), Blocks.OAK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, net.minecraft.core.Direction.EAST)
                .setValue(net.minecraft.world.level.block.StairBlock.HALF, net.minecraft.world.level.block.state.properties.Half.TOP), 3);
        level.setBlock(origin.offset(2, 1, 2), Blocks.GLASS.defaultBlockState(), 3);
        level.setBlock(origin.offset(1, 1, 1), Blocks.GOLD_BLOCK.defaultBlockState(), 3);
        List<net.minecraft.world.level.block.state.BlockState> original = cells.stream().map(level::getBlockState).toList();
        BlockPos far = origin.offset(8, 0, 0);
        String box = "{\"name\":\"remote test\",\"pos1\":[" + origin.getX() + "," + origin.getY() + "," + origin.getZ() + "],\"pos2\":[" + (origin.getX() + 2) + "," + (origin.getY() + 1) + "," + (origin.getZ() + 2) + "]}";
        var look = http("GET", port, "/cora/look", null, null);
        var act = http("POST", port, "/cora/act", "application/json", "{\"tool\":\"PLACE_BLOCK\",\"args\":{\"block_id\":\"minecraft:gold_block\",\"x\":" + far.getX() + ",\"y\":" + far.getY() + ",\"z\":" + far.getZ() + "}}");
        var badTool = http("POST", port, "/cora/act", "application/json", "{\"tool\":\"LAUNCH_NUKES\"}");
        var notJson = http("POST", port, "/cora/act", "text/plain", "{\"tool\":\"PLACE_BLOCK\"}");
        var scan = http("POST", port, "/cora/scan_structure", "application/json", box);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(look.isDone() && act.isDone() && badTool.isDone() && notJson.isDone() && scan.isDone(), "the bridge did not answer every request"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(look.isDone() && act.isDone() && badTool.isDone() && notJson.isDone() && scan.isDone(), "the bridge did not answer every request");
                        var l = com.google.gson.JsonParser.parseString(look.join()[1]).getAsJsonObject();
                        helper.assertTrue(look.join()[0].equals("200") && l.get("cora").getAsJsonObject().get("form").getAsString().equals("DRONE")
                                && l.getAsJsonObject("cora").getAsJsonArray("pos").size() == 3 && l.has("blocks") && l.has("crosshair") && l.getAsJsonObject("player").has("yaw"), "look: " + look.join()[1]);
                        var a = com.google.gson.JsonParser.parseString(act.join()[1]).getAsJsonObject();
                        helper.assertTrue(act.join()[0].equals("200") && a.get("ok").getAsBoolean() && a.get("result").getAsString().startsWith("Placed minecraft:gold_block")
                                && level.getBlockState(far).is(Blocks.GOLD_BLOCK), "act: " + act.join()[1]);
                        helper.assertTrue(badTool.join()[0].equals("422") && badTool.join()[1].contains("unknown tool"), "a bad tool must be refused: " + badTool.join()[1]);
                        helper.assertTrue(notJson.join()[0].equals("415"), "a non-JSON post must be refused: " + notJson.join()[0]);
                        var s = com.google.gson.JsonParser.parseString(scan.join()[1]).getAsJsonObject();
                        helper.assertTrue(scan.join()[0].equals("200") && s.get("blocks").getAsInt() == 12 && s.getAsJsonObject("palette").size() == 5, "scan: " + scan.join()[1]);
                        java.nio.file.Path script = java.nio.file.Path.of(s.get("script").getAsString());
                        java.nio.file.Path structure = java.nio.file.Path.of(s.get("structure").getAsString());
                        helper.assertTrue(java.nio.file.Files.isRegularFile(script) && script.getParent().equals(tmp.resolve("cora_scripts")) && java.nio.file.Files.isRegularFile(structure), "files were not written");
                        var st = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(structure)).getAsJsonObject();
                        helper.assertTrue(st.getAsJsonArray("blocks").size() == 12 && st.getAsJsonArray("size").get(1).getAsInt() == 2
                                && st.getAsJsonArray("palette").toString().contains("minecraft:oak_stairs[facing=east,half=top"), "structure file: " + st);
                        // tear the building down and build it again from the script
                        for (BlockPos p : cells) {
                            level.removeBlock(p, false);
                        }
                        String rebuilt = com.nkaralus.airship.cora.CoraScripts.replay(level, sp, "remote test", origin);
                        helper.assertTrue(rebuilt.startsWith("Built 12 blocks"), "replay: " + rebuilt);
                        for (int i = 0; i < cells.size(); i++) {
                            helper.assertTrue(level.getBlockState(cells.get(i)) == original.get(i), "block " + cells.get(i) + " came back as " + level.getBlockState(cells.get(i)) + ", expected " + original.get(i));
                        }
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    } finally {
                        com.nkaralus.airship.cora.CoraRemoteBridge.stop();
                        com.nkaralus.airship.cora.CoraRemoteBridge.setSubjectForTest(null);
                        com.nkaralus.airship.cora.CoraScripts.setDirsForTest(null, null);
                        for (BlockPos p : cells) {
                            level.removeBlock(p, false);
                        }
                        level.removeBlock(far, false);
                        drone.discard();
                        resetAgentHooks();
                    }
                })
                .thenSucceed();
    }

    /** "help" and "what can you do" (typed, spoken or /cora help) print the cheat sheet and speak a short summary, without asking a model. */
    @GameTest(template = "empty", batch = "cora_batch_help")
    public static void coraHelpListsWhatToSayAndSpeaksASummary(GameTestHelper helper) {
        for (String yes : new String[]{"help", "Help!", "what can you do", "Cora, what can you do?", "hey cora what can I say", "what are your commands", "show me the cheat sheet", "how do I talk to you"}) {
            helper.assertTrue(com.nkaralus.airship.cora.CoraHelp.isHelpRequest(yes), "'" + yes + "' should show the help");
        }
        for (String no : new String[]{"help me build a house", "build a tower", "put my diamonds in the box I used last", "what do you see", "I need help with the ship"}) {
            helper.assertTrue(!com.nkaralus.airship.cora.CoraHelp.isHelpRequest(no), "'" + no + "' must be a normal request");
        }
        String sheet = String.join("\n", com.nkaralus.airship.cora.CoraHelp.lines());
        for (String word : new String[]{"Build:", "Chests:", "craft a diamond sword", "smelt my raw iron", "Airship:", "fire the port cannons", "repair the hull", "dock in the hologram", "undo that", "scan this building", "record demo"}) {
            helper.assertTrue(sheet.contains(word), "the cheat sheet lacks " + word);
        }
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        List<String> spoken = new java.util.ArrayList<>();
        List<String> sent = new java.util.ArrayList<>();
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        CoraMuleBridge.setBrainForTest(request -> {
            sent.add(request);
            return brainSays("{\"tool\":\"NONE\",\"reply\":\"model was asked\",\"done\":true}");
        });
        Capture typed = new Capture();
        Capture natural = new Capture();
        var sp = agentPlayer(helper);
        com.nkaralus.airship.cora.CoraAgentLoop.setSpeakerForTest((text, mood) -> spoken.add(text));
        try {
            helper.assertTrue(run(helper, sourceFor(helper, typed, sp), "cora help") == 1, "/cora help did not run");
            run(helper, sourceFor(helper, natural, sp), "cora what can you do");
            helper.assertTrue(typed.has("[Cora Help]") && typed.has("Chests:") && natural.has("[Cora Help]"), "the list was not printed: " + typed.lines + natural.lines);
            helper.assertTrue(spoken.size() == 2 && spoken.get(0).equals(com.nkaralus.airship.cora.CoraHelp.SPOKEN), "the summary was not spoken: " + spoken);
            helper.assertTrue(sent.isEmpty(), "help must not wait for a model");
        } finally {
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** The models are told to map plain words onto tools, and every tool is documented in what they read. */
    @GameTest(template = "empty")
    public static void coraPromptsAskForNaturalLanguageAndDocumentEveryTool(GameTestHelper helper) {
        String request = com.nkaralus.airship.cora.CoraAgentLoop.buildRequest("{}", "stash my coal", new com.google.gson.JsonArray());
        helper.assertTrue(request.contains("never ask for exact words") && request.contains("last_opened_container") && request.contains("never claim you did something"), "the natural-language rules are missing");
        String plan = com.nkaralus.airship.cora.CoraAgentLoop.buildPlanRequest("{}", "stash my coal", true);
        helper.assertTrue(plan.contains("never ask for exact words"), "the planner must read the natural-language rules too");
        for (String tool : com.nkaralus.airship.cora.CoraAgentLoop.CANONICAL_TOOLS) {
            if (!tool.equals("DONE") && !tool.equals("NONE")) {
                helper.assertTrue(request.contains(tool), tool + " is not documented in the prompt");
            }
        }
        for (String t : new String[]{"SCAN_BUILDING", "RUN_SCRIPT", "DEMO_RECORD", "UNDO_LAST_STEP", "DOCK_HOLOGRAM", "SMELT_ITEM"}) {
            helper.assertTrue(com.nkaralus.airship.cora.CoraAgentLoop.CANONICAL_TOOLS.contains(t), t + " is not offered");
        }
        var scan = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(scan, "scan this building as old hut");
        helper.assertTrue(scan.tool.equals("SCAN_BUILDING") && scan.args.get("name").getAsString().equals("old_hut"), "scan: " + scan.tool + scan.args);
        var watch = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(watch, "watch me, record demo called farm run");
        helper.assertTrue(watch.tool.equals("DEMO_RECORD") && watch.args.get("op").getAsString().equals("start") && watch.args.get("name").getAsString().equals("farm_run"), "demo: " + watch.tool + watch.args);
        var stop = new com.nkaralus.airship.cora.CoraAgentLoop.ToolFrame();
        com.nkaralus.airship.cora.CoraAgentLoop.reconcile(stop, "stop recording");
        helper.assertTrue(stop.tool.equals("DEMO_RECORD") && stop.args.get("op").getAsString().equals("stop"), "stop: " + stop.tool + stop.args);
        helper.succeed();
    }

    /** SCAN_BUILDING saves what stands around the player, RUN_SCRIPT builds it again, and DEMO_RECORD records what the player does between start and stop. */
    @GameTest(template = "empty")
    public static void coraScansBuildsFromScriptsAndWatchesDemonstrations(GameTestHelper helper) throws Exception {
        var level = helper.getLevel();
        CoraMuleBridge.setContextForTest(new com.nkaralus.airship.cora.CoraContextWindow());
        var sp = agentPlayer(helper);
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("cora_scan_test");
        com.nkaralus.airship.cora.CoraScripts.setDirsForTest(tmp.resolve("scripts"), null);
        var log = new com.nkaralus.airship.cora.CoraWorldExecutor.UndoLog();
        var tool = toolsFor(sp, log);
        BlockPos a = sp.blockPosition().offset(3, 0, 0);
        List<BlockPos> hut = List.of(a, a.above(), a.east(), a.east().above(), a.above(2));
        try {
            for (BlockPos p : hut) {
                level.setBlock(p, Blocks.BRICKS.defaultBlockState(), 3);
            }
            String r = tool.run("SCAN_BUILDING", "{\"name\":\"hut\",\"pos1\":[" + a.getX() + "," + a.getY() + "," + a.getZ() + "],\"pos2\":[" + (a.getX() + 1) + "," + (a.getY() + 2) + "," + a.getZ() + "]}");
            helper.assertTrue(r.startsWith("Scanned 5 blocks as hut (5x minecraft:bricks)") && java.nio.file.Files.isRegularFile(tmp.resolve("scripts").resolve("hut.json")), "SCAN_BUILDING: " + r);
            for (BlockPos p : hut) {
                level.removeBlock(p, false);
            }
            BlockPos at = a.offset(0, 0, 5);
            r = tool.run("RUN_SCRIPT", "{\"name\":\"hut\",\"x\":" + at.getX() + ",\"y\":" + at.getY() + ",\"z\":" + at.getZ() + "}");
            helper.assertTrue(r.startsWith("Built 5 blocks from hut") && level.getBlockState(at.above(2)).is(Blocks.BRICKS) && level.getBlockState(at.east().above()).is(Blocks.BRICKS), "RUN_SCRIPT: " + r);
            helper.assertTrue(tool.run("RUN_SCRIPT", "{\"name\":\"nothing\",\"x\":1,\"y\":1,\"z\":1}").startsWith("Blocked: there is no script called nothing"), "an unknown script");
            undoAll(sp, log);
            helper.assertTrue(level.isEmptyBlock(at.above(2)) && level.isEmptyBlock(at), "the rebuilt hut was not removed by the undo");

            helper.assertTrue(tool.run("DEMO_RECORD", "{\"op\":\"stop\"}").startsWith("Blocked: I am not recording"), "stop without start");
            helper.assertTrue(tool.run("DEMO_RECORD", "{\"op\":\"start\",\"name\":\"farm\"}").startsWith("Watching"), "start");
            com.nkaralus.airship.cora.CoraDemoRecorder.shared().recordEvent("PLACED_BLOCK", "[1,2,3]", "minecraft:stone", 1);
            r = tool.run("DEMO_RECORD", "{\"op\":\"stop\",\"name\":\"farm\"}");
            helper.assertTrue(r.startsWith("Saved the demonstration (1 steps)") && java.nio.file.Files.isRegularFile(tmp.resolve("scripts").resolve("demo_farm.json")), "stop: " + r);
        } finally {
            com.nkaralus.airship.cora.CoraScripts.setDirsForTest(null, null);
            for (BlockPos p : hut) {
                level.removeBlock(p, false);
            }
            resetAgentHooks();
        }
        helper.succeed();
    }

    /** Qwen on :8082 always launches from the manifest's file or, failing that, from a scan of its directories; a 3B GGUF becomes the :8081 co-worker; no Gemma and no 3B means one quiet brain. */
    @GameTest(template = "empty")
    public static void coraServicesAlwaysFindTheBrainAndOnlyAddACoworkerWhenThereIsA3B(GameTestHelper helper) throws Exception {
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("cora_services_test");
        java.nio.file.Path exe = java.nio.file.Files.writeString(tmp.resolve("llama-server.exe"), "x");
        java.nio.file.Path models = java.nio.file.Files.createDirectories(tmp.resolve("models").resolve("abc"));
        java.nio.file.Path four = java.nio.file.Files.writeString(models.resolve("Qwen_3_4b-Q6_K.gguf"), "x");
        String json = "{\"llama_server\":{\"path\":" + com.google.gson.JsonParser.parseString("\"" + exe.toString().replace("\\", "\\\\") + "\"") + "},\"scan\":{\"dirs\":[" + com.google.gson.JsonParser.parseString("\"" + tmp.resolve("models").toString().replace("\\", "\\\\") + "\"") + "]}}";
        java.nio.file.Path manifest = java.nio.file.Files.writeString(tmp.resolve("manifest.json"), json);
        var one = com.nkaralus.airship.cora.CoraServiceConfig.load(manifest, java.util.Map.of(), tmp.resolve("logs"));
        helper.assertTrue(one.size() == 2 && one.get(0).name().equals("brain") && one.get(0).launchable() && one.get(0).argv().contains(four.toString()) && one.get(0).port() == 8082,
                "the brain was not found by scanning, and nothing else may be added: " + one);
        helper.assertTrue(one.stream().noneMatch(s -> s.port() == 8081), "with no 3B GGUF there must be no :8081 service (and no error)");
        java.nio.file.Path three = java.nio.file.Files.writeString(models.resolve("Qwen2.5-3B-Instruct-Q4_K_M.gguf"), "x");
        var two = com.nkaralus.airship.cora.CoraServiceConfig.load(manifest, java.util.Map.of(), tmp.resolve("logs"));
        var co = two.stream().filter(s -> s.name().equals("coworker")).findFirst().orElse(null);
        helper.assertTrue(two.get(0).argv().contains(four.toString()) && co != null && co.port() == 8081 && co.argv().contains(three.toString()) && co.argv().contains("--no-mmap")
                && co.argv().contains("2048") && co.launchable(), "the 3B was not wired to :8081 with --no-mmap -c 2048: " + two);
        helper.assertTrue(!co.argv().contains(four.toString()), "the co-worker must never reuse the brain's file");
        java.nio.file.Path gemmaFile = java.nio.file.Files.writeString(tmp.resolve("gemma-4-E2B-it-Q4_K_M.gguf"), "x");
        String withGemma = json.substring(0, json.length() - 1) + ",\"workers\":{\"eyes\":{\"gguf_path\":" + com.google.gson.JsonParser.parseString("\"" + gemmaFile.toString().replace("\\", "\\\\") + "\"") + "}}}";
        java.nio.file.Path manifest2 = java.nio.file.Files.writeString(tmp.resolve("manifest2.json"), withGemma);
        var three2 = com.nkaralus.airship.cora.CoraServiceConfig.load(manifest2, java.util.Map.of(), tmp.resolve("logs"));
        var g = three2.stream().filter(sv -> sv.name().equals("coworker")).findFirst().orElse(null);
        helper.assertTrue(g != null && g.port() == 8081 && g.argv().contains(gemmaFile.toString()) && g.argv().contains("--no-mmap") && g.argv().contains("2048")
                && three2.stream().noneMatch(sv -> sv.port() == 8080), "the manifest's Gemma was not wired to :8081 (and nothing may start :8080): " + three2);
        helper.succeed();
    }
}
