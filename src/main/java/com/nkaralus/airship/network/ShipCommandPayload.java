package com.nkaralus.airship.network;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import com.nkaralus.airship.ship.ShipCommand;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Client -> server: one order from the pilot (climb, descend, level hold, fire a broadside, cruise, dock, leave the helm). The payload is a single
 * small number, so there is nothing to forge: the server decides everything (the sender must be aboard, only the pilot flies, cooldowns are the ship's).
 */
public record ShipCommandPayload(int command) implements CustomPacketPayload {
    public static final Type<ShipCommandPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "ship_command"));
    public static final StreamCodec<ByteBuf, ShipCommandPayload> STREAM_CODEC = ByteBufCodecs.VAR_INT.map(ShipCommandPayload::new, ShipCommandPayload::command);

    public ShipCommandPayload(ShipCommand command) {
        this(command.ordinal());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** The server-side effect, separated from the network context so it can be exercised headlessly. Returns true when the order did something. */
    public static boolean execute(Player sender, ShipCommand command) {
        return sender.getVehicle() instanceof AirshipEntity ship && ship.handleCommand(sender, command);
    }

    public static void handle(ShipCommandPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> execute(context.player(), ShipCommand.byOrdinal(payload.command())));
    }

    @EventBusSubscriber(modid = AirshipMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("2").playToServer(TYPE, STREAM_CODEC, ShipCommandPayload::handle);
        }
    }
}
