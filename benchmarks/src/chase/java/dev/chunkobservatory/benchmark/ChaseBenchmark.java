package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = "chunkobservatory")
public final class ChaseBenchmark {
    private static final boolean DISTANCE_TRACE = "reaction-distance".equals(System.getenv("OBS_CHASE_SUITE"));
    private static final boolean RESPONSIVE = "responsive".equals(System.getenv("OBS_CHASE_SUITE"));
    private static final boolean RESPONSIVE_STANDARD = "responsive-standard".equals(System.getenv("OBS_CHASE_SUITE"));
    private static final boolean REACTION = RESPONSIVE || DISTANCE_TRACE || "reaction".equals(System.getenv("OBS_CHASE_SUITE"));
    private static final it.unimi.dsi.fastutil.ints.IntOpenHashSet previouslyNear =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    private static final long[] nearGaps = new long[321];
    private static final long[] farGaps = new long[321];
    private static final int[] COUNTS = REACTION ? new int[]{1000} : new int[]{10, 50, 100, 250, 500, 1000};
    private static final java.util.Map<Pig, Integer> danger = new java.util.IdentityHashMap<>();
    private static final long[] reactions = new long[201];
    private static int issued;
    private static final int WARMUP = 120;
    private static final int SAMPLES = 200;
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "chase_benchmark");
    // Keep this fixture source-compatible with 2.1.2 for matched runs.
    private static final Observatory.Settings SETTINGS = new Observatory.Settings(4, RESPONSIVE || RESPONSIVE_STANDARD ? 10 : 24, 32, true, true, false);
    private static final ArrayList<Pig> mobs = new ArrayList<>();
    private static final long[] ticks = new long[SAMPLES];
    private static final long[] agentTimes = new long[SAMPLES];
    private static Observatory api;
    private static ServerLevel level;
    private static BlockPos origin;
    private static boolean managed;
    private static boolean running;
    private static int pass;
    private static int phaseTick;
    private static long started;
    private static long callbacks;
    private static long deferred;
    private static long sightings;
    private static long movement;
    private static long arrivals;
    private static final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap lastDecisions =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    private static final long[] decisionGaps = new long[WARMUP + SAMPLES + 1];

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        var server = event.getServer();
        api = Observatory.get(server);
        level = server.overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_MAX_ENTITY_CRAMMING).set(0, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.setDayTime(6000);
        origin = level.getSharedSpawnPos().above(16);
        for (int z = -11; z <= 11; z++) {
            for (int x = -15; x <= 15; x++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            }
            if (Math.abs(z) > 3) {
                for (int y = 0; y < 3; y++) {
                    level.setBlockAndUpdate(origin.offset(0, y, z), Blocks.STONE.defaultBlockState());
                }
            }
        }
        server.tickRateManager().setTickRate(60);
        System.out.println("OBS_CHASE waiting for ObservatoryOne and ObservatoryTwo");
    }

    private static Pig probe;
    private static Observatory.Agent probeAgent;
    private static int probeCalls;
    private static long probeStart;
    private static long firstDecision;
    private static long externalWake;
    private static boolean occlusionPassed;

    private static boolean verifyRuntime() {
        long now = level.getGameTime();
        if (probe == null) {
            var hidden = level.players().stream().filter(p -> p.getGameProfile().getName().equals("ObservatoryOne"))
                    .findFirst().orElseThrow();
            var visible = level.players().stream().filter(p -> p.getGameProfile().getName().equals("ObservatoryTwo"))
                    .findFirst().orElseThrow();
            var base = origin.offset(-10, 0, 0);
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(base.offset(2, y, 0), Blocks.STONE.defaultBlockState());
            }
            hidden.teleportTo(base.getX() + 4.5, base.getY(), base.getZ() + 0.5);
            visible.teleportTo(base.getX() + 3.5, base.getY(), base.getZ() + 5.5);
            probe = EntityType.PIG.create(level);
            probe.setNoAi(true);
            probe.moveTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5, -90, 0);
            probe.setYHeadRot(-90);
            level.addFreshEntity(probe);
            probeStart = now;
            probeAgent = api.attach(probe, ID, new Observatory.Settings(20, 20, 32, true, false, false), agent -> {
                probeCalls++;
                if (probeCalls == 1) {
                    firstDecision = agent.now();
                    occlusionPassed = agent.observed(visible.getUUID()) && !agent.observed(hidden.getUUID());
                    agent.wake();
                } else if (probeCalls == 2 && agent.now() != firstDecision + 1) {
                    throw new AssertionError("Internal wake missed its tick");
                } else if (probeCalls == 3 && agent.now() != externalWake + 1) {
                    throw new AssertionError("External wake missed its tick");
                }
                return Cognition.Status.RUNNING;
            });
            return false;
        }
        if (now - probeStart > 30 || (probeCalls > 0 && !occlusionPassed)) {
            throw new AssertionError("Vision or scheduling regression, callbacks=" + probeCalls);
        }
        if (probeCalls == 2 && externalWake == 0) {
            externalWake = now;
            probeAgent.wake();
        }
        if (probeCalls < 3) {
            return false;
        }
        probeAgent.detach();
        probe.discard();
        for (int y = 0; y < 3; y++) {
            level.setBlockAndUpdate(origin.offset(-8, y, 0), Blocks.AIR.defaultBlockState());
        }
        System.out.println("OBS_RUNTIME PASS occluded-nearest visible-alternate internal-wake external-wake");
        return true;
    }

    private static void prepare() {
        for (Pig pig : mobs) {
            pig.discard();
        }
        mobs.clear();
        for (int index = 0; index < COUNTS[pass]; index++) {
            var pig = EntityType.PIG.create(level);
            if (REACTION) pig.setUUID(new java.util.UUID(731042, index + 1));
            double x = origin.getX() - 11 + (index / 20 % 10) * 0.5;
            double z = origin.getZ() - 8 + (index % 20) * 0.8;
            pig.moveTo(x, origin.getY(), z, -90, 0);
            pig.goalSelector.removeAllGoals(goal -> true);
            pig.targetSelector.removeAllGoals(goal -> true);
            pig.setPersistenceRequired();
            pig.setInvulnerable(true);
            if (!level.addFreshEntity(pig)) {
                throw new IllegalStateException("Could not create chase entity");
            }
            mobs.add(pig);
            if (managed) {
                api.attach(pig, ID, SETTINGS, ChaseBenchmark::pursue);
            }
        }
        phaseTick = 0;
        lastDecisions.clear();
        Arrays.fill(decisionGaps, 0);
        callbacks = 0;
        sightings = 0;
        movement = 0;
        arrivals = 0;
        deferred = api.stats().deferredTicks();
    }

    private static Cognition.Status pursue(Observatory.Agent agent) {
        long previous = lastDecisions.put(agent.mob().getId(), agent.now());
        if (previous > 0 && phaseTick >= WARMUP) {
            int gap = Math.toIntExact(agent.now() - previous);
            decisionGaps[gap]++;
        }
        if (DISTANCE_TRACE) {
            int id = agent.mob().getId();
            if (previous > 0 && phaseTick >= WARMUP) {
                var histogram = previouslyNear.contains(id) ? nearGaps : farGaps;
                histogram[Math.toIntExact(agent.now() - previous)]++;
            }
            var eye = agent.mob().getEyePosition();
            boolean near = false;
            for (var player : level.players()) {
                if (player.isAlive() && !player.isSpectator()
                        && eye.distanceToSqr(player.getEyePosition()) <= SETTINGS.range() * SETTINGS.range()) {
                    near = true;
                    break;
                }
            }
            if (near) previouslyNear.add(id);
            else previouslyNear.remove(id);
        }
        Integer alarm = danger.remove(agent.mob());
        if (alarm != null) {
            agent.movement().stop();
            reactions[phaseTick - alarm]++;
            return Cognition.Status.RUNNING;
        }
        var clue = agent.evidence().snapshot(agent.now()).stream()
                .max(Comparator.comparingDouble(observation -> observation.confidence(agent.now()))).orElse(null);
        if (clue != null && clue.confidence(agent.now()) >= 0.15) {
            agent.mob().getLookControl().setLookAt(clue.position().x, clue.position().y + 1.0, clue.position().z);
            agent.movement().moveTo(BlockPos.containing(clue.position()), RouteSearch.Mode.GROUND, 1.2);
            if (phaseTick >= WARMUP) {
                if (agent.observed(clue.subject())) {
                    sightings++;
                }
                switch (agent.movement().state()) {
                    case MOVING -> movement++;
                    case ARRIVED -> arrivals++;
                    default -> {}
                }
            }
        }
        return Cognition.Status.RUNNING;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        started = System.nanoTime();
        if (!running || phaseTick % 32 != 0) {
            return;
        }
        if (REACTION && managed && phaseTick >= WARMUP && phaseTick < WARMUP + SAMPLES - 16) {
            for (int i = 0; i < 32; i++) {
                Pig pig = mobs.get((phaseTick * 7 + i * 17) % mobs.size());
                if (danger.putIfAbsent(pig, phaseTick) == null) {
                    issued++;
                    api.agent(pig).wake();
                }
            }
        }
        for (ServerPlayer player : level.players()) {
            boolean first = player.getGameProfile().getName().equals("ObservatoryOne");
            int x = phaseTick % 64 < 32 ? 4 : 9;
            int z = first ? 2 : -2;
            player.teleportTo(origin.getX() + x + 0.5, origin.getY(), origin.getZ() + z + 0.5);
            api.signal(level, player.getUUID(), player.position(), Evidence.Sense.HEARING, 24);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (api == null) {
            return;
        }
        long elapsed = System.nanoTime() - started;
        if (!running) {
            if (level.players().stream().filter(player -> player.getGameProfile().getName().startsWith("Observatory")).count() != 2) {
                return;
            }
            if (!verifyRuntime()) {
                return;
            }
            running = true;
            prepare();
            System.out.println("OBS_CHASE count,managed,tick_mean_ms,tick_median_ms,tick_p95_ms,tick_p99_ms,ai_mean_ms,ai_median_ms,ai_p95_ms,ai_p99_ms,callbacks,deferred_ticks,sightings,moving_callbacks,arrived_callbacks,decision_gap_p95_ticks,decision_gap_p99_ticks,agents_with_decision");
            return;
        }
        if (level.players().size() != 2) {
            throw new IllegalStateException("Chase benchmark requires its two connected clients");
        }
        int index = phaseTick++ - WARMUP;
        if (index < 0) {
            return;
        }
        var stats = api.stats();
        if (index == 0) {
            deferred = stats.deferredTicks();
        }
        ticks[index] = elapsed;
        agentTimes[index] = stats.nanos();
        callbacks += stats.callbacks();
        if (index == SAMPLES - 1) {
            System.out.printf(Locale.ROOT, "OBS_CHASE %d,%s,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d%n", COUNTS[pass], managed,
                    summarize(ticks), summarize(agentTimes), callbacks, stats.deferredTicks() - deferred,
                    sightings, movement, arrivals, gapPercentile(95), gapPercentile(99), lastDecisions.size());
            if (managed && ++pass == COUNTS.length) {
                if (REACTION) {
                    if (DISTANCE_TRACE) {
                        System.out.println("OBS_DISTANCE class,intervals,p95_ticks,p99_ticks");
                        System.out.printf("OBS_DISTANCE near,%d,%d,%d%n", Arrays.stream(nearGaps).sum(),
                                percentile(nearGaps, 95), percentile(nearGaps, 99));
                        System.out.printf("OBS_DISTANCE far,%d,%d,%d%n", Arrays.stream(farGaps).sum(),
                                percentile(farGaps, 95), percentile(farGaps, 99));
                    }
                    System.out.printf("OBS_REACTION issued,handled,pending,p95_ticks,p99_ticks%n");
                    System.out.printf("OBS_REACTION %d,%d,%d,%d,%d%n", issued, Arrays.stream(reactions).sum(),
                            danger.size(), percentile(reactions, 95), percentile(reactions, 99));
                }
                mobs.forEach(Pig::discard);
                api = null;
                running = false;
                event.getServer().halt(false);
                return;
            }
            managed = !managed;
            prepare();
        }
    }

    private static int gapPercentile(int percentile) {
        return percentile(decisionGaps, percentile);
    }

    private static int percentile(long[] histogram, int percentile) {
        long threshold = (Arrays.stream(histogram).sum() * percentile + 99) / 100;
        long count = 0;
        for (int gap = 0; gap < histogram.length; gap++) {
            count += histogram[gap];
            if (count >= threshold) {
                return gap;
            }
        }
        return 0;
    }

    private static String summarize(long[] samples) {
        Arrays.sort(samples);
        return String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f",
                Arrays.stream(samples).average().orElseThrow() / 1_000_000,
                (samples[SAMPLES / 2 - 1] + samples[SAMPLES / 2]) / 2_000_000.0,
                samples[(int) Math.ceil(SAMPLES * 0.95) - 1] / 1_000_000.0,
                samples[(int) Math.ceil(SAMPLES * 0.99) - 1] / 1_000_000.0);
    }
}
