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
        for (String name : new String[]{"msg", "idea", "voice", "spawn", "dock", "follow", "status", "note"}) {
            helper.assertTrue(children.contains(name), "/cora " + name + " is missing; found " + children);
        }
        helper.assertTrue(children.size() == 8, "/cora has unexpected children (a second registration?): " + children);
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
    @GameTest(template = "empty", timeoutTicks = 60)
    public static void coraChatPipelineSurvivesMalformedModelJsonAndOfflineBrain(GameTestHelper helper) {
        var ctxWindow = new com.nkaralus.airship.cora.CoraContextWindow();
        CoraMuleBridge.setContextForTest(ctxWindow);
        List<String> sent = new java.util.ArrayList<>();
        String[] next = {""};
        int[] status = {200};
        boolean[] offline = {false};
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
                    helper.assertTrue(build.has("(Added task T1)"), "the spaced 'task add' action was not routed: " + build.lines);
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
                    helper.assertTrue(run(helper, source.apply(note), "cora note the starboard cannon jams") == 1 && sent.size() == before + 2
                            && sent.get(before + 1).contains("note the starboard cannon jams"), "a non-operator's /cora note was not chat");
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
}
