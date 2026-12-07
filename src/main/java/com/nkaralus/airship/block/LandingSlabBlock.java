package com.nkaralus.airship.block;

import net.minecraft.world.level.block.SlabBlock;

/** A non-stick landing pad: a ship takes a Landing Slab only from directly under its hull, and the hull scan never spreads out of one (ShipAssemblyCore). */
public class LandingSlabBlock extends SlabBlock {
    public LandingSlabBlock(Properties properties) {
        super(properties);
    }
}
