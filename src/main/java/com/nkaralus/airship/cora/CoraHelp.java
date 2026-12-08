package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.ServerChatEvent;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "What can you do?": a scannable cheat sheet of things to say to Cora, printed in chat and summarised aloud. Triggered by {@code /cora help}, by saying
 * "help" or "what can you do" (typed or by voice), without a model. Also lets a player talk to Cora in plain chat: a message that starts with her name
 * ("Cora, put my diamonds in the last box") is a turn, no slash needed.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class CoraHelp {
    /** Spoken after the list. */
    public static final String SPOKEN = "I can build, break and use blocks, work your chests, craft and smelt, fly and fight the airship, and follow you. "
            + "Just say what you want in your own words. Say undo to take back my last step.";

    private static final Pattern HELP_REQUEST = Pattern.compile("^(help( me)?|help me out|what can you do|what do you do|what can i (say|ask)( you| to you)?|what (are|r) your "
            + "(abilities|commands|capabilities|skills)|what (commands|abilities) do you (have|know)|how (do|can) i (use|talk to|command) you|show (me )?(the )?(commands|cheat ?sheet|help)|cheat ?sheet|commands)$");
    private static final Pattern NAMED = Pattern.compile("^(?:hey |ok |okay )?cora[ ,:;!-]+(.+)$", Pattern.CASE_INSENSITIVE);

    private CoraHelp() {}

    /** The whole line is a request for the list ("Cora, what can you do?" included). */
    public static boolean isHelpRequest(String text) {
        String m = text == null ? "" : text.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "").trim();
        return HELP_REQUEST.matcher(m).matches();
    }

    /** The cheat sheet, one chat line per row. */
    public static List<String> lines() {
        return List.of(
                "[Cora Help] Say it in your own words: type /cora <anything>, or \"Cora, <anything>\" in chat, or hold V / Mouse 4 and talk. Examples:",
                "  Build: \"build a stone wall 10 long\" | \"make a glass tower 8 high\" | \"a platform of oak planks\" | \"stairs of stone brick going up\"",
                "  Blocks: \"break that\" | \"flip the lever\" | \"press that button\" | \"open the door\"",
                "  Chests: \"put my diamonds in the box I used last\" | \"take 16 iron out of that chest\" | \"sort that chest\" | \"what's in here?\"",
                "  Items: \"craft a diamond sword\" | \"smelt my raw iron\" | \"pick up the drops\" | \"equip the iron helmet\"",
                "  Airship: \"turn right\" | \"fly at 120\" | \"head north\" | \"cruise on\" | \"fire the port cannons\" | \"repair the hull\" | \"dock the ship\"",
                "  Me: \"come here\" | \"follow me\" | \"go to the emitter\" | \"dock in the hologram\" | \"what do you see?\"",
                "  Memory: \"undo that\" | \"no, put them in the barrel instead\" | \"remember that the farm is north\" | \"scan this building as hut\" | \"build hut here\" | \"watch me, record demo farm\"",
                "  Say \"help\" any time. Wrong turn? Say \"undo\" and I will take my last step back and remember it.");
    }

    /** Prints the list to the asker and speaks the short summary when voice is on. */
    public static void show(CommandSourceStack src, boolean speak) {
        for (String line : lines()) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        if (speak) {
            CoraAgentLoop.speak(SPOKEN, "IDLE_SMILE", problem -> src.getServer().execute(() ->
                    src.sendSuccess(() -> Component.literal("[Cora] (I could not speak aloud: " + problem + ")"), false)));
        }
    }

    /** "Cora, ..." in plain chat is a turn for her (the message still reaches chat). A correction while she works is the correction handler's, not a new turn. */
    @SubscribeEvent
    public static void onChat(ServerChatEvent event) {
        Matcher m = NAMED.matcher(event.getRawText().trim());
        if (!m.matches()) {
            return;
        }
        ServerPlayer player = event.getPlayer();
        String rest = m.group(1).trim();
        if (CoraAgentLoop.isWorking(player.getUUID()) && CoraCorrection.parse(rest, true).correction()) {
            return;
        }
        player.server.execute(() -> CoraMuleBridge.chat(player.createCommandSourceStack(), rest));
    }
}
