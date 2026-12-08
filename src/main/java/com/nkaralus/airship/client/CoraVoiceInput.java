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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/**
 * Push-to-Talk on the client, against the CPU voice server on {@code :8085}. Pressing the talk binding (V or the mouse side button) opens the
 * microphone ({@code /listen/start}); releasing it closes the microphone and transcribes ({@code /listen/stop}). The text is sent as
 * {@code /cora <text>}, so voice takes the same hardened path as typed chat. Against an older voice server without start / stop, a press
 * records a fixed {@link #FALLBACK_SECONDS} window instead.
 */
public final class CoraVoiceInput {
    public static final double FALLBACK_SECONDS = 6.0;
    private static final String BASE = "http://127.0.0.1:" + CoraServiceConfig.VOICE_PORT;
    private static final HttpClient HTTP = HttpClient.newBuilder().executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(2)).build();
    private static final PushToTalk PTT = new PushToTalk();

    private enum Phase { IDLE, STARTING, RECORDING, TRANSCRIBING }

    /** Client thread only. */
    private static Phase phase = Phase.IDLE;
    /** The binding was released while the microphone was still opening: stop as soon as it is open. */
    private static boolean releasedEarly;

    private CoraVoiceInput() {}

    /** Called every client tick with both bindings' state. */
    public static void tick(Minecraft mc, boolean keyDown, boolean mouseDown) {
        if (mc.player == null || mc.screen != null) {
            keyDown = false;                                     // typing in chat or a menu never talks to Cora
            mouseDown = false;
        }
        switch (PTT.update(keyDown, mouseDown)) {
            case START -> press(mc);
            case STOP -> release(mc);
            default -> { }
        }
    }

    private static void press(Minecraft mc) {
        if (phase != Phase.IDLE) {
            return;                                              // still transcribing the last line
        }
        phase = Phase.STARTING;
        releasedEarly = false;
        post("/listen/start", "{}").handle((resp, err) -> {
            mc.execute(() -> {
                if (err != null || resp == null) {
                    phase = Phase.IDLE;
                    actionBar(mc, "[Cora] Voice server offline at 127.0.0.1:" + CoraServiceConfig.VOICE_PORT + ".");
                } else if (resp.statusCode() == 404) {
                    phase = Phase.TRANSCRIBING;                  // older server: fixed window
                    actionBar(mc, "[Cora] Listening... (" + (int) FALLBACK_SECONDS + " s)");
                    JsonObject body = new JsonObject();
                    body.addProperty("duration_s", FALLBACK_SECONDS);
                    post("/listen", body.toString()).handle((r, e) -> {
                        mc.execute(() -> finish(mc, r, e));
                        return null;
                    });
                } else if (!okField(resp.body())) {
                    phase = Phase.IDLE;
                    actionBar(mc, "[Cora] I can't open the microphone (" + reason(resp.body()) + ").");
                } else {
                    phase = Phase.RECORDING;
                    actionBar(mc, "[Cora] Listening... release to send");
                    if (releasedEarly) {
                        release(mc);
                    }
                }
            });
            return null;
        });
    }

    private static void release(Minecraft mc) {
        if (phase == Phase.STARTING) {
            releasedEarly = true;                                // the microphone is still opening
            return;
        }
        if (phase != Phase.RECORDING) {
            return;
        }
        phase = Phase.TRANSCRIBING;
        actionBar(mc, "[Cora] Got it, transcribing...");
        post("/listen/stop", "{}").handle((resp, err) -> {
            mc.execute(() -> finish(mc, resp, err));
            return null;
        });
    }

    /** Turns a /listen or /listen/stop answer into a /cora command (or a short action-bar note). Client thread. */
    private static void finish(Minecraft mc, HttpResponse<String> resp, Throwable err) {
        phase = Phase.IDLE;
        if (mc.player == null) {
            return;
        }
        if (err != null || resp == null) {
            actionBar(mc, "[Cora] Voice server offline at 127.0.0.1:" + CoraServiceConfig.VOICE_PORT + ".");
            return;
        }
        if (resp.statusCode() / 100 != 2) {
            actionBar(mc, "[Cora] Voice server answered HTTP " + resp.statusCode() + ".");
            return;
        }
        String text;
        try {
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            text = json.has("text") && !json.get("text").isJsonNull() ? json.get("text").getAsString().strip() : "";
            if (text.isEmpty() && json.has("reason") && !"too short".equals(json.get("reason").getAsString())) {
                actionBar(mc, "[Cora] I couldn't hear you (" + json.get("reason").getAsString() + ").");
                return;
            }
        } catch (RuntimeException e) {
            actionBar(mc, "[Cora] I couldn't read the voice server's answer.");
            return;
        }
        if (text.isEmpty()) {
            actionBar(mc, "[Cora] I didn't catch that.");
            return;
        }
        String command = "cora " + text.replaceAll("[\\r\\n]+", " ");
        mc.player.connection.sendCommand(command.length() > 255 ? command.substring(0, 255) : command);
    }

    private static CompletableFuture<HttpResponse<String>> post(String path, String json) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static boolean okField(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            return !json.has("ok") || json.get("ok").getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String reason(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            return json.has("reason") ? json.get("reason").getAsString() : "no reason given";
        } catch (RuntimeException e) {
            return "unreadable answer";
        }
    }

    private static void actionBar(Minecraft mc, String text) {
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), true);
        }
    }
}
