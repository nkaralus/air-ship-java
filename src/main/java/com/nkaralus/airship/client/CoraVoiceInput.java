package com.nkaralus.airship.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nkaralus.airship.cora.CoraServiceConfig;
import com.nkaralus.airship.cora.PushToTalk;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Push-to-Talk on the client. Pressing the talk binding (V or the mouse side button) asks the CPU voice server ({@code :8085/listen}) to record
 * and transcribe; the text is then sent as {@code /cora <text>}, so it takes the same hardened path as typed chat. The server records a fixed
 * window ({@link #LISTEN_SECONDS}); releasing the binding cannot cut it short until the voice server gains a stop call.
 */
public final class CoraVoiceInput {
    public static final double LISTEN_SECONDS = 6.0;
    private static final String LISTEN_URL = "http://127.0.0.1:" + CoraServiceConfig.VOICE_PORT + "/listen";
    private static final HttpClient HTTP = HttpClient.newBuilder().executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(2)).build();
    private static final PushToTalk PTT = new PushToTalk();
    private static final AtomicBoolean LISTENING = new AtomicBoolean();

    private CoraVoiceInput() {}

    /** Called every client tick with both bindings' state. */
    public static void tick(Minecraft mc, boolean keyDown, boolean mouseDown) {
        if (mc.player == null || mc.screen != null) {
            keyDown = false;                                     // typing in chat or a menu never talks to Cora
            mouseDown = false;
        }
        switch (PTT.update(keyDown, mouseDown)) {
            case START -> start(mc);
            case STOP -> {
                if (LISTENING.get()) {
                    actionBar(mc, "[Cora] Got it, transcribing...");
                }
            }
            default -> { }
        }
    }

    private static void start(Minecraft mc) {
        if (!LISTENING.compareAndSet(false, true)) {
            return;                                              // one capture at a time
        }
        actionBar(mc, "[Cora] Listening... (" + (int) LISTEN_SECONDS + " s)");
        JsonObject body = new JsonObject();
        body.addProperty("duration_s", LISTEN_SECONDS);
        HttpRequest req = HttpRequest.newBuilder(URI.create(LISTEN_URL)).timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).handle((resp, err) -> {
            String text = "";
            String problem = null;
            if (err != null || resp == null) {
                problem = "[Cora] Voice server offline at 127.0.0.1:" + CoraServiceConfig.VOICE_PORT + ".";
            } else if (resp.statusCode() / 100 != 2) {
                problem = "[Cora] Voice server answered HTTP " + resp.statusCode() + ".";
            } else {
                try {
                    JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                    text = json.has("text") && !json.get("text").isJsonNull() ? json.get("text").getAsString().strip() : "";
                    if (text.isEmpty() && json.has("reason")) {
                        problem = "[Cora] I couldn't hear you (" + json.get("reason").getAsString() + ").";
                    }
                } catch (RuntimeException e) {
                    problem = "[Cora] I couldn't read the voice server's answer.";
                }
            }
            String said = text;
            String issue = problem;
            mc.execute(() -> {
                LISTENING.set(false);
                if (mc.player == null) {
                    return;
                }
                if (issue != null) {
                    actionBar(mc, issue);
                } else if (said.isEmpty()) {
                    actionBar(mc, "[Cora] I didn't catch that.");
                } else {
                    String command = "cora " + said.replaceAll("[\\r\\n]+", " ");
                    mc.player.connection.sendCommand(command.length() > 255 ? command.substring(0, 255) : command);
                }
            });
            return null;
        });
    }

    private static void actionBar(Minecraft mc, String text) {
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), true);
        }
    }
}
