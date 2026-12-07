package com.nkaralus.airship.cora;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Virtual-thread bridge for `/cora <msg>`, `/cora idea <thought>`, `/cora dock`, `/cora follow`
 * -> Qwen 3B (:8082) with mule-protocol JSON slot framing.
 */
public final class CoraMuleBridge {
    public static final String BRAIN_URL = "http://127.0.0.1:8082/v1/chat/completions";
    private static final ExecutorService VT_EXEC = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .executor(VT_EXEC)
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private CoraMuleBridge() {}

    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher, CoraBotEntity bot) {
        dispatcher.register(
            Commands.literal("cora")
                .then(Commands.literal("dock").executes(ctx -> {
                    bot.getState().onEvent("cora_dock");
                    ctx.getSource().sendSuccess(() -> Component.literal("[Cora] Docked in Hologram Form."), false);
                    return 1;
                }))
                .then(Commands.literal("follow").executes(ctx -> {
                    bot.getState().onEvent("cora_follow");
                    ctx.getSource().sendSuccess(() -> Component.literal("[Cora] Following in Drone Form."), false);
                    return 1;
                }))
                .then(Commands.argument("msg", StringArgumentType.greedyString())
                    .executes(ctx -> {
                        String msg = StringArgumentType.getString(ctx, "msg");
                        CommandSourceStack src = ctx.getSource();
                        askCora(src.getServer(), bot, msg, reply ->
                                src.sendSuccess(() -> Component.literal("[Cora] " + reply), false));
                        return 1;
                    }))
        );
    }

    public static CompletableFuture<Void> askCora(
            MinecraftServer server, CoraBotEntity bot, String userMsg, Consumer<String> onReply) {
        String body = "{\"model\":\"qwen2.5-3b-instruct\",\"temperature\":0.1,\"messages\":["
                + "{\"role\":\"system\",\"content\":\"Return compact JSON slot {mood,form,reply,action_op,idea_tag,payload}.\"},"
                + "{\"role\":\"user\",\"content\":" + jsonEscape(userMsg) + "}]}";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(BRAIN_URL))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenAccept(resp -> server.execute(() -> onReply.accept(resp.body())))
                .exceptionally(ex -> {
                    server.execute(() -> onReply.accept("{\"error\":\"offline: " + ex.getMessage() + "\"}"));
                    return null;
                });
    }

    private static String jsonEscape(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
