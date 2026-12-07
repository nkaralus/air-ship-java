package com.nkaralus.airship.gametest;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraBotEntity;
import com.nkaralus.airship.cora.CoraStateMachine;
import com.nkaralus.airship.cora.ForgeHoloEmitterBlock;
import com.nkaralus.airship.ship.AirshipVoxelDAG;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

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
}
