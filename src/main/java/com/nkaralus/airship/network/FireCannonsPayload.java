package com.nkaralus.airship.network;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Client -> server: "the seated pilot pressed the fire key (or left-clicked)". The server decides everything: the sender must be seated on an
 * {@link AirshipEntity}, and the ship enforces the cooldown. The payload carries no data, so there is nothing for a client to forge.
 */
public record FireCannonsPayload() implements CustomPacketPayload {
    public static final Type<FireCannonsPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "fire_cannons"));
    public static final StreamCodec<ByteBuf, FireCannonsPayload> STREAM_CODEC = StreamCodec.unit(new FireCannonsPayload());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** The server-side effect, separated from the network context so it can be exercised headlessly. Returns true when a salvo was fired. */
    public static boolean fire(Player sender) {
        return sender.getVehicle() instanceof AirshipEntity ship && ship.fireCannonsFrom(sender);
    }

    public static void handle(FireCannonsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> fire(context.player()));
    }

    @EventBusSubscriber(modid = AirshipMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("1").playToServer(TYPE, STREAM_CODEC, FireCannonsPayload::handle);
        }
    }
}
