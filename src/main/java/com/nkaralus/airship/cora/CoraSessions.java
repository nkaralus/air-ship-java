package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import net.neoforged.fml.loading.FMLPaths;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Path;

/**
 * The live session journal: one {@link CoraSessionJournal} per game run, written to {@code run/cora_sessions/<stamp>/} and {@code latest/}, so a play
 * session can be audited afterwards (conversations, action trace, corrections, missing capabilities). A journal that cannot be written is logged once and
 * never breaks a conversation. {@code -Dforge.cora.journal=off} (set for the GameTest server) disables it, so tests never write into a real session.
 */
@net.neoforged.fml.common.EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class CoraSessions {
    private static CoraSessionJournal journal;
    private static boolean failed;

    private CoraSessions() {}

    @Nullable
    private static synchronized CoraSessionJournal journal() {
        if ("off".equals(System.getProperty("forge.cora.journal")) || failed) {
            return null;
        }
        if (journal == null) {
            try {
                Path dir = FMLPaths.GAMEDIR.get().resolve("cora_sessions");
                journal = new CoraSessionJournal(dir);
                AirshipMod.LOGGER.info("Cora session journal: {}", journal.getSessionDir());
            } catch (IOException | RuntimeException e) {
                failed = true;
                AirshipMod.LOGGER.warn("Cora session journal unavailable: {}", e.toString());
            }
        }
        return journal;
    }

    public static void conversation(String prompt, String liveEyes, String modelReply, String spokenReply) {
        write(j -> j.logConversation(prompt, liveEyes, modelReply, spokenReply));
    }

    public static void action(String tool, String args, String status, String reason) {
        write(j -> j.logActionTrace(tool, args, status, reason));
    }

    public static void correction(String correction, String recentEvents) {
        write(j -> j.logPlayerCorrection(correction, recentEvents));
    }

    public static void missing(String requestedAction, String detail) {
        write(j -> j.logMissingCapability(requestedAction, detail));
    }

    @net.neoforged.bus.api.SubscribeEvent
    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        summarize();
    }

    /** Writes SESSION_SUMMARY.md (on server stop). */
    public static void summarize() {
        write(CoraSessionJournal::writeSummary);
    }

    private interface Op {
        void run(CoraSessionJournal journal) throws IOException;
    }

    private static synchronized void write(Op op) {
        CoraSessionJournal j = journal();
        if (j == null) {
            return;
        }
        try {
            op.run(j);
        } catch (IOException | RuntimeException e) {
            AirshipMod.LOGGER.warn("Cora session journal write failed: {}", e.toString());
        }
    }
}
