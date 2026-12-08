package com.nkaralus.airship.client;

import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.network.ShipCommandPayload;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

import javax.annotation.Nullable;

/**
 * The Airship Helm menu. Opened by right-clicking the Helm (standing on the deck or seated at the wheel), by R, or with the Ship Telegraph / G.
 * The four helm orders come first: Exit Helm, Level Altitude Hold (ON / OFF), Cruise Throttle (ON / OFF) and the 90 degree cardinal Dock. Every
 * button only sends an order; the server checks the seat. The ship keeps flying while the menu is open, and the labels follow the ship's state.
 */
public class AirshipHelmScreen extends Screen {
    private static final int BUTTON_W = 150;
    private static final int BUTTON_H = 20;

    /** Boarding by right-click arrives from the server a couple of ticks after this menu opens; wait this long before deciding nobody is aboard. */
    private static final int BOARDING_GRACE_TICKS = 20;

    private Button levelHold;
    private Button cruise;
    private boolean wasAboard;
    private int ticksOpen;

    public AirshipHelmScreen() {
        super(Component.translatable("screen.airship.helm"));
    }

    private void order(ShipCommand command) {
        PacketDistributor.sendToServer(new ShipCommandPayload(command));
    }

    private Button button(Component label, int x, int y, Runnable action) {
        return addRenderableWidget(Button.builder(label, b -> action.run()).bounds(x, y, BUTTON_W, BUTTON_H).build());
    }

    private Button button(String key, int x, int y, Runnable action) {
        return button(Component.translatable(key), x, y, action);
    }

    @Nullable
    private static AirshipEntity ship() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getVehicle() instanceof AirshipEntity ship ? ship : null;
    }

    @Override
    protected void init() {
        int left = this.width / 2 - BUTTON_W - 5;
        int right = this.width / 2 + 5;
        int top = this.height / 2 - 70;
        int row = 24;
        // the four helm orders
        button("screen.airship.exit_helm", left, top, () -> {
            order(ShipCommand.LEAVE_HELM);
            onClose();
        });
        button("screen.airship.dock", right, top, () -> {
            order(ShipCommand.DOCK);
            onClose();
        });
        levelHold = button(levelHoldLabel(), left, top + row, () -> order(ShipCommand.TOGGLE_LEVEL_HOLD));
        cruise = button(cruiseLabel(), right, top + row, () -> order(ShipCommand.TOGGLE_CRUISE));
        // broadsides and the rest
        button("screen.airship.fire_port", left, top + 2 * row, () -> order(ShipCommand.FIRE_PORT));
        button("screen.airship.fire_starboard", right, top + 2 * row, () -> order(ShipCommand.FIRE_STARBOARD));
        button("screen.airship.fire_all", left, top + 3 * row, () -> order(ShipCommand.FIRE_ALL));
        button("screen.airship.camera", right, top + 3 * row, ClientInput::toggleChaseCamera);
        button("screen.airship.navigator", left, top + 4 * row + 6, () -> ClientHooks.openNavigatorScreen());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(right, top + 4 * row + 6, BUTTON_W, BUTTON_H).build());
    }

    private static Component state(String key, boolean on) {
        return Component.translatable(key, Component.translatable(on ? "options.on" : "options.off"));
    }

    private Component levelHoldLabel() {
        AirshipEntity ship = ship();
        return state("screen.airship.level_hold_state", ship == null || ship.isLevelHold());
    }

    private Component cruiseLabel() {
        AirshipEntity ship = ship();
        return state("screen.airship.cruise_state", ship != null && ship.isCruising());
    }

    @Override
    public void tick() {
        super.tick();
        Minecraft mc = Minecraft.getInstance();
        ticksOpen++;
        boolean aboard = mc.player != null && mc.player.getVehicle() instanceof AirshipEntity;
        if (aboard) {
            wasAboard = true;
        } else if (wasAboard || ticksOpen > BOARDING_GRACE_TICKS) {
            onClose();                                 // left the ship (exited, docked, or it is gone): nothing left to command
            return;
        }
        if (levelHold != null) {
            levelHold.setMessage(levelHoldLabel());
        }
        if (cruise != null) {
            cruise.setMessage(cruiseLabel());
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 95, 0xFFFFFF);
        AirshipEntity ship = ship();
        if (ship != null) {
            String status = ship.getTier().label() + " | " + ship.getBlockCount() + " blocks";
            graphics.drawCenteredString(this.font, status, this.width / 2, this.height / 2 - 83, 0xAAAAAA);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;                                  // the ship keeps flying while the menu is open
    }
}
