package com.nkaralus.airship.cora;

import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.monster.Monster;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Cora's side of Bobby. Each tick it watches the players: a Holo Dog Bed near one (on the ground or in a ship's block grid) is bound as Bobby's home;
 * after about 8 still seconds Bobby is deployed from it; when the player is attacked Cora calls out and Bobby shifts into the Guardian Robot Wolf.
 */
@EventBusSubscriber(modid = AirshipMod.MOD_ID)
public final class BobbyManager {
    /** About 8 seconds standing still (from bobby_lore.json). */
    public static final int IDLE_TICKS = BobbyLore.idleSecondsThreshold() * 20;
    public static final int BED_RADIUS = 10;
    public static final double SHIP_BED_RADIUS = 16.0;
    private static final double LEASH = 40.0;
    private static final long BOUND_SAY_COOLDOWN_TICKS = 6000L;

    private static final class PlayerState {
        double lx = Double.NaN;
        double ly;
        double lz;
        int idle;
        long lastTick = -1;
        long lastScan = -1000L;
        long lastThreatScan;
        long lastBoundSay = -100000L;
        @Nullable BlockPos bed;
        @Nullable UUID bobby;
    }

    private static final Map<UUID, PlayerState> STATES = new ConcurrentHashMap<>();
    private static volatile BiConsumer<ServerPlayer, String> sayHook;

    private BobbyManager() {}

    // ------------------------------------------------------------------------------------------------ queries

    public static int idleTicks(UUID player) {
        PlayerState st = STATES.get(player);
        return st == null ? 0 : st.idle;
    }

    @Nullable
    public static BlockPos bedOf(ServerPlayer player) {
        PlayerState st = STATES.get(player.getUUID());
        return st == null ? null : st.bed;
    }

    @Nullable
    public static BobbyHoloEntity bobbyOf(ServerPlayer player) {
        PlayerState st = STATES.get(player.getUUID());
        if (st == null || st.bobby == null) {
            return null;
        }
        Entity e = player.serverLevel().getEntity(st.bobby);
        return e instanceof BobbyHoloEntity b && b.isAlive() ? b : null;
    }

    /** What WORLD_VIEW tells the brain about Bobby. */
    public static Map<String, Object> status(ServerPlayer player) {
        BobbyHoloEntity b = bobbyOf(player);
        BlockPos bed = bedOf(player);
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("bed", bed == null ? null : new int[]{bed.getX(), bed.getY(), bed.getZ()});
        m.put("out", b != null);
        m.put("form", b == null ? null : b.getForm().name());
        return m;
    }

    // ------------------------------------------------------------------------------------------------ Cora speaks

    /** Cora's line for a trigger (player_idle_comfort, player_attacked_guardian, play_fetch, or "bound" / "calm"), in chat and, when voice is on, aloud. */
    public static void say(ServerPlayer player, String trigger, RandomSource random) {
        String line;
        String emotion;
        switch (trigger) {
            case "bound" -> {
                line = "I've linked this Holo Dog Bed as Bobby's home, Nick. He'll come out when you stand still for a bit.";
                emotion = "affectionate_warmth";
            }
            case "calm" -> {
                line = "All clear. Bobby is back to his little Papillon self.";
                emotion = "affectionate_warmth";
            }
            default -> {
                List<String> lines = BobbyLore.lines(trigger);
                if (lines.isEmpty()) {
                    return;
                }
                line = lines.get(random.nextInt(lines.size()));
                emotion = BobbyLore.emotion(trigger);
            }
        }
        BiConsumer<ServerPlayer, String> hook = sayHook;
        if (hook != null) {
            hook.accept(player, line);
            return;
        }
        player.sendSystemMessage(Component.literal("[Cora] " + line));
        if (CoraMuleBridge.isVoiceOn(player.getUUID())) {
            CoraAgentLoop.speakAsync(line, emotion.contains("fierce") ? "ALERT_WARNING" : "IDLE_SMILE");
        }
    }

    // ------------------------------------------------------------------------------------------------ the beds

    /** The nearest Holo Dog Bed to the player: a block in the world, or one in a nearby ship's block grid (returned as its world position). */
    @Nullable
    public static BlockPos findBed(ServerLevel level, ServerPlayer player) {
        BlockPos center = player.blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(center.offset(-BED_RADIUS, -4, -BED_RADIUS), center.offset(BED_RADIUS, 5, BED_RADIUS))) {
            if (level.getBlockState(p).is(CoraRegistry.HOLO_DOG_BED.get())) {
                double d = p.distSqr(center);
                if (d < bestDist) {
                    bestDist = d;
                    best = p.immutable();
                }
            }
        }
        if (best != null) {
            return best;
        }
        for (AirshipEntity ship : level.getEntitiesOfClass(AirshipEntity.class, player.getBoundingBox().inflate(48.0))) {
            for (AirshipEntity.VoxelEntry v : ship.getVoxels()) {
                if (!v.state().is(CoraRegistry.HOLO_DOG_BED.get())) {
                    continue;
                }
                BlockPos world = shipToWorld(ship, v.dx(), v.dy(), v.dz());
                double d = world.distSqr(center);
                if (d < SHIP_BED_RADIUS * SHIP_BED_RADIUS && d < bestDist) {
                    bestDist = d;
                    best = world;
                }
            }
        }
        return best;
    }

    /** A ship-local voxel offset (helm at the origin, bow = -Z) turned by the ship's yaw into a world position. */
    public static BlockPos shipToWorld(AirshipEntity ship, int dx, int dy, int dz) {
        double yaw = Math.toRadians(ship.getYRot());
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return BlockPos.containing(ship.getX() + dx * cos - dz * sin, ship.getY() + dy, ship.getZ() + dx * sin + dz * cos);
    }

    /** A bed was just placed by a player: Cora binds it at once. */
    public static void onBedPlaced(ServerPlayer player, BlockPos pos) {
        PlayerState st = STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState());
        boolean first = st.bed == null;
        st.bed = pos.immutable();
        if (first) {
            st.lastBoundSay = player.serverLevel().getGameTime();
            say(player, "bound", player.getRandom());
        }
    }

    // ------------------------------------------------------------------------------------------------ the tick

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
            try {
                tickPlayer(player);
            } catch (RuntimeException e) {
                AirshipMod.LOGGER.warn("Bobby's tick failed for {}", player.getGameProfile().getName(), e);
            }
        }
    }

    /** One game tick of one player (once per game tick however often it is called). */
    public static void tickPlayer(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        long now = level.getGameTime();
        PlayerState st = STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState());
        if (st.lastTick == now) {
            return;
        }
        st.lastTick = now;

        double dx = player.getX() - st.lx;
        double dy = player.getY() - st.ly;
        double dz = player.getZ() - st.lz;
        st.idle = Double.isNaN(st.lx) || dx * dx + dy * dy + dz * dz > 0.0009 ? 0 : st.idle + 1;
        st.lx = player.getX();
        st.ly = player.getY();
        st.lz = player.getZ();

        if (now - st.lastScan >= 20) {
            st.lastScan = now;
            BlockPos found = findBed(level, player);
            if (found != null && st.bed == null) {
                st.bed = found;
                if (now - st.lastBoundSay > BOUND_SAY_COOLDOWN_TICKS) {          // walking away and back is not a new bed: do not repeat the speech every time
                    st.lastBoundSay = now;
                    say(player, "bound", level.random);
                }
            } else if (found != null) {
                st.bed = found;                                  // a bed on a moving ship follows the ship
            } else {
                st.bed = null;
            }
        }

        BobbyHoloEntity bobby = bobbyOf(player);
        if (st.bed == null) {
            if (bobby != null) {
                dismiss(bobby);                                  // the pad is gone: so is the projection
            }
            return;
        }
        if (bobby != null && player.distanceToSqr(st.bed.getX() + 0.5, st.bed.getY(), st.bed.getZ() + 0.5) > LEASH * LEASH) {
            dismiss(bobby);                                      // out of the emitter's reach
            return;
        }
        if (now - st.lastThreatScan >= 10) {
            st.lastThreatScan = now;
            Monster threat = level.getEntitiesOfClass(Monster.class, player.getBoundingBox().inflate(BobbyHoloEntity.THREAT_RANGE), m -> m.isAlive() && m.getTarget() == player)
                    .stream().findFirst().orElse(null);
            if (threat != null && (bobby == null || bobby.getForm() != BobbyHoloEntity.Form.GUARDIAN_WOLF)) {
                guard(player, st, threat, level);
                return;
            }
            if (threat != null) {
                return;
            }
        }
        if (bobby == null && st.idle >= IDLE_TICKS) {
            spawn(player, st, level);
            say(player, "player_idle_comfort", level.random);
        }
    }

    private static BobbyHoloEntity spawn(ServerPlayer player, PlayerState st, ServerLevel level) {
        BobbyHoloEntity bobby = com.nkaralus.airship.cora.CoraRegistry.BOBBY.get().create(level);
        bobby.placeOn(st.bed);
        bobby.bind(player);
        level.addFreshEntity(bobby);
        st.bobby = bobby.getUUID();
        return bobby;
    }

    /** Deploys Bobby from the bed (test and command hook). */
    @Nullable
    public static BobbyHoloEntity deploy(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        PlayerState st = STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState());
        if (st.bed == null) {
            return null;
        }
        BobbyHoloEntity existing = bobbyOf(player);
        return existing != null ? existing : spawn(player, st, level);
    }

    /** "Cora, defend this area": Bobby (out of the Holo Dog Bed if need be) becomes the Guardian Robot Wolf and holds {@code post}. One honest line back. */
    public static String defendArea(ServerPlayer player, BlockPos post, double radius) {
        BobbyHoloEntity bobby = deploy(player);
        if (bobby == null) {
            return "Blocked: Bobby sleeps in a Holo Dog Bed and there is none within " + BED_RADIUS + " blocks of you; craft and place one (it is in the Airships tab), then ask me again";
        }
        bobby.startSentry(post, radius);
        bobby.moveTo(post.getX() + 0.5, post.getY(), post.getZ() + 0.5, bobby.getYRot(), 0.0f);
        return "Bobby is on guard at " + post.toShortString() + " as the Guardian Robot Wolf (radius " + (int) Math.max(4.0, Math.min(48.0, radius)) + ")";
    }

    /** "Cora, have Bobby attack the wolf": Bobby (out of his bed if need be) hunts the nearest creature of {@code type} within 24 blocks, never a player, a tamed pet or a holo companion. */
    public static String attackTarget(ServerPlayer player, String type) {
        BobbyHoloEntity bobby = deploy(player);
        if (bobby == null) {
            return "Blocked: Bobby sleeps in a Holo Dog Bed; put one within " + BED_RADIUS + " blocks of you first (see its recipe in the Airships tab)";
        }
        String want = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT).replace("minecraft:", "");
        LivingEntity target = player.serverLevel().getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(24.0), e -> {
                    if (!e.isAlive() || e == player || e instanceof Player || e instanceof BobbyHoloEntity || e instanceof CoraBotEntity || e instanceof CoraHologramEntity
                            || e instanceof net.minecraft.world.entity.decoration.ArmorStand || (e instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame())) {
                        return false;
                    }
                    String id = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
                    return want.isEmpty() ? e instanceof Enemy : id.equals(want);
                }).stream().min(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);
        if (target == null) {
            return "Blocked: I see no " + (want.isEmpty() ? "hostile creature" : want) + " within 24 blocks of you for Bobby to attack";
        }
        bobby.engage(target);
        return "Bobby is going after the " + net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getPath();
    }

    /** "Put Bobby back in his bed": the projection is dismissed (he comes out again when the player stands still). */
    public static String sendToBed(ServerPlayer player) {
        BobbyHoloEntity bobby = bobbyOf(player);
        if (bobby == null) {
            return "Blocked: Bobby is already in his bed";
        }
        bobby.stopSentry();
        dismiss(bobby);
        STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState()).idle = -BobbyManager.IDLE_TICKS;   // let him rest a while before he trots out again
        return "Bobby curls up in his Holo Dog Bed";
    }

    /** Ends Area Guard Mode; he trots back to the player and reverts once calm. */
    public static String standDown(ServerPlayer player) {
        BobbyHoloEntity bobby = bobbyOf(player);
        if (bobby == null || !bobby.isSentry()) {
            return "Blocked: Bobby is not guarding anything";
        }
        bobby.stopSentry();
        return "Bobby stands down and comes back to you";
    }

    private static void dismiss(BobbyHoloEntity bobby) {
        if (bobby.level() instanceof ServerLevel server) {
            server.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK, bobby.getX(), bobby.getY() + 0.3, bobby.getZ(), 10, 0.2, 0.2, 0.2, 0.05);
        }
        bobby.discard();
    }

    private static void guard(ServerPlayer player, PlayerState st, LivingEntity attacker, ServerLevel level) {
        say(player, "player_attacked_guardian", level.random);
        BobbyHoloEntity bobby = bobbyOf(player);
        if (bobby == null) {
            bobby = spawn(player, st, level);
        }
        bobby.engage(attacker);
    }

    // ------------------------------------------------------------------------------------------------ damage

    @SubscribeEvent
    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || event.isCanceled()) {
            return;
        }
        onPlayerAttacked(player, event.getSource().getEntity());
    }

    /** The player took damage from {@code source}: a hostile creature makes Cora call out and Bobby shift into the Guardian Robot Wolf (needs a Holo Dog Bed). */
    public static void onPlayerAttacked(ServerPlayer player, @Nullable Entity source) {
        if (!(source instanceof LivingEntity attacker) || attacker == player || attacker instanceof BobbyHoloEntity
                || attacker instanceof ServerPlayer || !(attacker instanceof Enemy || attacker instanceof Mob)) {
            return;
        }
        PlayerState st = STATES.get(player.getUUID());
        ServerLevel level = player.serverLevel();
        if (st == null) {
            st = STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState());
        }
        if (st.bed == null) {
            st.bed = findBed(level, player);                     // the bed counts even before the first scan
        }
        if (st.bed == null) {
            return;
        }
        guard(player, st, attacker, level);
    }

    // ------------------------------------------------------------------------------------------------ Mule RAG

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        if (!"off".equals(System.getProperty("forge.cora.rag.post")) && BobbyLore.loaded()) {
            CoraMuleBridge.postMind(BobbyLore.ragPayload());    // Bobby's memory goes into Mule RAG (channel bobby_memory); false when Mule is down, which is fine
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        STATES.clear();
    }

    // ------------------------------------------------------------------------------------------------ tests

    public static void setSayHookForTest(@Nullable BiConsumer<ServerPlayer, String> hook) {
        sayHook = hook;
    }

    public static void resetForTest() {
        STATES.clear();
        sayHook = null;
    }
}
