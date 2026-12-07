package com.nkaralus.airship.ship;

/**
 * Flight tuning in one place. Speeds are the intended TERMINAL speeds in metres per second (a block is a metre, a tick is 1/20 s).
 *
 * Each tick the ship's horizontal velocity is {@code v = v * DRAG + thrust}, so the terminal speed is {@code thrust / (1 - DRAG)}.
 * {@link #thrust} is derived from the class top speed so the two can never drift apart, and the ship reaches ~71% of top speed after 1 s and ~92% after 2 s.
 */
public final class ShipTuning {
    /** Horizontal and forward velocity kept per tick (time constant ~16 ticks: responsive, with momentum that fades fast so turns feel crisp). */
    public static final double DRAG = 0.94;
    /** Yaw change per tick at full steering input (70 degrees per second). */
    public static final float TURN_DEGREES_PER_TICK = 3.5f;
    /** Ticks between salvos (1.5 s). */
    public static final int CANNON_COOLDOWN_TICKS = 30;

    public enum Tier {
        FIGHTER("Fighter", 22.0, 1, 0),
        CORVETTE("Corvette", 18.0, 3, 9),
        FRIGATE("Frigate", 14.0, 3, 15);

        private final String label;
        private final double topSpeedMetersPerSecond;
        private final int thrustersForFullPower;
        private final int minHullLength;

        Tier(String label, double topSpeedMetersPerSecond, int thrustersForFullPower, int minHullLength) {
            this.label = label;
            this.topSpeedMetersPerSecond = topSpeedMetersPerSecond;
            this.thrustersForFullPower = thrustersForFullPower;
            this.minHullLength = minHullLength;
        }

        public String label() {
            return label;
        }

        public double topSpeedMetersPerSecond() {
            return topSpeedMetersPerSecond;
        }

        public double topSpeedBlocksPerTick() {
            return topSpeedMetersPerSecond / 20.0;
        }
    }

    private ShipTuning() {}

    /** Bigger hulls are slower: the class follows the bow-to-stern length of the captured hull (kits: Fighter 7, Corvette 11, Frigate 17 blocks). */
    public static Tier tierForHullLength(int hullLength) {
        Tier result = Tier.FIGHTER;
        for (Tier tier : Tier.values()) {
            if (hullLength >= tier.minHullLength) {
                result = tier;
            }
        }
        return result;
    }

    /** A hull with fewer steam thrusters than its class wants loses up to half its power; a missing thruster is never faster. */
    public static double thrusterFactor(Tier tier, int thrusters) {
        return Math.min(1.0, 0.5 + 0.5 * thrusters / tier.thrustersForFullPower);
    }

    /** Forward acceleration per tick at full input. */
    public static double thrust(Tier tier, int thrusters) {
        return tier.topSpeedBlocksPerTick() * (1.0 - DRAG) * thrusterFactor(tier, thrusters);
    }
}
