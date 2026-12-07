package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraBotEntity;
import com.nkaralus.airship.cora.CoraMuleBridge;
import com.nkaralus.airship.cora.CoraStateMachine;
import com.nkaralus.airship.cora.ForgeHoloEmitterBlock;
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

        CoraBotEntity bot = new CoraBotEntity(new Vec3(0, 80, 0));
        ForgeHoloEmitterBlock emitter = new ForgeHoloEmitterBlock(new BlockPos(0, 80, 0));
        var holo = emitter.dock(bot);
        helper.assertTrue(holo.getState().getForm() == CoraStateMachine.Form.HOLOGRAM, "Expected HOLOGRAM form");
        emitter.undock(bot);
        helper.assertTrue(bot.getState().getForm() == CoraStateMachine.Form.DRONE, "Expected DRONE form");
        helper.succeed();
    }

    /** One /cora tree on the live server: every subcommand present, chat open to every player, status / note for operators only. */
    @GameTest(template = "empty")
    public static void coraCommandTreeIsRegisteredOnceWithEverySubcommand(GameTestHelper helper) {
        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        var cora = dispatcher.getRoot().getChild("cora");
        helper.assertTrue(cora != null, "/cora is not registered");
        Set<String> children = cora.getChildren().stream().map(n -> n.getName()).collect(Collectors.toSet());
        for (String name : new String[]{"msg", "idea", "voice", "dock", "follow", "status", "note"}) {
            helper.assertTrue(children.contains(name), "/cora " + name + " is missing; found " + children);
        }
        helper.assertTrue(children.size() == 7, "/cora has unexpected children (a second registration?): " + children);
        var player = helper.makeMockPlayer(GameType.SURVIVAL).createCommandSourceStack().withPermission(0);
        helper.assertTrue(cora.canUse(player), "a normal player cannot use /cora");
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
        helper.assertTrue(CoraMuleBridge.companion().getState().getMood() == CoraStateMachine.Mood.PROUD, "the slot mood was not applied to Cora");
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
}
