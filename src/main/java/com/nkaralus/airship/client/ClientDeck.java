package com.nkaralus.airship.client;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Walking on a flying ship, on the client. The ship is not a block and has no collision box, so without this the local player falls straight
 * through the deck (and the server, which trusts a client's position, can do nothing about it). After the player's own movement each tick, the
 * ship under their feet snaps them onto the deck, pushes them out of its walls and carries them by its own movement and turn.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID, value = Dist.CLIENT)
public final class ClientDeck {
    private ClientDeck() {}

    @SubscribeEvent
    public static void afterPlayerTick(PlayerTickEvent.Post event) {
        Player player = event.getEntity();
        Minecraft mc = Minecraft.getInstance();
        if (player != mc.player || mc.level == null || player.isSpectator()) {
            return;
        }
        if (player.isPassenger()) {
            if (player.getVehicle() instanceof AirshipEntity ship) {
                ship.refreshCarryReference();                    // so stepping off the Helm at speed does not leave you a tick of ship movement behind
            }
            return;
        }
        for (AirshipEntity ship : mc.level.getEntitiesOfClass(AirshipEntity.class, player.getBoundingBox().inflate(48.0, 24.0, 48.0))) {
            if (ship.isOverDeck(player) && ship.carryLocalPlayer(player)) {
                return;                                          // one ship carries you at a time
            }
        }
    }
}
