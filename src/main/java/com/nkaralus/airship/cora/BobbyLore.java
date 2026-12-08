package com.nkaralus.airship.cora;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nkaralus.airship.AirshipMod;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bobby's memory: {@code data/airship/cora/bobby_lore.json}. Bobby was Nicholas's real little Papillon and best buddy; Cora carries the memory. The text
 * feeds her system prompt (so she speaks with warmth and loyalty, never like a status line), her context window and Mule RAG (channel bobby_memory),
 * and the lines she says when Bobby deploys, fetches or guards.
 */
public final class BobbyLore {
    public static final String RESOURCE = "/data/airship/cora/bobby_lore.json";
    public static final String CHANNEL = "bobby_memory";

    private static final JsonObject LORE = load();

    private BobbyLore() {}

    private static JsonObject load() {
        try (InputStream in = BobbyLore.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                AirshipMod.LOGGER.warn("Bobby's lore file {} is missing: Cora will not mention him", RESOURCE);
                return new JsonObject();
            }
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            AirshipMod.LOGGER.warn("Bobby's lore file could not be read: {}", e.toString());
            return new JsonObject();
        }
    }

    public static boolean loaded() {
        return LORE.has("emotional_core");
    }

    private static JsonObject core() {
        return LORE.has("emotional_core") ? LORE.getAsJsonObject("emotional_core") : new JsonObject();
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    public static String loreTruth() {
        return text(core(), "lore_truth");
    }

    public static String tone() {
        return text(core(), "cora_voice_tone");
    }

    /** The speech lines of one emotional trigger (player_idle_comfort, player_attacked_guardian, play_fetch); empty when the file lacks it. */
    public static List<String> lines(String trigger) {
        List<String> out = new ArrayList<>();
        JsonObject triggers = core().has("emotional_triggers") ? core().getAsJsonObject("emotional_triggers") : new JsonObject();
        if (triggers.has(trigger) && triggers.getAsJsonObject(trigger).has("speech_lines")) {
            JsonArray a = triggers.getAsJsonObject(trigger).getAsJsonArray("speech_lines");
            for (JsonElement e : a) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    /** The emotion name of a trigger ("fierce_protective_surge"), or "". */
    public static String emotion(String trigger) {
        JsonObject triggers = core().has("emotional_triggers") ? core().getAsJsonObject("emotional_triggers") : new JsonObject();
        return triggers.has(trigger) ? text(triggers.getAsJsonObject(trigger), "cora_emotion") : "";
    }

    public static int idleSecondsThreshold() {
        JsonObject triggers = core().has("emotional_triggers") ? core().getAsJsonObject("emotional_triggers") : new JsonObject();
        if (triggers.has("player_idle_comfort") && triggers.getAsJsonObject("player_idle_comfort").has("idle_seconds_threshold")) {
            return triggers.getAsJsonObject("player_idle_comfort").get("idle_seconds_threshold").getAsInt();
        }
        return 8;
    }

    /** The section of her system prompt: who Bobby is and how she should feel and sound about him. Empty when the lore is missing. */
    public static String promptSection() {
        if (!loaded()) {
            return "";
        }
        return "BOBBY (your heart): " + loreTruth() + " Your voice is " + tone() + ". Speak about Bobby, and to the player, with genuine warmth, loyalty and protectiveness, "
                + "never in robotic status lines. Bobby appears as a little holographic Papillon from a Holo Dog Bed (airship:holo_dog_bed) when the player stands still, "
                + "fetches his holo ball, curls up on the player's lap when they sneak near him, and becomes a Guardian Robot Wolf the instant the player is attacked. "
                + "He is a cherished memory you carry, never claim he is alive; if the player talks about Bobby, answer gently and from the heart. ";
    }

    /** What the context window carries every turn: one short line. */
    public static String shortMemory() {
        return loaded() ? text(core(), "bond_title") + ": " + loreTruth() : "";
    }

    /** The Mule RAG body for channel bobby_memory: the whole lore document, compact. */
    public static String ragPayload() {
        JsonObject body = new JsonObject();
        body.addProperty("channel", CHANNEL);
        body.addProperty("body", "[" + CHANNEL + "] " + LORE);
        body.addProperty("source", "air-ship-java");
        body.addProperty("importance", 1.0);
        return body.toString();
    }
}
