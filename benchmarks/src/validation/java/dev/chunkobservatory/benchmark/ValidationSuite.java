package dev.chunkobservatory.benchmark;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import dev.chunkobservatory.api.SpatialMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dedicated-server validation for 2.2.0 (development only). Each check runs in the real server
 * and prints {@code OBS_VALIDATION name,pass,detail}. Phase {@code main} ends by saving a world with
 * a persistent agent; phase {@code restart} (same world, OBS_VALIDATION_PHASE=restart) verifies that
 * the agent's memory survived the restart.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class ValidationSuite {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "validation");
    private static final ResourceLocation SQUAD = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "validation_squad");
    private static final Path RESTART_FILE = Path.of("validation-restart.txt");
    private static final Observatory.Settings PERSISTENT = new Observatory.Settings(4, 24, 32, false, false, true);
    private static final Observatory.Settings IDLE = new Observatory.Settings(4, 24, 16, false, false, false);
    private static MinecraftServer server;
    private static ServerLevel level;
    private static Observatory api;
    private static BlockPos base;
    private static final List<Check> checks = new ArrayList<>();
    private static int index;
    private static int warmup = 40;
    private static int passed;
    private static int failed;

    private static final class SkipCheck extends RuntimeException {}

    /** One validation step; tick returns true when finished. */
    private abstract static class Check {
        final String name;
        int ticks;
        boolean failedStart;

        Check(String name) {
            this.name = name;
        }

        void start() {}

        abstract boolean tick();

        void report(boolean pass, String detail, Object... args) {
            if (pass) passed++; else failed++;
            System.out.printf(Locale.ROOT, "OBS_VALIDATION %s,%s,%s%n", name, pass, String.format(Locale.ROOT, detail, args).replace(',', ';'));
        }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        server = event.getServer();
        level = server.overworld();
        api = Observatory.get(server);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        var spawn = level.getSharedSpawnPos();
        base = new BlockPos((spawn.getX() >> 4 << 4) + 8, spawn.getY(), (spawn.getZ() >> 4 << 4) + 8);
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) {
                level.setChunkForced((base.getX() >> 4) + cx, (base.getZ() >> 4) + cz, true);
            }
        }
        String phase = System.getenv().getOrDefault("OBS_VALIDATION_PHASE", "main");
        System.out.println("OBS_VALIDATION check,pass,detail");
        if (phase.equals("restart")) {
            checks.add(new RestartLoad());
        } else {
            checks.add(new ThreadOwnership());
            checks.add(new QueueSaturation());
            checks.add(new Fairness());
            checks.add(new EntityRemoval());
            checks.add(new ChunkIsolation());
            checks.add(new Cancellation());
            checks.add(new PersistenceRoundTrip());
            checks.add(new LegacyFormat());
            checks.add(new RestartSave());
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void tick(ServerTickEvent.Post event) {
        if (api == null) {
            return;
        }
        if (warmup > 0) {
            if (--warmup == 0 && !checks.isEmpty()) {
                begin(checks.get(0));
            }
            return;
        }
        var check = checks.get(index);
        boolean done;
        try {
            if (check.failedStart) {
                throw new SkipCheck();
            }
            check.ticks++;
            done = check.tick();
        } catch (SkipCheck skipped) {
            done = true;
        } catch (RuntimeException failure) {
            check.report(false, "exception %s", failure);
            done = true;
        }
        if (!done) {
            return;
        }
        if (++index == checks.size()) {
            System.out.printf(Locale.ROOT, "OBS_VALIDATION_SUMMARY passed=%d,failed=%d%n", passed, failed);
            api = null;
            event.getServer().halt(false);
            return;
        }
        begin(checks.get(index));
    }

    private static void begin(Check check) {
        try {
            check.start();
        } catch (RuntimeException failure) {
            check.report(false, "exception in start %s", failure);
            check.failedStart = true;
        }
    }

    private static Mob spawn(EntityType<? extends Mob> type, BlockPos pos) {
        var mob = type.create(level);
        mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        mob.setPersistenceRequired();
        mob.setSilent(true);
        mob.setInvulnerable(true);
        mob.targetSelector.removeAllGoals(goal -> true);
        mob.goalSelector.removeAllGoals(goal -> true);
        if (!level.addFreshEntity(mob)) {
            throw new IllegalStateException("Could not add validation mob");
        }
        return mob;
    }

    private static Cognition.Action<Observatory.Agent> idle() {
        return agent -> Cognition.Status.RUNNING;
    }

    // ------------------------------------------------------------------ checks

    /** Runtime and agent state are confined to the server thread. */
    private static final class ThreadOwnership extends Check {
        ThreadOwnership() { super("thread_ownership"); }

        @Override boolean tick() {
            var mob = spawn(EntityType.PIG, base);
            var agent = api.attach(mob, ID, IDLE, idle());
            var errors = new AtomicReference<String>("");
            var worker = new Thread(() -> {
                int refused = 0;
                try { api.stats(); } catch (IllegalStateException expected) { refused++; }
                try { api.metrics(); } catch (IllegalStateException expected) { refused++; }
                try { agent.memory(); } catch (IllegalStateException expected) { refused++; }
                try { agent.squad(SQUAD); } catch (IllegalStateException expected) { refused++; }
                try { agent.engage(10); } catch (IllegalStateException expected) { refused++; }
                errors.set(Integer.toString(refused));
            }, "validation-foreign");
            worker.start();
            try {
                worker.join(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            agent.detach();
            mob.discard();
            report("5".equals(errors.get()), "refused %s/5 foreign-thread calls", errors.get());
            return true;
        }
    }

    /** The path worker queue is bounded; excess requests are rejected, never queued without limit. */
    private static final class QueueSaturation extends Check {
        final List<CompletableFuture<Observatory.Route>> futures = new ArrayList<>();
        long rejectedBefore;
        int maxQueue;

        QueueSaturation() { super("queue_saturation"); }

        @Override void start() {
            rejectedBefore = api.stats().rejectedRoutes();
            byte[] costs = new byte[96 * 96];
            java.util.Arrays.fill(costs, (byte) 1);
            for (int z = 0; z < 96; z++) costs[z * 96 + 95] = 0; // Unreachable column: every search exhausts its limit.
            var grid = new RouteSearch.Grid(BlockPos.ZERO, 96, 1, 96, costs);
            for (int i = 0; i < 64; i++) {
                futures.add(api.path(grid, RouteSearch.Mode.FLY, BlockPos.ZERO, new BlockPos(95, 0, 95), 16_384));
                maxQueue = Math.max(maxQueue, api.stats().queuedRoutes());
            }
        }

        @Override boolean tick() {
            maxQueue = Math.max(maxQueue, api.stats().queuedRoutes());
            boolean done = futures.stream().allMatch(CompletableFuture::isDone);
            if (!done && ticks < 1200) {
                return false;
            }
            long rejected = api.stats().rejectedRoutes() - rejectedBefore;
            long completed = futures.stream().filter(f -> !f.isCompletedExceptionally()).count();
            report(done && rejected > 0 && maxQueue <= 16 && api.stats().queuedRoutes() == 0,
                    "submitted 64 rejected %d completed %d max queue %d drained %s after %d ticks",
                    rejected, completed, maxQueue, done, ticks);
            return true;
        }
    }

    /**
     * Overload: 600 agents whose decisions cost ~40 us against a 0.5 ms / 64 callback budget. Every
     * agent must still decide (no starvation), the scheduler must enter degraded mode, engaged agents
     * must decide more often than idle ones, and degradation must end once the load is removed.
     */
    private static final class Fairness extends Check {
        static final int AGENTS = 600;
        static final int ENGAGED = 30;
        final Map<Observatory.Agent, int[]> decisions = new HashMap<>();
        final List<Mob> mobs = new ArrayList<>();
        Observatory.Limits original;
        boolean heavy = true;
        boolean sawDegraded;
        long recoveredAt = -1;
        int heavyTicks;
        long decisionsBefore;

        Fairness() { super("fairness_overload"); }

        @Override void start() {
            original = api.limits();
            // Degradation is opt-in since 2.2.0; this check verifies it when enabled, and that it is off by default.
            if (api.degradation()) throw new IllegalStateException("Degradation must be off by default");
            api.degradation(true);
            api.limits(new Observatory.Limits(500_000, 64));
            decisionsBefore = api.metrics().decisions();
            for (int i = 0; i < AGENTS; i++) {
                var mob = spawn(EntityType.CHICKEN, base.offset(-30 + (i % 30) * 2, 0, -30 + (i / 30) * 3));
                mob.setNoAi(true);
                int[] count = new int[1];
                var agent = api.attach(mob, ID, IDLE, current -> {
                    count[0]++;
                    if (heavy) {
                        long end = System.nanoTime() + 40_000;
                        while (System.nanoTime() < end) Thread.onSpinWait();
                    }
                    return Cognition.Status.RUNNING;
                });
                if (i < ENGAGED) {
                    agent.engage(12_000);
                }
                decisions.put(agent, count);
                mobs.add(mob);
            }
        }

        @Override boolean tick() {
            var metrics = api.metrics();
            sawDegraded |= metrics.degraded();
            if (heavy && ticks >= 400) {
                heavy = false;
                heavyTicks = ticks;
            }
            if (!heavy && recoveredAt < 0 && !metrics.degraded()) {
                recoveredAt = ticks;
            }
            if (heavy || (recoveredAt < 0 && ticks < 1400)) {
                return false;
            }
            int starved = 0;
            int min = Integer.MAX_VALUE;
            long engagedSum = 0, idleSum = 0;
            int engagedCount = 0;
            for (int i = 0; i < mobs.size(); i++) {
                int count = decisions.get(api.agent(mobs.get(i)))[0];
                min = Math.min(min, count);
                if (count == 0) starved++;
                if (i < ENGAGED) { engagedSum += count; engagedCount++; } else idleSum += count;
            }
            double engagedMean = engagedSum / (double) Math.max(1, engagedCount);
            double idleMean = idleSum / (double) Math.max(1, AGENTS - engagedCount);
            var metrics2 = api.metrics();
            long[] histogram = metrics2.latenessHistogram();
            report(starved == 0 && sawDegraded && recoveredAt >= 0 && engagedMean > idleMean,
                    "starved %d min decisions %d engaged mean %.1f idle mean %.1f degraded seen %s degraded ticks %d"
                            + " recovered %d ticks after load removal max lateness %d late serves %d decisions %d hist %s",
                    starved, min, engagedMean, idleMean, sawDegraded, metrics2.degradedTicks(),
                    recoveredAt - heavyTicks, metrics2.maxLateness(), metrics2.lateServes(),
                    metrics2.decisions() - decisionsBefore, java.util.Arrays.toString(histogram));
            for (var mob : mobs) {
                mob.discard();
            }
            api.limits(original);
            api.degradation(false);
            return true;
        }
    }

    /** Removing an entity detaches its agent and drops its squad membership. */
    private static final class EntityRemoval extends Check {
        Mob mob;
        Observatory.Agent agent;
        boolean stopped;

        EntityRemoval() { super("entity_removal"); }

        @Override void start() {
            mob = spawn(EntityType.ZOMBIE, base.offset(4, 0, 4));
            agent = api.attach(mob, ID, IDLE, new Cognition.Action<>() {
                @Override public Cognition.Status tick(Observatory.Agent context) { return Cognition.Status.RUNNING; }
                @Override public void stop(Observatory.Agent context) { stopped = true; }
            });
            agent.squad(SQUAD);
            agent.memory().remember(SpatialMemory.Kind.VISITED, level.dimension(), base, SpatialMemory.Source.PERCEIVED, 1,
                    level.getGameTime(), 100);
        }

        @Override boolean tick() {
            if (ticks == 2) {
                mob.discard();
                return false;
            }
            if (ticks < 6) {
                return false;
            }
            int members = api.squad(level, SQUAD).members();
            report(api.agent(mob) == null && stopped && members == 0,
                    "agent detached %s program stopped %s squad members %d", api.agent(mob) == null, stopped, members);
            return true;
        }
    }

    /** Navigation toward unloaded terrain fails cleanly and loads no chunk. */
    private static final class ChunkIsolation extends Check {
        Mob mob;
        Observatory.Agent agent;
        BlockPos goal;
        int loadedBefore;
        BlockPos remote;

        ChunkIsolation() { super("chunk_isolation"); }

        @Override void start() {
            remote = new BlockPos(base.getX() + 4096, base.getY(), base.getZ());
            level.setChunkForced(remote.getX() >> 4, remote.getZ() >> 4, true);
            for (int x = -8; x <= 8; x++) for (int z = -8; z <= 8; z++) {
                level.setBlock(remote.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
            }
            goal = remote.offset(40, 0, 0);
            mob = spawn(EntityType.ZOMBIE, remote);
            loadedBefore = level.getChunkSource().getLoadedChunksCount();
            agent = api.attach(mob, ID, IDLE, current -> {
                current.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                return Cognition.Status.RUNNING;
            });
        }

        @Override boolean tick() {
            if (ticks < 200 && agent.movement().state() != Movement.State.BLOCKED) {
                return false;
            }
            var failure = agent.movement().failure();
            boolean goalLoaded = level.hasChunk(goal.getX() >> 4, goal.getZ() >> 4);
            int loadedAfter = level.getChunkSource().getLoadedChunksCount();
            double moved = mob.position().distanceTo(Vec3.atBottomCenterOf(remote));
            report(!goalLoaded && loadedAfter <= loadedBefore && moved < 16.5,
                    "state %s failure %s goal chunk loaded %s loaded chunks %d -> %d moved %.2f",
                    agent.movement().state(), failure, goalLoaded, loadedBefore, loadedAfter, moved);
            agent.detach();
            mob.discard();
            level.setChunkForced(remote.getX() >> 4, remote.getZ() >> 4, false);
            return true;
        }
    }

    /** stop() cancels a route: the driver is idle and the mob stops moving. */
    private static final class Cancellation extends Check {
        Mob mob;
        Observatory.Agent agent;
        Vec3 stoppedAt;
        boolean go = true;

        Cancellation() { super("route_cancellation"); }

        @Override void start() {
            for (int x = -2; x <= 24; x++) for (int z = -2; z <= 2; z++) {
                level.setBlock(base.offset(x - 16, -1, z + 20), Blocks.STONE.defaultBlockState(), 2);
            }
            mob = spawn(EntityType.ZOMBIE, base.offset(-16, 0, 20));
            agent = api.attach(mob, ID, new Observatory.Settings(1, 1, 16, false, false, false), current -> {
                if (go) current.movement().moveTo(base.offset(6, 0, 20), RouteSearch.Mode.GROUND, 1.0);
                return Cognition.Status.RUNNING;
            });
        }

        @Override boolean tick() {
            if (ticks == 15) {
                go = false;
                agent.movement().stop();
                return false;
            }
            if (ticks == 25) {
                stoppedAt = mob.position();
                return false;
            }
            if (ticks < 65) {
                return false;
            }
            double drift = mob.position().distanceTo(stoppedAt);
            double progress = mob.position().distanceTo(Vec3.atBottomCenterOf(base.offset(-16, 0, 20)));
            report(agent.movement().state() == Movement.State.IDLE && drift < 0.05 && progress > 0.5,
                    "state %s progress before stop %.2f drift after stop %.3f", agent.movement().state(), progress, drift);
            agent.detach();
            mob.discard();
            return true;
        }
    }

    private static void seed(Observatory.Agent agent, UUID subject) {
        long now = level.getGameTime();
        agent.memory().remember(SpatialMemory.Kind.SAFE, level.dimension(), base.offset(3, 0, 3), SpatialMemory.Source.LEARNED,
                0.7, now, 120_000);
        agent.memory().remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, level.dimension(), base.offset(9, 0, 1), subject,
                SpatialMemory.Source.PERCEIVED, 0.9, now, 120_000);
        for (int i = 0; i < 6; i++) {
            agent.adaptation().record("flank", false, now);
        }
        agent.evidence().remember(new Evidence.Observation(subject, Evidence.Sense.HEARING, Vec3.atCenterOf(base), Vec3.ZERO,
                now, 72_000, 0.8));
    }

    private static String verify(Observatory.Agent agent, UUID subject) {
        long now = level.getGameTime();
        var safe = agent.memory().nearest(SpatialMemory.Kind.SAFE, level.dimension(), base, now, 0.01);
        var last = agent.memory().lastKnown(subject, level.dimension(), now);
        double bias = agent.adaptation().bias("flank", now);
        var estimate = agent.evidence().estimate(subject, now);
        boolean ok = safe != null && safe.pos().equals(base.offset(3, 0, 3)) && last != null
                && last.pos().equals(base.offset(9, 0, 1)) && bias < -0.5 && estimate != null;
        return (ok ? "OK" : "BAD") + String.format(Locale.ROOT, " safe %s last %s flank bias %.3f estimate %s",
                safe == null ? null : safe.pos().toShortString(), last == null ? null : last.pos().toShortString(), bias,
                estimate == null ? null : estimate.knowledge());
    }

    /** Memory, adaptation and evidence survive entity serialization through the attachment. */
    private static final class PersistenceRoundTrip extends Check {
        PersistenceRoundTrip() { super("persistence_roundtrip"); }

        @Override boolean tick() {
            var subject = new UUID(7, 7);
            var mob = spawn(EntityType.ZOMBIE, base.offset(-6, 0, 6));
            var agent = api.attach(mob, ID, PERSISTENT, idle());
            seed(agent, subject);
            var tag = new CompoundTag();
            mob.saveWithoutId(tag);
            agent.detach();
            mob.discard();
            var attachment = tag.getCompound("neoforge:attachments").getCompound("chunkobservatory:memory");
            boolean legacyFields = attachment.contains("program") && attachment.contains("observations");
            boolean newFields = attachment.contains("places") && attachment.contains("adaptation");
            var copy = EntityType.ZOMBIE.create(level);
            copy.load(tag);
            copy.setUUID(UUID.randomUUID());
            level.addFreshEntity(copy);
            var restored = api.attach(copy, ID, PERSISTENT, idle());
            String result = verify(restored, subject);
            restored.detach();
            copy.discard();
            report(legacyFields && newFields && result.startsWith("OK"), "2.1.7 fields %s new lists %s %s",
                    legacyFields, newFields, result);
            return true;
        }
    }

    /** A memory attachment written by 2.1.7 (observations only) still loads; new lists start empty. */
    private static final class LegacyFormat extends Check {
        LegacyFormat() { super("legacy_2_1_7_format"); }

        @Override boolean tick() {
            var subject = new UUID(8, 8);
            var mob = spawn(EntityType.ZOMBIE, base.offset(-8, 0, 8));
            var tag = new CompoundTag();
            mob.saveWithoutId(tag);
            mob.discard();
            var evidence = new Evidence();
            evidence.remember(new Evidence.Observation(subject, Evidence.Sense.VISION, Vec3.atCenterOf(base), Vec3.ZERO,
                    level.getGameTime(), 6000, 0.9));
            var legacy = new CompoundTag();
            legacy.putString("program", ID.toString());
            legacy.putString("dimension", Level.OVERWORLD.location().toString());
            legacy.put("observations", evidence.save(level.getGameTime()));
            var attachments = tag.getCompound("neoforge:attachments");
            attachments.put("chunkobservatory:memory", legacy);
            tag.put("neoforge:attachments", attachments);
            var copy = EntityType.ZOMBIE.create(level);
            copy.load(tag);
            copy.setUUID(UUID.randomUUID());
            level.addFreshEntity(copy);
            var agent = api.attach(copy, ID, PERSISTENT, idle());
            var estimate = agent.evidence().estimate(subject, level.getGameTime());
            int places = agent.memory().size();
            var saved = new CompoundTag();
            copy.saveWithoutId(saved);
            var written = saved.getCompound("neoforge:attachments").getCompound("chunkobservatory:memory");
            agent.detach();
            copy.discard();
            boolean readable = written.getString("program").equals(ID.toString())
                    && written.getList("observations", 10).size() == 1 && !written.contains("places");
            report(estimate != null && places == 0 && readable,
                    "legacy observation restored %s places %d rewritten tag keeps 2.1.7 layout %s keys %s",
                    estimate != null, places, readable, written.getAllKeys());
            return true;
        }
    }

    /** Phase main: leaves a persistent agent with memory in the saved world. */
    private static final class RestartSave extends Check {
        RestartSave() { super("restart_save"); }

        @Override boolean tick() {
            var mob = spawn(EntityType.ZOMBIE, base.offset(5, 0, -7));
            var agent = api.attach(mob, ID, PERSISTENT, idle());
            seed(agent, new UUID(9, 9));
            try {
                Files.writeString(RESTART_FILE, mob.getUUID().toString());
            } catch (java.io.IOException failure) {
                throw new IllegalStateException(failure);
            }
            report(true, "persistent agent %s left in world for the restart phase", mob.getUUID());
            return true;
        }
    }

    /** Phase restart: finds the saved agent and checks its memory after a full server restart. */
    private static final class RestartLoad extends Check {
        UUID id;

        RestartLoad() { super("world_restart"); }

        @Override void start() {
            try {
                id = UUID.fromString(Files.readString(RESTART_FILE).trim());
            } catch (java.io.IOException | IllegalArgumentException failure) {
                id = null;
            }
        }

        @Override boolean tick() {
            var entity = id == null ? null : level.getEntity(id);
            if (!(entity instanceof Mob mob)) {
                if (ticks < 400 && id != null) {
                    return false;
                }
                report(false, "saved agent %s not found after %d ticks", id, ticks);
                return true;
            }
            var agent = api.attach(mob, ID, PERSISTENT, idle());
            String result = verify(agent, new UUID(9, 9));
            agent.detach();
            report(result.startsWith("OK"), "found after %d ticks %s", ticks, result);
            return true;
        }
    }
}
