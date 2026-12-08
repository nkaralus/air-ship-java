package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.ServerChatEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The correction and learning loop. When the player says "wrong", "undo", "stop", "that was wrong, put them back" or "no, do X instead", Cora does not
 * argue with a model: she halts her plan at once, undoes the last reversible step (items go back, a placed block goes away, a broken one returns with its
 * contents), and keeps what she learned, the pair {@code wrong_action -> corrected_rule}, in her context window and in Mule RAG (Cora's memory, source
 * {@code cora-lessons}). Before she plans anything, the lessons that match the request are put in front of her ({@link #lessonsFor}), so she remembers how
 * the player likes things done. "no, do X instead" goes on to do X.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class CoraCorrection {
    /** How many lessons go into one prompt. */
    public static final int LESSONS_PER_PROMPT = 3;

    /** What a line of the player's means: a correction or not, the rule it states, and what to do instead ("no, put them in the barrel instead"). */
    public record Parsed(boolean correction, String rule, @Nullable String redo) {
        static final Parsed NO = new Parsed(false, "", null);
    }

    /** Helm orders that happen to use the word stop: they are orders, not corrections. */
    private static final Pattern HELM_STOP = Pattern.compile("^(stop|halt|hold) (the |all )?(ship|airship|engines?|turning|climbing|descending|thrust)\\b|^all stop\\b|^stop (turning|climbing|descending)\\b");
    private static final Pattern STRONG = Pattern.compile("^(no[,.!]?\\s+)?(wrong\\b|that('s| is| was)\\s+(not\\s+)?(wrong|right|what\\s+i\\s+(asked|wanted))|not\\s+what\\s+i\\s+(asked|wanted)"
            + "|undo\\b|revert\\b|cancel\\b|put\\s+(it|them|that|those|everything)\\s+back\\b|take\\s+(it|them|that|those)\\s+back\\b|stop\\s+(that|it)\\b)");
    private static final Pattern BARE_STOP = Pattern.compile("^(stop|halt|wait|hold on)[.!]*$");
    private static final Pattern NO_THEN = Pattern.compile("^no[,.!]\\s*(.+)$");
    private static final Pattern IMPERATIVE = Pattern.compile("^(put|place|take|move|build|break|open|use|fire|turn|go|fly|come|follow|equip|store|get|bring|set|dock|repair|make|give|hold)\\b.*");

    private CoraCorrection() {}

    /**
     * Reads a line. {@code working}: Cora has a plan running for this player, which is what makes a bare "stop" a correction.
     * A helm order such as "stop the ship" or a thank-you such as "no problem" is never one.
     */
    public static Parsed parse(String text, boolean working) {
        String m = text.trim().toLowerCase(Locale.ROOT).replaceAll("^(hey |ok |okay )?(cora[ ,]+)?(please )?", "").trim();
        if (m.isEmpty() || HELM_STOP.matcher(m).find()) {
            return Parsed.NO;
        }
        String original = text.trim().replaceAll("(?i)^(hey |ok |okay )?(cora[ ,]+)?(please )?", "").trim();
        if (BARE_STOP.matcher(m).find()) {
            return working ? new Parsed(true, original, null) : Parsed.NO;
        }
        Matcher strong = STRONG.matcher(m);
        if (strong.find()) {
            String rest = m.substring(strong.end()).replaceAll("^[\\s,.;:!-]+", "");
            String redo = IMPERATIVE.matcher(rest).matches() && !rest.matches(".*\\bback\\b.*") ? cleanRedo(rest) : null;
            return new Parsed(true, redo != null ? redo : original, redo);
        }
        Matcher no = NO_THEN.matcher(m);
        if (no.find()) {
            String rest = no.group(1).trim();
            String redo = cleanRedo(rest);
            boolean words = redo.split("\\s+").length >= 2;
            return new Parsed(true, words ? redo : original, words ? redo : null);
        }
        if (m.equals("no")) {
            return new Parsed(true, original, null);
        }
        return Parsed.NO;
    }

    private static String cleanRedo(String rest) {
        return rest.replaceAll("[\\s,]*\\binstead\\b[.!]*$", "").replaceAll("[.!]+$", "").trim();
    }

    // ------------------------------------------------------------------------------------------------ handling a correction

    /**
     * Halts the plan, undoes the last reversible step, records the lesson and says what happened (all on the server thread). If the player also said what
     * to do instead, that request starts now.
     */
    public static void handle(CommandSourceStack src, @Nullable ServerPlayer player, String text, Parsed parsed, boolean speak) {
        java.util.UUID key = player != null ? player.getUUID() : new java.util.UUID(0L, 0L);
        CoraContextWindow ctx = CoraMuleBridge.context();
        boolean wasRunning = CoraAgentLoop.cancelActive(key, "you corrected me");
        CoraContextWindow.PlayerState state = ctx.state(key);

        // what Cora did last, before the undo changes its record
        CoraContextWindow.PlanStep last = null;
        for (CoraContextWindow.PlanStep s : state.current_plan) {
            if (s.status.equals("VERIFIED")) {
                last = s;
            }
        }
        String wrongAction = last != null ? last.tool + ": " + last.outcome : "";

        CoraStepHarness.UndoOutcome undo = player != null ? CoraStepHarness.undoLast(key, player.serverLevel(), player)
                : new CoraStepHarness.UndoOutcome(false, "There is nothing I can undo", null);
        List<String> lines = new ArrayList<>();
        lines.add("[Cora] " + (wasRunning ? "Stopped. " : "") + (undo.undone() ? undo.text() : (undo.step() != null ? undo.text() : (wasRunning ? "Nothing had been done yet to undo." : undo.text()))));

        // the lesson: only when there was something wrong to learn from, or the player said what to do instead
        if (!wrongAction.isEmpty() || parsed.redo() != null) {
            CoraContextWindow.Lesson lesson = new CoraContextWindow.Lesson(state.last_request, wrongAction.isEmpty() ? "(nothing had been done yet)" : wrongAction,
                    parsed.rule(), src.getServer().getTickCount());
            ctx.addLesson(lesson);
            lines.add("[Cora Lesson] I will remember: " + lesson.asSentence());
            CoraAgentLoop.saveLesson(lesson).whenComplete((ok, err) -> src.getServer().execute(() -> {
                boolean saved = err == null && Boolean.TRUE.equals(ok);
                src.sendSuccess(() -> Component.literal(saved ? "[Cora Lesson] Saved to Mule RAG (cora-lessons)." : "[Cora Lesson] Mule RAG is offline at 127.0.0.1:8765: kept in my context window only."), false);
            }));
        }
        CoraSessions.correction(text, wrongAction.isEmpty() ? "(nothing had been done yet)" : wrongAction);
        CoraMuleBridge.saveContext(ctx);
        for (String line : lines) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        if (speak) {
            CoraAgentLoop.speak(undo.undone() ? "Okay, I stopped and undid that." : "Okay, I stopped.", "IDLE_SMILE", problem -> { });
        }
        if (parsed.redo() != null) {
            CoraAgentLoop.start(src, parsed.redo(), speak);
        }
    }

    // ------------------------------------------------------------------------------------------------ lessons before planning

    /** The lessons that match this request (what the player taught Cora about similar things): this window's, plus Mule RAG's, at most {@link #LESSONS_PER_PROMPT}. */
    public static CompletableFuture<List<String>> lessonsFor(String request) {
        List<String> local = new ArrayList<>();
        for (CoraContextWindow.Lesson l : CoraMuleBridge.context().lessonsFor(request, LESSONS_PER_PROMPT)) {
            local.add(l.asSentence());
        }
        return CoraAgentLoop.searchLessons(request).thenApply(remote -> {
            List<String> all = new ArrayList<>(local);
            for (String r : remote) {
                if (!all.contains(r) && all.size() < LESSONS_PER_PROMPT) {
                    all.add(r);
                }
            }
            return all;
        });
    }

    // ------------------------------------------------------------------------------------------------ typed corrections while Cora works

    /**
     * Ordinary chat is never hijacked: only while Cora has a plan running for the player does a typed "wrong", "stop" or "undo" in normal chat halt it
     * (the message still goes to chat). Spoken corrections arrive as /cora lines and are handled in {@link CoraAgentLoop#start}.
     */
    @SubscribeEvent
    public static void onChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        if (!CoraAgentLoop.isWorking(player.getUUID())) {
            return;
        }
        String raw = event.getRawText();
        Parsed parsed = parse(raw, true);
        if (!parsed.correction()) {
            return;
        }
        player.server.execute(() -> handle(player.createCommandSourceStack(), player, raw, parsed, CoraMuleBridge.isVoiceOn(player.getUUID())));
    }
}
