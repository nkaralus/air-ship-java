package com.nkaralus.airship.block;

import net.minecraft.world.level.block.Block;

/** A carrier clamp: like a Landing Slab it bounds the hull scan, so a ship resting on it never merges with the ship that carries the clamp. */
public class LandingClampBlock extends Block {
    public LandingClampBlock(Properties properties) {
        super(properties);
    }
}
