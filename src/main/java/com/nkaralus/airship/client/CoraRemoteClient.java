package com.nkaralus.airship.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraRemoteBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.Entity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * The client half of {@code POST /cora/screenshot}: makes Cora's own body the camera for a few frames (HUD hidden), saves the rendered frame to
 * {@code run/cora_captures/<label>.png} exactly like F2 does (after a frame is drawn), then gives the camera and the HUD back.
 */
public final class CoraRemoteClient {
    private CoraRemoteClient() {}

    private static final class Pending {
        final CompletableFuture<Path> result = new CompletableFuture<>();
        final String label;
        final Path dir;
        int framesLeft;
        Entity previousCamera;
        boolean previousHideGui;

        Pending(String label, Path dir, int frames) {
            this.label = label;
            this.dir = dir;
            this.framesLeft = frames;
        }
    }

    private static Pending pending;

    public static CompletableFuture<Path> capture(int entityId, String label, Path dir, int settleFrames) {
        Minecraft mc = Minecraft.getInstance();
        Pending p = new Pending(label, dir, settleFrames);
        mc.execute(() -> {
            Entity camera = mc.level == null ? null : mc.level.getEntity(entityId);
            if (camera == null) {
                p.result.completeExceptionally(new IllegalStateException("Cora's body is not in the client's world yet"));
                return;
            }
            if (pending != null) {
                p.result.completeExceptionally(new IllegalStateException("another screenshot is in progress"));
                return;
            }
            p.previousCamera = mc.getCameraEntity();
            p.previousHideGui = mc.options.hideGui;
            mc.setCameraEntity(camera);
            mc.options.hideGui = true;
            pending = p;
        });
        return p.result;
    }

    @EventBusSubscriber(modid = AirshipMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class Setup {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            CoraRemoteBridge.setScreenshotHandler(CoraRemoteClient::capture);
        }
    }

    @EventBusSubscriber(modid = AirshipMod.MOD_ID, value = Dist.CLIENT)
    public static final class Frames {
        @SubscribeEvent
        public static void onFrame(RenderFrameEvent.Post event) {
            Pending p = pending;
            if (p == null || --p.framesLeft > 0) {
                return;
            }
            pending = null;
            Minecraft mc = Minecraft.getInstance();
            try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                Files.createDirectories(p.dir);
                Path out = p.dir.resolve(p.label + ".png");
                image.writeToFile(out);
                p.result.complete(out.toAbsolutePath());
            } catch (IOException | RuntimeException e) {
                p.result.completeExceptionally(e);
            } finally {
                mc.setCameraEntity(p.previousCamera);
                mc.options.hideGui = p.previousHideGui;
            }
        }
    }
}
