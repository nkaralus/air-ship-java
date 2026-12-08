package com.nkaralus.airship.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * Pop-up Top-Down Area Navigator Map (`128x128` to `256x256` radar) with click-to-set
 * Navigation Waypoint and Autopilot button.
 */
public class AreaNavigatorScreen extends Screen {
    private BlockPos waypoint = null;

    public AreaNavigatorScreen() {
        super(Component.literal("Area Navigator Map"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int cy = this.height / 2 + 76;
        addRenderableWidget(Button.builder(Component.literal("Autopilot Here"), b -> onClose())
                .bounds(cx - 105, cy, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(cx + 5, cy, 100, 20).build());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int mapLeft = this.width / 2 - 64;
        int mapTop = this.height / 2 - 64;
        if (mouseX >= mapLeft && mouseX <= mapLeft + 128 && mouseY >= mapTop && mouseY <= mapTop + 128) {
            int dx = (int) (mouseX - (this.width / 2.0));
            int dz = (int) (mouseY - (this.height / 2.0));
            this.waypoint = new BlockPos(dx * 2, 100, dz * 2);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        super.render(gfx, mouseX, mouseY, partialTick);
        int mapLeft = this.width / 2 - 64;
        int mapTop = this.height / 2 - 64;
        gfx.fill(mapLeft, mapTop, mapLeft + 128, mapTop + 128, 0xCC0D1B2A);
        gfx.drawCenteredString(this.font, this.title, this.width / 2, mapTop - 14, 0x5CE1E6);
        if (waypoint != null) {
            gfx.drawCenteredString(this.font, "Waypoint: " + waypoint.toShortString(),
                    this.width / 2, mapTop + 132, 0xFFD166);
        }
    }
}
