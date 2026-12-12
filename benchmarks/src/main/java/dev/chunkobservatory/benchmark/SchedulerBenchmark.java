package dev.chunkobservatory.benchmark;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Observatory;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = "chunkobservatory")
public final class SchedulerBenchmark {
    // OBS_BENCH_COUNTS, OBS_BENCH_WARMUP and OBS_BENCH_SAMPLES override the defaults used since 2.1.x.
    private static final int[] COUNTS = intList("OBS_BENCH_COUNTS", new int[]{10, 50, 100, 250, 500, 1000});
    private static final int WARMUP = intEnv("OBS_BENCH_WARMUP", 100);
    private static final int SAMPLES = intEnv("OBS_BENCH_SAMPLES", 200);
    private static final String RUN = System.getenv().getOrDefault("OBS_BENCH_RUN", "local");
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "benchmark");
    private static final Observatory.Settings SETTINGS = new Observatory.Settings(4, 24, 32, false, false, false);
    private static final ArrayList<Pig> mobs = new ArrayList<>();
    // The scheduler self-checks use their own three pigs, so a population of zero stays empty.
    private static final ArrayList<Pig> probes = new ArrayList<>();
    private static long maxTick;
    private static long cpuStart;
    private static long allocationStart;
    private static long gcCountStart;
    private static long gcTimeStart;
    private static final long[] ticks = new long[SAMPLES];
    private static final long[] agentTimes = new long[SAMPLES];
    private static Observatory api;
    private static ServerLevel level;
    private static BlockPos origin;
    private static boolean managed;
    private static int position;
    private static int phaseTick;
    private static long started;
    private static long callbacks;
    private static long deferred;
    private static Observatory.Limits ordinaryLimits;
    private static final int[] wakeCounts = new int[3];
    private static int wakeTicks;
    private static int mixedTicks;
    private static final int[] mixedCalls = new int[2];

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        var server = event.getServer();
        api = Observatory.get(server);
        level = server.overworld();
        level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_MAX_ENTITY_CRAMMING).set(0, server);
        origin = level.getSharedSpawnPos().above(32);
        server.tickRateManager().setTickRate(100);
        for (int i = 0; i < 3; i++) {
            probes.add(spawn(origin.getX() - 8 - i * 0.75, origin.getZ() - 8));
        }
        prepare();
        ordinaryLimits = api.limits();
        api.limits(new Observatory.Limits(10_000_000, 1));
        for (int i = 0; i < wakeCounts.length; i++) {
            int id = i;
            api.attach(probes.get(i), ID, new Observatory.Settings(1, 24, 16, false, false, false), agent -> {
                wakeCounts[id]++;
                agent.wake();
                return Cognition.Status.RUNNING;
            });
        }
        System.out.println("OBS_BENCH count,managed,tick_mean_ms,tick_median_ms,tick_p95_ms,tick_p99_ms,ai_mean_ms,ai_median_ms,ai_p95_ms,ai_p99_ms,callbacks,deferred_ticks,tick_max_ms,server_cpu_ms,allocated_mb,gc_count,gc_ms,heap_used_mb,run");
        System.out.printf(Locale.ROOT, "OBS_ENV java=%s vm=%s cpus=%d max_heap_mb=%d os=%s/%s warmup=%d samples=%d run=%s%n",
                System.getProperty("java.version"), System.getProperty("java.vm.name"),
                Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() >> 20,
                System.getProperty("os.name"), System.getProperty("os.arch"), WARMUP, SAMPLES, RUN);
    }

    private static Pig spawn(double x, double z) {
        var pig = EntityType.PIG.create(level);
        pig.moveTo(x, origin.getY(), z, 0, 0);
        pig.setNoAi(true);
        pig.setNoGravity(true);
        pig.setPersistenceRequired();
        if (!level.addFreshEntity(pig)) {
            throw new IllegalStateException("Could not create benchmark entity");
        }
        return pig;
    }

    private static int intEnv(String name, int fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : Integer.parseInt(value.trim());
    }

    private static int[] intList(String name, int[] fallback) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return Arrays.stream(value.split(",")).map(String::trim).mapToInt(Integer::parseInt).toArray();
    }

    private static long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> Math.max(0, bean.getCollectionCount())).sum();
    }

    private static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
    }

    private static void prepare() {
        while (mobs.size() < COUNTS[position]) {
            int index = mobs.size();
            mobs.add(spawn(origin.getX() + (index % 32) * 0.75, origin.getZ() + (index / 32) * 0.75));
        }
        if (managed) {
            for (Pig pig : mobs) {
                api.attach(pig, ID, SETTINGS, agent -> Cognition.Status.RUNNING);
            }
        } else {
            for (Pig pig : mobs) {
                var agent = api.agent(pig);
                if (agent != null) {
                    agent.detach();
                }
            }
        }
        for (Pig pig : mobs) {
            if (pig.isRemoved()) {
                throw new AssertionError("A benchmark pig was removed before the measurement");
            }
        }
        phaseTick = 0;
        callbacks = 0;
        deferred = api.stats().deferredTicks();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        started = System.nanoTime();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (api == null) {
            return;
        }
        if (mixedTicks > 0) {
            if (api.stats().callbacks() != 1) throw new AssertionError("Mixed queue lost its one slot");
            if (++mixedTicks == 9) {
                if (mixedCalls[0] < 3 || mixedCalls[1] < 3 || mixedCalls[0] + mixedCalls[1] != 8) {
                    throw new AssertionError("Wake flood starved a queue: " + Arrays.toString(mixedCalls));
                }
                api.agent(probes.get(0)).detach();
                api.agent(probes.get(1)).detach();
                for (Pig probe : probes) {
                    probe.discard();
                }
                api.limits(ordinaryLimits);
                ordinaryLimits = null;
                mixedTicks = 0;
                prepare();
                System.out.println("OBS_RUNTIME PASS continuous wakes and ordinary decisions, detached wake removed");
            }
            return;
        }
        if (ordinaryLimits != null) {
            int calls = Arrays.stream(wakeCounts).sum();
            if (calls == 0 && wakeTicks == 0) {
                return;
            }
            if (api.stats().callbacks() != 1 || calls != ++wakeTicks) {
                throw new AssertionError("Saturated queue exceeded its callback limit or lost a tick");
            }
            for (int i = 0; i < wakeCounts.length; i++) {
                api.agent(probes.get(i)).wake();
            }
            if (calls == 6) {
                if (!Arrays.equals(wakeCounts, new int[]{2, 2, 2})) {
                    throw new AssertionError("Overdue agent starved: " + Arrays.toString(wakeCounts));
                }
                for (int i = 0; i < wakeCounts.length; i++) {
                    api.agent(probes.get(i)).detach();
                }
                var everyTick = new Observatory.Settings(1, 1, 16, false, false, false);
                api.attach(probes.get(0), ID, everyTick, agent -> {
                    mixedCalls[0]++;
                    agent.wake();
                    return Cognition.Status.RUNNING;
                }).wake();
                api.attach(probes.get(1), ID, everyTick, agent -> {
                    mixedCalls[1]++;
                    return Cognition.Status.RUNNING;
                });
                var transientAgent = api.attach(probes.get(2), ID, everyTick, agent -> {
                    throw new AssertionError("Detached wake was executed");
                });
                transientAgent.wake();
                transientAgent.detach();
                mixedTicks = 1;
                System.out.println("OBS_RUNTIME PASS saturated-wakes 3 agents, 6 ticks, 2 decisions each");
            }
            return;
        }
        long elapsed = System.nanoTime() - started;
        int index = phaseTick++ - WARMUP;
        if (index < 0) {
            return;
        }
        long serverThread = Thread.currentThread().threadId();
        if (index == 0) {
            maxTick = 0;
            cpuStart = THREADS.getThreadCpuTime(serverThread);
            allocationStart = THREADS.getThreadAllocatedBytes(serverThread);
            gcCountStart = gcCount();
            gcTimeStart = gcMillis();
        }
        var stats = api.stats();
        ticks[index] = elapsed;
        maxTick = Math.max(maxTick, elapsed);
        agentTimes[index] = stats.nanos();
        callbacks += stats.callbacks();
        if (index == SAMPLES - 1) {
            long cpu = THREADS.getThreadCpuTime(serverThread) - cpuStart;
            long allocated = THREADS.getThreadAllocatedBytes(serverThread) - allocationStart;
            var runtime = Runtime.getRuntime();
            System.out.printf(Locale.ROOT, "OBS_BENCH %d,%s,%s,%s,%d,%d,%.4f,%.3f,%.3f,%d,%d,%d,%s%n", COUNTS[position], managed,
                    summarize(ticks), summarize(agentTimes), callbacks, stats.deferredTicks() - deferred,
                    maxTick / 1_000_000.0, cpu / 1_000_000.0, allocated / 1_048_576.0,
                    gcCount() - gcCountStart, gcMillis() - gcTimeStart,
                    (runtime.totalMemory() - runtime.freeMemory()) >> 20, RUN);
            if (managed && ++position == COUNTS.length) {
                api = null;
                event.getServer().halt(false);
                return;
            }
            managed = !managed;
            prepare();
        }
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
