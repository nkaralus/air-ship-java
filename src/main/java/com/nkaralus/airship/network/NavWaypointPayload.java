package com.nkaralus.airship.network;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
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

/** Client -> server: the waypoint clicked on the Area Navigator Map. The server turns the ship onto it and cruises the distance (heading + travel autopilot). */
public record NavWaypointPayload(int x, int z) implements CustomPacketPayload {
    public static final Type<NavWaypointPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "nav_waypoint"));
    public static final StreamCodec<ByteBuf, NavWaypointPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, NavWaypointPayload::x, ByteBufCodecs.VAR_INT, NavWaypointPayload::z, NavWaypointPayload::new);
    /** Waypoints farther than this from the ship are refused. */
    public static final double MAX_RANGE = 1024.0;

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Headless-testable effect. Only the pilot steers; returns the distance ordered, or -1 when refused. */
    public static double execute(Player sender, int x, int z) {
        if (!(sender.getVehicle() instanceof AirshipEntity ship) || ship.getControllingPassenger() != sender) {
            return -1;
        }
        double dx = x + 0.5 - ship.getX();
        double dz = z + 0.5 - ship.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 2.0 || dist > MAX_RANGE) {
            return -1;
        }
        ship.orderHeading((float) Math.toDegrees(Math.atan2(dx, -dz)));   // forward = (sin yaw, -cos yaw)
        ship.orderTravel(dist);
        return dist;
    }

    public static void handle(NavWaypointPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> execute(context.player(), payload.x(), payload.z()));
    }

    @EventBusSubscriber(modid = AirshipMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("2").playToServer(TYPE, STREAM_CODEC, NavWaypointPayload::handle);
        }
    }
}
