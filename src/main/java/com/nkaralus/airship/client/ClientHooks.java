package com.nkaralus.airship.client;

import net.minecraft.client.Minecraft;

/** Entry points common code (items, blocks) may call on the logical client without touching client-only classes itself. */
public final class ClientHooks {
    private ClientHooks() {}

    /** Opens the Airship Helm menu (Exit Helm, Level Altitude Hold, Cruise, Dock, broadsides). Client only. */
    public static void openNavigatorScreen() {
        Minecraft.getInstance().setScreen(new AreaNavigatorScreen());
    }

    public static void openHelmScreen() {
        Minecraft.getInstance().setScreen(new AirshipHelmScreen());
    }
}
