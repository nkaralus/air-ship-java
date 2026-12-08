package com.nkaralus.airship.cora;

import com.google.gson.JsonObject;
import com.nkaralus.airship.AirshipMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Cora's slow, deliberate execution harness: a goal is an explicit ordered plan (Step 1..N, kept in the context window as {@code current_plan[]}), and the
 * steps run one at a time with at least {@link #STEP_INTERVAL_TICKS} ticks (one second) between them, never rushed. Each step is logged with a status
 * (PENDING | RUNNING | VERIFIED | FAILED | ROLLED_BACK) and the physical outcome it produced ("Moved to chest [12,68,-4]", "Transferred 16x
 * minecraft:diamond from player inventory into chest [12,68,-4]"). A step that did not achieve its goal is FAILED and the plan stops there.
 * The inverse of every reversible step is kept, so a correction can halt the plan and {@link #undoLast undo} what was just done.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class CoraStepHarness {
    /** The pause between two steps of one plan: never more than one step a second. */
    public static final int STEP_INTERVAL_TICKS = 20;
    /** Extra ticks (beyond the flight time) Cora gets to arrive somewhere before the step counts as failed. */
    private static final int ARRIVAL_SLACK_TICKS = 40;

    /** A step as the harness runs it: its record in the context window plus the undo log of what it did. */
    public static final class Step {
        public final CoraContextWindow.PlanStep record;
        final CoraWorldExecutor.UndoLog undo = new CoraWorldExecutor.UndoLog();

        Step(CoraContextWindow.PlanStep record) {
            this.record = record;
        }

        public boolean reversible() {
            return !undo.undos.isEmpty();
        }
    }

    /** What an undo achieved. */
    public record UndoOutcome(boolean undone, String text, @Nullable CoraContextWindow.PlanStep step) {}

    private static final class Job {
        final MinecraftServer server;
        final UUID player;
        final Step step;
        final long dueTick;
        final Supplier<CompletableFuture<String>> action;
        final Consumer<String> done;
        boolean started;
        volatile boolean cancelled;

        Job(MinecraftServer server, UUID player, Step step, long dueTick, Supplier<CompletableFuture<String>> action, Consumer<String> done) {
            this.server = server; this.player = player; this.step = step; this.dueTick = dueTick; this.action = action; this.done = done;
        }
    }

    private static final class Wait {
        final BooleanSupplier arrived;
        final long deadlineTick;
        final String okText;
        final String failText;
        final CompletableFuture<String> future = new CompletableFuture<>();

        Wait(BooleanSupplier arrived, long deadlineTick, String okText, String failText) {
            this.arrived = arrived; this.deadlineTick = deadlineTick; this.okText = okText; this.failText = failText;
        }
    }

    private static final Map<UUID, List<Step>> STEPS = new ConcurrentHashMap<>();
    private static final Map<UUID, Job> JOBS = new ConcurrentHashMap<>();
    private static final List<Wait> WAITS = new CopyOnWriteArrayList<>();

    private CoraStepHarness() {}

    // ------------------------------------------------------------------------------------------------ the plan

    /** Starts a fresh plan for this player: the previous one stays in the file until now, then it is replaced. */
    public static void beginPlan(UUID player, CoraContextWindow ctx, String request) {
        JOBS.remove(player);
        STEPS.put(player, new CopyOnWriteArrayList<>());
        CoraContextWindow.PlayerState state = ctx.state(player);
        state.current_plan.clear();
        state.last_request = request;
    }

    /** Adds a step (PENDING) to the player's plan. */
    public static Step addStep(UUID player, CoraContextWindow ctx, String tool, JsonObject args, String why) {
        List<Step> steps = STEPS.computeIfAbsent(player, k -> new CopyOnWriteArrayList<>());
        CoraContextWindow.PlanStep record = new CoraContextWindow.PlanStep();
        record.id = "S" + (steps.size() + 1);
        record.tool = tool;
        record.args = args == null ? new JsonObject() : args.deepCopy();
        record.why = why == null ? "" : why;
        ctx.state(player).current_plan.add(record);
        Step step = new Step(record);
        steps.add(step);
        return step;
    }

    /** The player's steps in order (a snapshot). */
    public static List<Step> steps(UUID player) {
        return new ArrayList<>(STEPS.getOrDefault(player, List.of()));
    }

    /** Whether Cora still has a step waiting or running for this player. */
    public static boolean isWorking(UUID player) {
        if (JOBS.containsKey(player)) {
            return true;
        }
        for (Step s : STEPS.getOrDefault(player, List.of())) {
            if (s.record.status.equals("PENDING") || s.record.status.equals("RUNNING")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs {@code action} for a step no sooner than {@code delayTicks} from now (0 = the next tick), on the server thread. When its result is in, the step
     * is VERIFIED or FAILED, its outcome is logged and {@code done} is called with the result (on the server thread).
     */
    public static void schedule(MinecraftServer server, UUID player, Step step, long delayTicks, Supplier<CompletableFuture<String>> action, Consumer<String> done) {
        JOBS.put(player, new Job(server, player, step, server.getTickCount() + Math.max(0, delayTicks), action, done));
    }

    /** A future that completes when {@code arrived} holds ({@code okText}) or after {@code timeoutTicks} ({@code failText}). Polled every server tick. */
    public static CompletableFuture<String> awaitCondition(MinecraftServer server, BooleanSupplier arrived, int timeoutTicks, String okText, String failText) {
        Wait wait = new Wait(arrived, server.getTickCount() + timeoutTicks, okText, failText);
        WAITS.add(wait);
        return wait.future;
    }

    /** Waits for Cora's drone to reach the place it was sent to, with time for the flight plus a little. */
    public static CompletableFuture<String> awaitArrival(MinecraftServer server, CoraBotEntity drone, double distance, String okText) {
        int ticks = (int) Math.ceil(distance / CoraBotEntity.GOAL_SPEED) * 2 + ARRIVAL_SLACK_TICKS;      // twice the straight-line time: she slows near the goal
        return awaitCondition(server, drone::hasArrived, ticks, okText, "Blocked: I did not get there in time");
    }

    // ------------------------------------------------------------------------------------------------ the clock

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        long tick = event.getServer().getTickCount();
        for (Job job : new ArrayList<>(JOBS.values())) {
            if (!job.started && tick >= job.dueTick) {
                start(job, tick);
            }
        }
        for (Wait wait : WAITS) {
            if (wait.future.isDone()) {
                WAITS.remove(wait);
            } else if (wait.arrived.getAsBoolean()) {
                wait.future.complete(wait.okText);
                WAITS.remove(wait);
            } else if (tick > wait.deadlineTick) {
                wait.future.complete(wait.failText);
                WAITS.remove(wait);
            }
        }
    }

    private static void start(Job job, long tick) {
        job.started = true;
        job.step.record.status = "RUNNING";
        job.step.record.ran_at_tick = tick;
        CompletableFuture<String> result;
        try {
            result = CoraWorldExecutor.recording(job.step.undo, job.action);
        } catch (RuntimeException e) {
            AirshipMod.LOGGER.warn("Cora step {} failed", job.step.record.id, e);
            finish(job, "Blocked: " + job.step.record.tool + " failed (" + e.getClass().getSimpleName() + ")");
            return;
        }
        if (result.isDone()) {
            finish(job, result.join());
        } else {
            result.whenComplete((r, e) -> job.server.execute(() -> finish(job, e != null ? "Blocked: " + e.getClass().getSimpleName() : r)));
        }
    }

    /** A step's result decides its status: anything that starts with "Blocked" did not achieve its goal. */
    static boolean failed(String result) {
        return result.startsWith("Blocked") || result.startsWith("Unknown helm order");
    }

    private static void finish(Job job, String result) {
        JOBS.remove(job.player, job);
        CoraContextWindow.PlanStep record = job.step.record;
        if (job.cancelled) {                                                      // halted while it ran: what it did is logged, nothing else follows
            record.outcome = result + " (halted by a correction)";
            record.status = failed(result) ? "FAILED" : "VERIFIED";
            record.reversible = job.step.reversible();
            CoraMuleBridge.saveContext(CoraMuleBridge.context());
            return;
        }
        record.outcome = result;
        record.status = failed(result) ? "FAILED" : "VERIFIED";
        record.reversible = job.step.reversible();
        CoraMuleBridge.saveContext(CoraMuleBridge.context());
        job.done.accept(result);
    }

    // ------------------------------------------------------------------------------------------------ halting and undoing

    /** Halts the player's plan at once: nothing scheduled will run, and every step that has not finished is FAILED ("Not run"). */
    public static void cancel(UUID player, String reason) {
        Job job = JOBS.remove(player);
        if (job != null) {
            job.cancelled = true;
        }
        for (Step s : STEPS.getOrDefault(player, List.of())) {
            if (s.record.status.equals("PENDING")) {
                s.record.status = "FAILED";
                s.record.outcome = "Not run: " + reason;
            }
        }
        CoraMuleBridge.saveContext(CoraMuleBridge.context());
    }

    /**
     * Undoes the most recent VERIFIED step that changed the world in a way that can be undone (transfers and equips exactly, placements, breaks with their
     * contents, errands), newest effect first. Steps that only looked (inspect, search) have nothing to undo and are skipped. The step becomes ROLLED_BACK.
     */
    public static UndoOutcome undoLast(UUID player, ServerLevel level, @Nullable ServerPlayer actor) {
        List<Step> steps = steps(player);
        for (int i = steps.size() - 1; i >= 0; i--) {
            Step s = steps.get(i);
            if (!s.record.status.equals("VERIFIED") || !s.reversible()) {
                continue;
            }
            List<String> done = new ArrayList<>();
            List<String> problems = new ArrayList<>();
            List<CoraWorldExecutor.Undo> undos = s.undo.undos;
            for (int k = undos.size() - 1; k >= 0; k--) {
                try {
                    done.add(undos.get(k).run(level, actor));
                } catch (IllegalStateException e) {
                    problems.add(e.getMessage());
                }
            }
            if (problems.isEmpty()) {
                s.record.status = "ROLLED_BACK";
                s.record.outcome = s.record.outcome + " | Rolled back: " + String.join("; ", done);
                CoraMuleBridge.saveContext(CoraMuleBridge.context());
                return new UndoOutcome(true, "Undid step " + s.record.id + " (" + s.record.tool + "): " + String.join("; ", done), s.record);
            }
            s.record.outcome = s.record.outcome + " | Could not fully undo: " + String.join("; ", problems);
            CoraMuleBridge.saveContext(CoraMuleBridge.context());
            return new UndoOutcome(false, "I could not undo step " + s.record.id + " (" + s.record.tool + "): " + String.join("; ", problems)
                    + (done.isEmpty() ? "" : " (done: " + String.join("; ", done) + ")"), s.record);
        }
        return new UndoOutcome(false, "There is nothing I can undo", null);
    }

    /** For tests: forget every plan and job. */
    public static void resetForTest() {
        STEPS.clear();
        JOBS.clear();
        WAITS.clear();
    }
}
