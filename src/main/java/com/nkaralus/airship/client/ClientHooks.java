package com.nkaralus.airship.client;

import net.minecraft.client.Minecraft;

/** Entry points common code (items, blocks) may call on the logical client without touching client-only classes itself. */
public final class ClientHooks {
    private ClientHooks() {}

    public static void openFlightControls() {
        Minecraft.getInstance().setScreen(new FlightControlsScreen());
    }
}
