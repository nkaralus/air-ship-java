package com.nkaralus.airship.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.network.ShipCommandPayload;
import com.nkaralus.airship.ship.ShipCommand;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculateDetachedCameraDistanceEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * The pilot's controls on the client. W/S thrust and A/D steer, Jump climbs, Ctrl descends, Left Shift leaves the Helm (vanilla sneak-to-dismount),
 * R opens the Helm menu, X exits the Helm, Y / Left-Click fire all broadsides, Z port, U starboard, C cruise mode, H dock, G the Helm menu too,
 * B the 1st / 3rd person chase camera.
 *
 * W/A/S/D are read straight from the key mappings and sent as orders EVERY tick. Vanilla's LocalPlayer only copies them into zza / xxa while the
 * player is the camera entity, and the chase camera makes the ship the camera entity, so a real client's zza / xxa stay 0 (a mock player's never do).
 * Cora Push-to-Talk is held while EITHER V or the mouse side button (Button 4) is down; both are rebindable in Controls -> Key Binds.
 * The client only sends orders; the server checks the seat and the cooldowns.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID, value = Dist.CLIENT)
public final class ClientInput {
    private static final String CATEGORY = "key.categories.airship";
    public static final KeyMapping FIRE_CANNONS = new KeyMapping("key.airship.fire_cannons", InputConstants.KEY_Y, CATEGORY);
    public static final KeyMapping FIRE_PORT = new KeyMapping("key.airship.fire_port", InputConstants.KEY_Z, CATEGORY);
    public static final KeyMapping FIRE_STARBOARD = new KeyMapping("key.airship.fire_starboard", InputConstants.KEY_U, CATEGORY);
    /** R opens the Airship Helm menu; X leaves the Helm (both rebindable). */
    public static final KeyMapping HELM_MENU = new KeyMapping("key.airship.helm_menu", InputConstants.KEY_R, CATEGORY);
    public static final KeyMapping EXIT_HELM = new KeyMapping("key.airship.exit_helm", InputConstants.KEY_X, CATEGORY);
    public static final KeyMapping CRUISE = new KeyMapping("key.airship.cruise", InputConstants.KEY_C, CATEGORY);
    /** Dock moved from V to H so V is free for Cora Push-to-Talk (two bindings on one key would both fire). */
    public static final KeyMapping DOCK = new KeyMapping("key.airship.dock", InputConstants.KEY_H, CATEGORY);
    public static final KeyMapping CONTROLS = new KeyMapping("key.airship.controls", InputConstants.KEY_G, CATEGORY);
    public static final KeyMapping CAMERA = new KeyMapping("key.airship.camera", InputConstants.KEY_B, CATEGORY);
    public static final KeyMapping DESCEND = new KeyMapping("key.airship.descend", InputConstants.KEY_LCONTROL, CATEGORY);
    public static final KeyMapping CORA_PTT = new KeyMapping("key.airship.cora_ptt", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, CATEGORY);
    /** Mouse side button by default; rebind to MB3, MB4 or MB5 in Controls -> Key Binds. */
    public static final KeyMapping CORA_PTT_MOUSE = new KeyMapping("key.airship.cora_ptt_mouse", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_4, CATEGORY);
    public static final List<KeyMapping> KEYS = List.of(FIRE_CANNONS, FIRE_PORT, FIRE_STARBOARD, CRUISE, DOCK, CONTROLS, CAMERA, DESCEND, CORA_PTT, CORA_PTT_MOUSE, HELM_MENU, EXIT_HELM);

    /** Chase camera: 8 blocks behind the stern, 3.5 blocks up (see AirshipEntity#getEyeHeight and the distance event below). */
    private static boolean chase = true;
    private static boolean wasAboard;

    private ClientInput() {}

    private static AirshipEntity ship() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getVehicle() instanceof AirshipEntity ship ? ship : null;
    }

    private static void send(ShipCommand command) {
        PacketDistributor.sendToServer(new ShipCommandPayload(command));
    }

    public static void toggleChaseCamera() {
        Minecraft mc = Minecraft.getInstance();
        boolean first = mc.options.getCameraType() == CameraType.FIRST_PERSON;
        mc.options.setCameraType(first ? CameraType.THIRD_PERSON_BACK : CameraType.FIRST_PERSON);
        chase = first;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        CoraVoiceInput.tick(mc, CORA_PTT.isDown(), CORA_PTT_MOUSE.isDown());   // aboard or not: either binding held = talking
        AirshipEntity ship = ship();
        if (ship == null) {
            if (wasAboard) {
                wasAboard = false;
                mc.setCameraEntity(mc.player);
            }
            while (FIRE_CANNONS.consumeClick() || FIRE_PORT.consumeClick() || FIRE_STARBOARD.consumeClick() || CRUISE.consumeClick()
                    || DOCK.consumeClick() || CONTROLS.consumeClick() || CAMERA.consumeClick() || HELM_MENU.consumeClick() || EXIT_HELM.consumeClick()) {
                // not aboard: swallow the clicks
            }
            return;
        }
        if (!wasAboard) {
            wasAboard = true;
            chase = true;
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);          // the chase camera starts as you board
        }
        boolean third = mc.options.getCameraType() != CameraType.FIRST_PERSON;
        mc.setCameraEntity(third && chase ? ship : mc.player);

        while (FIRE_CANNONS.consumeClick()) {
            send(ShipCommand.FIRE_ALL);
        }
        while (FIRE_PORT.consumeClick()) {
            send(ShipCommand.FIRE_PORT);
        }
        while (FIRE_STARBOARD.consumeClick()) {
            send(ShipCommand.FIRE_STARBOARD);
        }
        while (CRUISE.consumeClick()) {
            send(ShipCommand.TOGGLE_CRUISE);
        }
        while (DOCK.consumeClick()) {
            send(ShipCommand.DOCK);
        }
        while (CONTROLS.consumeClick() | HELM_MENU.consumeClick()) {      // non-short-circuit: both keys are consumed
            ClientHooks.openHelmScreen();
        }
        while (EXIT_HELM.consumeClick()) {
            send(ShipCommand.LEAVE_HELM);
        }
        while (CAMERA.consumeClick()) {
            toggleChaseCamera();
        }
        if (mc.screen == null) {                           // every tick: the server treats an order as fresh for 2 ticks, so a gap would cut the thrust
            if (mc.options.keyJump.isDown()) {
                send(ShipCommand.ASCEND);
            } else if (DESCEND.isDown()) {                  // Left Shift is not descend any more: it leaves the Helm
                send(ShipCommand.DESCEND);
            }
            if (mc.options.keyUp.isDown()) {
                send(ShipCommand.FORWARD);
            } else if (mc.options.keyDown.isDown()) {
                send(ShipCommand.REVERSE);
            }
            if (mc.options.keyLeft.isDown()) {
                send(ShipCommand.TURN_LEFT);
            } else if (mc.options.keyRight.isDown()) {
                send(ShipCommand.TURN_RIGHT);
            }
        }
    }

    @SubscribeEvent
    public static void onLeftClick(InputEvent.InteractionKeyMappingTriggered event) {
        if (event.isAttack() && ship() != null) {
            send(ShipCommand.FIRE_ALL);
            event.setSwingHand(true);
            event.setCanceled(true);          // the click fires the guns instead of punching the air
        }
    }

    @SubscribeEvent
    public static void onCameraDistance(CalculateDetachedCameraDistanceEvent event) {
        if (event.getCamera().getEntity() instanceof AirshipEntity ship) {
            event.setDistance(8.0f + ship.getRearExtent());
        }
    }
}
