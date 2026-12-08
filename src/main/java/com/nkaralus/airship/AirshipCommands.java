package com.nkaralus.airship;

import com.mojang.brigadier.CommandDispatcher;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** {@code /airship dismount}: the escape hatch when a keybinding is lost or conflicting. Open to every player; it only ever lets YOU off YOUR ship. */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class AirshipCommands {
    private AirshipCommands() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("airship")
                .then(Commands.literal("dismount").executes(ctx -> dismount(ctx.getSource()))));
    }

    private static int dismount(CommandSourceStack source) {
        if (!(source.getEntity() instanceof Player player)) {
            source.sendFailure(Component.literal("Only a player can leave an airship."));
            return 0;
        }
        if (!(player.getVehicle() instanceof AirshipEntity ship)) {
            source.sendFailure(Component.literal("You are not aboard an airship."));
            return 0;
        }
        String where = ship.isPilot(player) ? "Helm" : "seat";       // asked before the player is let go
        ship.dismountPilot(player);
        source.sendSuccess(() -> Component.literal("You step away from the " + where + " onto the deck."), false);
        return 1;
    }
}
