package com.nkaralus.airship.item;

import com.nkaralus.airship.block.HelmBlock;
import com.nkaralus.airship.registry.ModBlocks;
import com.nkaralus.airship.ship.Blueprint;
import com.nkaralus.airship.ship.ShipAssemblyCore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.List;

/** Deploys one of the three real ship plans (Fighter, Corvette, Frigate) ahead of the player, bow pointing the way the player faces. */
public class ShipKitItem extends Item {
    public enum ShipClass {
        FIGHTER("fighter"),
        CORVETTE("corvette"),
        FRIGATE("frigate");

        private final String blueprintName;

        ShipClass(String blueprintName) {
            this.blueprintName = blueprintName;
        }

        public Blueprint blueprint() {
            return Blueprint.load(blueprintName);
        }

        /** Blocks in the plan, helm included. */
        public int blockCount() {
            return blueprint().blocks().size() + 1;
        }
    }

    private final ShipClass shipClass;

    public ShipKitItem(ShipClass shipClass, Properties properties) {
        super(properties);
        this.shipClass = shipClass;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide) {
            Direction heading = player.getDirection();
            Blueprint plan = shipClass.blueprint();
            int sternReach = plan.blocks().stream().mapToInt(b -> turn(b.x(), b.z(), quarterTurns(heading))[1] * heading.getStepZ()
                    + turn(b.x(), b.z(), quarterTurns(heading))[0] * heading.getStepX()).min().orElse(0);
            // the plan's rearmost block lands 3 blocks in front of the player; its lowest layer rests on the player's feet level
            int ahead = 3 - sternReach;
            BlockPos helm = new BlockPos(player.getBlockX() + heading.getStepX() * ahead, player.getBlockY() - plan.minY(), player.getBlockZ() + heading.getStepZ() * ahead);
            if (deploy(level, shipClass, helm, heading)) {
                if (!player.getAbilities().instabuild) {
                    stack.shrink(1);
                }
                player.displayClientMessage(Component.translatable("message.airship.kit_deployed", shipClass.name()), true);
            } else {
                player.displayClientMessage(Component.translatable("message.airship.no_room"), true);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    /** Clockwise quarter turns that carry north to the given heading. */
    public static int quarterTurns(Direction heading) {
        return (heading.get2DDataValue() + 2) % 4;
    }

    /** Turns a plan offset (x, z) clockwise by k quarter turns: (x, z) -> (-z, x). */
    public static int[] turn(int x, int z, int k) {
        int rx = x;
        int rz = z;
        for (int t = 0; t < k; t++) {
            int tmp = rx;
            rx = -rz;
            rz = tmp;
        }
        return new int[]{rx, rz};
    }

    /**
     * Builds the plan around a helm position, turned so its bow (north in the plan) points along {@code heading}. Refuses (returns false, placing nothing)
     * when any cell is occupied by a block that cannot be replaced.
     */
    public static boolean deploy(Level level, ShipClass shipClass, BlockPos helm, Direction heading) {
        Blueprint plan = shipClass.blueprint();
        int k = quarterTurns(heading);
        Rotation rotation = Rotation.values()[k];
        List<Blueprint.Entry> blocks = plan.blocks();
        for (Blueprint.Entry entry : blocks) {
            int[] r = turn(entry.x(), entry.z(), k);
            BlockState existing = level.getBlockState(helm.offset(r[0], entry.y(), r[1]));
            if (!existing.isAir() && !existing.canBeReplaced()) {
                return false;
            }
        }
        // placed quietly (no shape updates), so a lantern or torch set before its support does not pop off; the last pass settles the shapes
        for (Blueprint.Entry entry : blocks) {
            int[] r = turn(entry.x(), entry.z(), k);
            level.setBlock(helm.offset(r[0], entry.y(), r[1]), entry.state().rotate(rotation), ShipAssemblyCore.QUIET_FLAGS);
        }
        level.setBlock(helm, ModBlocks.HELM.get().defaultBlockState().setValue(HelmBlock.FACING, heading), Block.UPDATE_CLIENTS);
        for (Blueprint.Entry entry : blocks) {                // settle fence / bars / chain connections now that every neighbour exists
            int[] r = turn(entry.x(), entry.z(), k);
            BlockPos pos = helm.offset(r[0], entry.y(), r[1]);
            BlockState state = level.getBlockState(pos);
            BlockState updated = Block.updateFromNeighbourShapes(state, level, pos);
            if (updated != state && !updated.isAir()) {      // connect shapes only: a Bedrock-legal lantern on a slab must not vanish
                level.setBlock(pos, updated, Block.UPDATE_CLIENTS);
            }
        }
        return true;
    }

    @Nullable
    public ShipClass shipClass() {
        return shipClass;
    }
}
