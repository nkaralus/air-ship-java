package com.nkaralus.airship.ship;

/** Everything a pilot can order from the keys or the Ship Telegraph screen. The ordinal travels in the network payload. */
public enum ShipCommand {
    ASCEND, DESCEND, LEVEL_HOLD, FIRE_PORT, FIRE_STARBOARD, FIRE_ALL, TOGGLE_CRUISE, DOCK, LEAVE_HELM,
    FORWARD, REVERSE, TURN_LEFT, TURN_RIGHT, TOGGLE_LEVEL_HOLD;

    public static ShipCommand byOrdinal(int ordinal) {
        ShipCommand[] all = values();
        return ordinal >= 0 && ordinal < all.length ? all[ordinal] : LEVEL_HOLD;
    }
}
