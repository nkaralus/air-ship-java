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

/** The Ship Telegraph / Flight Controls screen: every order the keys give, as buttons (fire port / starboard / all, cruise, level hold, dock...). */
public class FlightControlsScreen extends Screen {
    private static final int BUTTON_W = 150;
    private static final int BUTTON_H = 20;

    public FlightControlsScreen() {
        super(Component.translatable("screen.airship.flight_controls"));
    }

    private void order(ShipCommand command) {
        PacketDistributor.sendToServer(new ShipCommandPayload(command));
    }

    private Button button(String key, int x, int y, Runnable action) {
        return addRenderableWidget(Button.builder(Component.translatable(key), b -> action.run()).bounds(x, y, BUTTON_W, BUTTON_H).build());
    }

    @Override
    protected void init() {
        int left = this.width / 2 - BUTTON_W - 5;
        int right = this.width / 2 + 5;
        int top = this.height / 2 - 70;
        int row = 24;
        button("screen.airship.fire_port", left, top, () -> order(ShipCommand.FIRE_PORT));
        button("screen.airship.fire_starboard", right, top, () -> order(ShipCommand.FIRE_STARBOARD));
        button("screen.airship.fire_all", left, top + row, () -> order(ShipCommand.FIRE_ALL));
        button("screen.airship.cruise", right, top + row, () -> order(ShipCommand.TOGGLE_CRUISE));
        button("screen.airship.climb", left, top + 2 * row, () -> order(ShipCommand.ASCEND));
        button("screen.airship.descend", right, top + 2 * row, () -> order(ShipCommand.DESCEND));
        button("screen.airship.level_hold", left, top + 3 * row, () -> order(ShipCommand.LEVEL_HOLD));
        button("screen.airship.camera", right, top + 3 * row, ClientInput::toggleChaseCamera);
        button("screen.airship.dock", left, top + 4 * row, () -> {
            order(ShipCommand.DOCK);
            onClose();
        });
        button("screen.airship.leave", right, top + 4 * row, () -> {
            order(ShipCommand.LEAVE_HELM);
            onClose();
        });
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(this.width / 2 - 60, top + 5 * row + 6, 120, BUTTON_H).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 95, 0xFFFFFF);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getVehicle() instanceof AirshipEntity ship) {
            String status = ship.getTier().label() + " | " + ship.getBlockCount() + " blocks" + (ship.isCruising() ? " | CRUISE" : "");
            graphics.drawCenteredString(this.font, status, this.width / 2, this.height / 2 - 83, 0xAAAAAA);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;                                  // the ship keeps flying while the controls are open
    }
}
