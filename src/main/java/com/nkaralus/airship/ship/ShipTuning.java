package com.nkaralus.airship.ship;

/**
 * Flight tuning in one place. Speeds are the intended TERMINAL speeds in metres per second (a block is a metre, a tick is 1/20 s).
 *
 * Each tick the ship's horizontal velocity is {@code v = v * DRAG + thrust}, so the terminal speed is {@code thrust / (1 - DRAG)}.
 * {@link #thrust} is derived from the class top speed so the two can never drift apart, and the ship reaches ~71% of top speed after 1 s and ~92% after 2 s.
 * The class comes from the hull's block count, exactly as in the Bedrock add-on (Fighter up to 1,499 blocks, Corvette up to 3,499, Frigate up to 4,500).
 */
public final class ShipTuning {
    /** Hard limit of a hull scan (the Bedrock add-on's flight.max_blocks). */
    public static final int MAX_HULL_BLOCKS = 4500;
    /** Horizontal and forward velocity kept per tick (time constant ~16 ticks: responsive, with momentum that fades fast so turns feel crisp). */
    public static final double DRAG = 0.94;
    /** Ticks between salvos from one side (1.5 s). */
    public static final int CANNON_COOLDOWN_TICKS = 30;
    /** Fraction of the gap to the wanted climb rate closed each tick: ~5 ticks to full climb, and a release stops the ship at once (level hold). */
    public static final double VERTICAL_RESPONSE = 0.35;
    /** A ship stops climbing or sinking this fast when the controls are released, and holds that exact height afterwards. */
    public static final double VERTICAL_SETTLE = 0.005;

    public enum Tier {
        FIGHTER("Fighter", 1499, 22.0, 4.5f, 0.20, 2),
        CORVETTE("Corvette", 3499, 18.0, 3.5f, 0.15, 2),
        FRIGATE("Frigate", ShipTuning.MAX_HULL_BLOCKS, 14.0, 2.5f, 0.10, 4);

        private final String label;
        private final int maxBlocks;
        private final double topSpeedMetersPerSecond;
        private final float turnDegreesPerTick;
        private final double climbBlocksPerTick;
        private final int thrustersForFullPower;

        Tier(String label, int maxBlocks, double topSpeedMetersPerSecond, float turnDegreesPerTick, double climbBlocksPerTick, int thrustersForFullPower) {
            this.label = label;
            this.maxBlocks = maxBlocks;
            this.topSpeedMetersPerSecond = topSpeedMetersPerSecond;
            this.turnDegreesPerTick = turnDegreesPerTick;
            this.climbBlocksPerTick = climbBlocksPerTick;
            this.thrustersForFullPower = thrustersForFullPower;
        }

        public String label() {
            return label;
        }

        public int maxBlocks() {
            return maxBlocks;
        }

        public double topSpeedMetersPerSecond() {
            return topSpeedMetersPerSecond;
        }

        public double topSpeedBlocksPerTick() {
            return topSpeedMetersPerSecond / 20.0;
        }

        /** Yaw change per tick at full steering input: small ships turn faster. */
        public float turnDegreesPerTick() {
            return turnDegreesPerTick;
        }

        /** Climb / descent rate at full Jump / Sneak, in blocks per tick. */
        public double climbBlocksPerTick() {
            return climbBlocksPerTick;
        }
    }

    private ShipTuning() {}

    /** The first class whose maximum the hull fits; anything bigger is the Frigate (the scan never allows more than {@link #MAX_HULL_BLOCKS}). */
    public static Tier tierForBlockCount(int blocks) {
        for (Tier tier : Tier.values()) {
            if (blocks <= tier.maxBlocks) {
                return tier;
            }
        }
        return Tier.FRIGATE;
    }

    /** A hull with fewer thruster blocks (redstone / magma cores) than its class wants loses up to half its power; extra ones are never faster. */
    public static double thrusterFactor(Tier tier, int thrusters) {
        return Math.min(1.0, 0.5 + 0.5 * thrusters / tier.thrustersForFullPower);
    }

    /** Forward acceleration per tick at full input. */
    public static double thrust(Tier tier, int thrusters) {
        return tier.topSpeedBlocksPerTick() * (1.0 - DRAG) * thrusterFactor(tier, thrusters);
    }
}
