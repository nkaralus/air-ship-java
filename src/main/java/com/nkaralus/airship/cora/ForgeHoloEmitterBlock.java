package com.nkaralus.airship.cora;

import net.minecraft.core.BlockPos;

/** Docked hologram emitter disc for airship bridges and Forge workshops. */
public final class ForgeHoloEmitterBlock {
    private final BlockPos pos;
    private boolean active = false;

    public ForgeHoloEmitterBlock(BlockPos pos) { this.pos = pos; }

    public CoraHologramEntity dock(CoraBotEntity bot) {
        this.active = true;
        bot.getState().onEvent("cora_dock");
        return new CoraHologramEntity(pos, bot.getState());
    }

    public void undock(CoraBotEntity bot) {
        this.active = false;
        bot.getState().onEvent("cora_follow");
    }

    public boolean isActive() { return active; }
    public BlockPos getPos() { return pos; }
}
