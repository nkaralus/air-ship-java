package com.nkaralus.airship.client;

import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.network.NavWaypointPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Pop-up Top-Down Area Navigator Map: a {@value #SIZE}x{@value #SIZE} radar centred on the ship (or on the player when not aboard), one pixel per
 * {@value #BLOCKS_PER_PIXEL} blocks, painted from the loaded terrain's map colours. Click to set a waypoint; "Autopilot Here" sends it to the server
 * ({@link NavWaypointPayload}), which turns the ship onto the heading and cruises the distance. Only the pilot's order is obeyed.
 */
public class AreaNavigatorScreen extends Screen {
    static final int SIZE = 160;
    static final int BLOCKS_PER_PIXEL = 2;
    private static final int CELL = 4;                       // terrain is sampled in 4x4 pixel cells, cheap enough to redraw each frame

    private BlockPos waypoint = null;
    private Button autopilot;
    private double centreX, centreZ;

    public AreaNavigatorScreen() {
        super(Component.translatable("screen.airship.navigator"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int cy = this.height / 2 + SIZE / 2 + 22;
        autopilot = addRenderableWidget(Button.builder(Component.translatable("screen.airship.autopilot_here"), b -> engage())
                .bounds(cx - 105, cy, 100, 20).build());
        autopilot.active = false;
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(cx + 5, cy, 100, 20).build());
    }

    private void engage() {
        if (waypoint != null) {
            PacketDistributor.sendToServer(new NavWaypointPayload(waypoint.getX(), waypoint.getZ()));
            onClose();
        }
    }

    private void updateCentre() {
        var player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        var anchor = player.getVehicle() instanceof AirshipEntity ship ? ship : player;
        centreX = anchor.getX();
        centreZ = anchor.getZ();
    }

    private int mapLeft() { return this.width / 2 - SIZE / 2; }

    private int mapTop() { return this.height / 2 - SIZE / 2; }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (mouseX >= mapLeft() && mouseX < mapLeft() + SIZE && mouseY >= mapTop() && mouseY < mapTop() + SIZE) {
            updateCentre();
            int wx = (int) Math.floor(centreX + (mouseX - this.width / 2.0) * BLOCKS_PER_PIXEL);
            int wz = (int) Math.floor(centreZ + (mouseY - this.height / 2.0) * BLOCKS_PER_PIXEL);
            this.waypoint = new BlockPos(wx, 0, wz);
            this.autopilot.active = true;
            return true;
        }
        return false;
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        super.render(gfx, mouseX, mouseY, partialTick);
        updateCentre();
        int left = mapLeft(), top = mapTop();
        gfx.fill(left - 2, top - 2, left + SIZE + 2, top + SIZE + 2, 0xFF182C3C);
        var level = Minecraft.getInstance().level;
        for (int px = 0; px < SIZE; px += CELL) {
            for (int pz = 0; pz < SIZE; pz += CELL) {
                int color = 0xFF0D1B2A;
                if (level != null) {
                    int wx = (int) Math.floor(centreX + (px - SIZE / 2.0) * BLOCKS_PER_PIXEL);
                    int wz = (int) Math.floor(centreZ + (pz - SIZE / 2.0) * BLOCKS_PER_PIXEL);
                    if (level.hasChunkAt(new BlockPos(wx, 0, wz))) {
                        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz) - 1;
                        BlockState st = level.getBlockState(new BlockPos(wx, y, wz));
                        MapColor mc = st.getMapColor(level, new BlockPos(wx, y, wz));
                        color = mc == MapColor.NONE ? 0xFF1B3550 : (0xFF000000 | mc.col);
                    }
                }
                gfx.fill(left + px, top + pz, left + px + CELL, top + pz + CELL, color);
            }
        }
        // range rings and crosshair
        int mid = SIZE / 2;
        gfx.fill(left + mid, top, left + mid + 1, top + SIZE, 0x555CE1E6);
        gfx.fill(left, top + mid, left + SIZE, top + mid + 1, 0x555CE1E6);
        // the ship / player marker
        gfx.fill(left + mid - 2, top + mid - 2, left + mid + 2, top + mid + 2, 0xFFFFFFFF);
        var player = Minecraft.getInstance().player;
        if (player != null && player.getVehicle() instanceof AirshipEntity ship) {
            double yaw = Math.toRadians(ship.getYRot());              // forward = (sin yaw, -cos yaw)
            int hx = (int) Math.round(Math.sin(yaw) * 9), hz = (int) Math.round(-Math.cos(yaw) * 9);
            gfx.fill(left + mid + hx - 1, top + mid + hz - 1, left + mid + hx + 1, top + mid + hz + 1, 0xFF5CE1E6);
        }
        if (waypoint != null) {
            int wpx = (int) Math.round((waypoint.getX() - centreX) / BLOCKS_PER_PIXEL) + mid;
            int wpz = (int) Math.round((waypoint.getZ() - centreZ) / BLOCKS_PER_PIXEL) + mid;
            if (wpx >= 0 && wpx < SIZE && wpz >= 0 && wpz < SIZE) {
                gfx.fill(left + wpx - 2, top + wpz - 2, left + wpx + 3, top + wpz + 3, 0xFFFFD166);
            }
            double dist = Math.hypot(waypoint.getX() - centreX, waypoint.getZ() - centreZ);
            gfx.drawCenteredString(this.font, Component.translatable("screen.airship.waypoint", waypoint.getX(), waypoint.getZ(), (int) dist),
                    this.width / 2, top + SIZE + 6, 0xFFD166);
        } else {
            gfx.drawCenteredString(this.font, Component.translatable("screen.airship.click_waypoint"), this.width / 2, top + SIZE + 6, 0xA0B8C8);
        }
        gfx.drawCenteredString(this.font, this.title, this.width / 2, top - 14, 0x5CE1E6);
    }
}
