package dev.chunkobservatory.benchmark;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Navigation workload on a dedicated server: pigs walk to goals in an arena with obstacles.
 *
 * <p>For every population the benchmark measures three phases with the same arena and spawn layout:
 * {@code none} (pigs without goals, the entity baseline), {@code learnerlib} (the same pigs driven by
 * LearnerLib agents) and {@code vanilla} (fresh pigs with their vanilla goals, a reference with
 * different behaviour). {@code pathnav} drives vanilla {@link net.minecraft.world.entity.ai.navigation.PathNavigation}
 * with the same goals, cadence and outcome counting as {@code learnerlib}, so the two can be compared per
 * goal reached. OBS_WORK_MODE selects {@code wander} (each agent picks its own goal) or
 * {@code converge} (groups of 25 neighbouring agents move in formation to a shared target, the case
 * for shared route work). Pigs occupy about 16 blocks of floor each at every population.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class WorkloadBenchmark {
    private static final int[] COUNTS = intList("OBS_BENCH_COUNTS", new int[]{0, 25, 100, 250, 500, 1000});
    private static final int WARMUP = intEnv("OBS_BENCH_WARMUP", 200);
    private static final int SAMPLES = intEnv("OBS_BENCH_SAMPLES", 400);
    private static final String RUN = System.getenv().getOrDefault("OBS_BENCH_RUN", "local");
    private static final String MODE = System.getenv().getOrDefault("OBS_WORK_MODE", "wander");
    /**
     * Body under test (since 2.2.0 broader benchmarks): pig (0.9 wide), chicken (0.4), cow (0.9 x 1.4)
     * or iron_golem (1.4 x 2.7, an even number of columns). Any vanilla PathfinderMob id works.
     */
    private static final String ENTITY = System.getenv().getOrDefault("OBS_WORK_ENTITY", "pig");
    /**
     * Arena terrain: {@code walls} (short two-high walls only), {@code rough} (walls plus one-block
     * steps, slab patches and one-deep pits) or {@code water} (rough plus shallow pools).
     */
    private static final String TERRAIN = System.getenv().getOrDefault("OBS_WORK_TERRAIN", "walls");
    /** Mode column of the output: the mode alone for the reference arena, else mode/entity/terrain. */
    private static final String LABEL = ENTITY.equals("pig") && TERRAIN.equals("walls") ? MODE : MODE + "/" + ENTITY + "/" + TERRAIN;
    private static EntityType<?> type;
    private static final String[] PHASES = System.getenv().getOrDefault("OBS_WORK_PHASES", "none,learnerlib,pathnav,vanilla").split(",");
    private static final int GOAL_RADIUS = 12;
    /** Optional scheduler limits "budgetNanos,maxCallbacks"; empty keeps the runtime's defaults. */
    private static final String LIMITS = System.getenv().getOrDefault("OBS_WORK_LIMITS", "");
    /**
     * Converge only: each group joins a squad that shares routes {@code exact} or {@code trunk}
     * (experimental, opt-in), or {@code none} (default, no squads). Needs a 2.2.0 build with
     * {@code Squad.RouteSharing}.
     */
    private static final String SQUAD = System.getenv().getOrDefault("OBS_WORK_SQUAD", "none");
    private static final ArrayList<dev.chunkobservatory.api.Squad> squads = new ArrayList<>();
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "workload");
    private static final Observatory.Settings SETTINGS = new Observatory.Settings(4, 8, 32, false, false, false);
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static final ArrayList<PathfinderMob> mobs = new ArrayList<>();
    private static final ArrayList<BlockPos> anchors = new ArrayList<>();
    private static final long[] ticks = new long[SAMPLES];
    private static final long[] agentTimes = new long[SAMPLES];
    private static Observatory api;
    private static ServerLevel level;
    private static BlockPos center;
    private static int floorY;
    private static int half;
    /** Half side of the area that the current count occupies: about 16 blocks of floor per pig. */
    private static int area;
    private static long[] issued = new long[0];
    private static boolean[] settled = new boolean[0];
    private static int[] groupOf = new int[0];
    private static SplittableRandom[] pathRandoms = new SplittableRandom[0];
    private static int position;
    private static int phase;
    private static int phaseTick;
    private static long started;
    private static long maxTick, cpuStart, allocationStart, gcCountStart, gcTimeStart, callbacks;
    private static Movement.Counters navigationStart;
    private static long goals, arrivals, blocked;
    private static boolean measuring;
    private static long[] measuredGoals = new long[3];
    /** Time inside the workload pigs' own entity ticks (vanilla physics, goals, collisions), per measured run. */
    private static long entityNanos, entityStart;
    /** Horizontal distance walked by all pigs and pig-ticks that ended against a wall, per measured run. */
    private static double walked;
    private static long wallTicks, wallMoving;
    private static long[] chunkStart = new long[2];
    private static long[] steerStart = new long[4];
    private static long[] terrainStart = new long[4];
    private static long[] dropStart = new long[4];
    private static double[] lastX = new double[0], lastZ = new double[0];
    /**
     * Wall contacts split by what the pig was doing (since 2.2.0 crowding work): walking a route
     * this tick, holding a route without a heading this tick (waiting to be served), planning,
     * done (arrived or idle), or reported blocked. With vanilla navigation, "walking" is a path in
     * progress and "done" is no path. Plus pig-ticks overlapping another pig (sampled every 8th
     * tick) and pigs that held a route without covering ground for 40 ticks in a row.
     */
    private static long wallDriven, wallWaiting, wallPlanning, wallDone, wallBlocked, crowdSamples, crowded;
    /**
     * Overlap samples split by the sampled pig's activity: walking samples and how many overlapped,
     * same for standing (waiting, planning, done, blocked), and walking overlaps where at least one
     * overlapped neighbour was standing (a route through a pig that is not moving) rather than walking.
     */
    private static long walkSamples, walkCrowded, standSamples, standCrowded, walkIntoStanding;
    /** Overlaps whose neighbours include a pig of the same converge group, and standing overlaps by activity. */
    private static long crowdedSameGroup, standCrowdedWaiting, standCrowdedPlanning, standCrowdedDone;
    private static int[] activityOf = new int[0];
    private static java.util.Map<PathfinderMob, Integer> indexOf = new java.util.IdentityHashMap<>();
    private static int[] stillTicks = new int[0];
    private static boolean[] stuck = new boolean[0];
    /** Decisions (program callbacks) per agent, and the issue tick of each agent's current goal. */
    private static long[] decisionsOf = new long[0], decisionsAtStart = new long[0], issuedAt = new long[0];
    /** Ticks from issuing a goal to the first decision that sees the arrival, per measured arrival. */
    private static final ArrayList<Long> arrivalLatency = new ArrayList<>();
    private static long[] metricsStart = new long[4];
    /** Agents left due after each measured tick (sum and maximum) and the longest wait seen. */
    private static long waitingSum, waitingMax, oldestWaitMax, serveLimitSum;
    private static java.lang.reflect.Method capacity;
    private static boolean capacityLooked;

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        var server = event.getServer();
        api = Observatory.get(server);
        level = server.overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_MAX_ENTITY_CRAMMING).set(0, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        server.tickRateManager().setTickRate(100);
        if (LIMITS.startsWith("adaptive:")) {
            // Default limits, raised by the runtime toward budgetNanos,maxCallbacks while agents
            // wait and the server tick stays under targetNanos (builds with adaptive limits).
            var parts = LIMITS.substring("adaptive:".length()).split(",");
            try {
                var adaptive = Class.forName("dev.chunkobservatory.api.Observatory$Adaptive");
                var ceiling = new Observatory.Limits(Long.parseLong(parts[0].trim()), Integer.parseInt(parts[1].trim()));
                long target = Long.parseLong(parts[2].trim());
                Object value = parts.length > 3
                        ? adaptive.getConstructor(Observatory.Limits.class, long.class, int.class)
                                .newInstance(ceiling, target, Integer.parseInt(parts[3].trim()))
                        : adaptive.getConstructor(Observatory.Limits.class, long.class).newInstance(ceiling, target);
                Observatory.class.getMethod("adaptive", adaptive).invoke(api, value);
            } catch (ReflectiveOperationException absent) {
                System.out.println("OBS_WORK_NOTE this build has no adaptive limits");
            }
        } else if (!LIMITS.isBlank()) {
            var parts = LIMITS.split(",");
            api.limits(new Observatory.Limits(Long.parseLong(parts[0].trim()), Integer.parseInt(parts[1].trim())));
        }
        type = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.withDefaultNamespace(ENTITY));
        if (!(type.create(level) instanceof PathfinderMob probe)) {
            throw new IllegalStateException("OBS_WORK_ENTITY must name a vanilla PathfinderMob: " + ENTITY);
        } else {
            probe.discard();
        }
        var spawn = level.getSharedSpawnPos();
        center = new BlockPos((spawn.getX() >> 4 << 4) + 8, 0, (spawn.getZ() >> 4 << 4) + 8);
        int maxCount = Arrays.stream(COUNTS).max().orElse(0);
        if (maxCount > 4096) {
            // Builds with a configurable agent limit (2.2.0 scheduler work) accept larger counts.
            try {
                Observatory.class.getMethod("maxAgents", int.class).invoke(api, maxCount);
            } catch (ReflectiveOperationException absent) {
                System.out.println("OBS_WORK_NOTE this build has a fixed agent limit");
            }
        }
        // Constant density: about one pig per 16 blocks of floor, at least a 48 x 48 arena.
        half = Math.max(24, (int) Math.ceil(Math.sqrt(maxCount * 16.0) / 2));
        for (int cx = (center.getX() - half - 16) >> 4; cx <= (center.getX() + half + 16) >> 4; cx++) {
            for (int cz = (center.getZ() - half - 16) >> 4; cz <= (center.getZ() + half + 16) >> 4; cz++) {
                level.setChunkForced(cx, cz, true);
            }
        }
        floorY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, center.getX(), center.getZ());
        buildObstacles();
        System.out.println("OBS_WORK count,mode,phase,tick_mean_ms,tick_median_ms,tick_p95_ms,tick_p99_ms,tick_max_ms,"
                + "ai_mean_ms,ai_p99_ms,callbacks,server_cpu_ms,allocated_mb,gc_count,gc_ms,heap_used_mb,"
                + "goals,arrivals,blocked,searches,slices,polled,samples,sample_hits,found,failed,"
                + "entity_ms,walked,wall_ticks,wall_moving,chunk_lookups,chunk_hits,steer_ms,steer_passes,steer_visited,steered,plan_lookups,plan_evals,reval_lookups,reval_evals,"
                + "decisions,movement_steps,late_serves,max_late,deferred_ticks,dec_min,dec_p10,dec_p50,starved,"
                + "arrive_p50,arrive_p95,waiting_mean,waiting_max,oldest_wait,retained_mb,serve_limit_mean,wall_walking,wall_waiting,wall_planning,wall_done,wall_blocked,crowded_pct,stuck,overlap_walking_pct,overlap_standing_pct,overlap_into_standing_pct,overlap_same_group_pct,overlap_standing_waiting,overlap_standing_planning,overlap_standing_done,route_timeouts,route_invalidated,route_repairs,cardinal_retries,limits,run");
        System.out.printf(Locale.ROOT, "OBS_ENV java=%s cpus=%d max_heap_mb=%d warmup=%d samples=%d mode=%s entity=%s terrain=%s arena=%d run=%s%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() >> 20, WARMUP, SAMPLES, MODE, ENTITY, TERRAIN, half * 2, RUN);
        prepare();
    }

    /** Short walls every eight blocks so that routes need detours; deterministic for every run. */
    private static void buildObstacles() {
        // A closed fence keeps vanilla pigs inside the forced chunks; goals never reach it.
        for (int i = -half - 1; i <= half; i++) {
            for (var base : new BlockPos[]{center.offset(i, 0, -half - 1), center.offset(i, 0, half),
                    center.offset(-half - 1, 0, i), center.offset(half, 0, i)}) {
                level.setBlockAndUpdate(base.atY(floorY), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(base.atY(floorY + 1), Blocks.STONE.defaultBlockState());
            }
        }
        var random = new SplittableRandom(731042);
        for (int x = -half + 4; x < half - 4; x += 8) {
            for (int z = -half + 4; z < half - 4; z += 8) {
                boolean alongX = random.nextBoolean();
                int length = 3 + random.nextInt(3);
                for (int i = 0; i < length; i++) {
                    var base = center.offset(alongX ? x + i : x, 0, alongX ? z : z + i).atY(floorY);
                    level.setBlockAndUpdate(base, Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(base.above(), Blocks.STONE.defaultBlockState());
                }
                if (!TERRAIN.equals("walls")) {
                    // Inside each 8 x 8 cell, clear of its wall (row z or column x from the corner):
                    // a one-block step, a two-slab patch and a two-cell pit one block deep.
                    var cell = center.offset(x, 0, z).atY(floorY);
                    level.setBlockAndUpdate(cell.offset(3, 0, 3), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(cell.offset(5, 0, 2), Blocks.STONE_SLAB.defaultBlockState());
                    level.setBlockAndUpdate(cell.offset(6, 0, 2), Blocks.STONE_SLAB.defaultBlockState());
                    level.setBlockAndUpdate(cell.offset(2, -1, 5), Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(cell.offset(3, -1, 5), Blocks.AIR.defaultBlockState());
                    if (TERRAIN.equals("water")) {
                        // A 2 x 2 pool one block deep, level with the floor.
                        for (int dx = 5; dx <= 6; dx++) {
                            for (int dz = 5; dz <= 6; dz++) {
                                level.setBlockAndUpdate(cell.offset(dx, -1, dz), Blocks.WATER.defaultBlockState());
                            }
                        }
                    }
                }
            }
        }
    }

    private static void prepare() {
        for (PathfinderMob pig : mobs) {
            var agent = api.agent(pig);
            if (agent != null) {
                agent.detach();
            }
            pig.discard();
        }
        mobs.clear();
        anchors.clear();
        int count = COUNTS[position];
        area = Math.min(half, Math.max(8, (int) Math.ceil(Math.sqrt(count * 16.0) / 2)));
        int side = Math.max(1, (int) Math.ceil(Math.sqrt(count)));
        double spacing = (area * 2 - 4) / (double) side;
        int groupsPerRow = (side + 4) / 5;
        issued = new long[count];
        settled = new boolean[count];
        groupOf = new int[count];
        decisionsOf = new long[count];
        decisionsAtStart = new long[count];
        issuedAt = new long[count];
        var sums = new java.util.HashMap<Integer, long[]>();
        var random = new SplittableRandom(97L * count + 13);
        for (int index = 0; index < count; index++) {
            double x = center.getX() - area + 2 + (index % side + 0.5) * spacing;
            double z = center.getZ() - area + 2 + (index / side + 0.5) * spacing;
            // Converge groups are 5 x 5 blocks of neighbouring pigs, so members start close together.
            groupOf[index] = (index / side / 5) * groupsPerRow + (index % side) / 5;
            var pig = (PathfinderMob) type.create(level);
            if (PHASES[phase].equals("pathnav")) {
                // Vanilla navigation keeps the mob afloat through FloatGoal, which every vanilla
                // walker has; LearnerLib keeps its own bodies afloat, so its phase removes every goal.
                pig.goalSelector.removeAllGoals(goal -> !(goal instanceof net.minecraft.world.entity.ai.goal.FloatGoal));
                pig.targetSelector.removeAllGoals(goal -> true);
            } else if (!PHASES[phase].equals("vanilla")) {
                pig.goalSelector.removeAllGoals(goal -> true);
                pig.targetSelector.removeAllGoals(goal -> true);
            }
            pig.setPersistenceRequired();
            // Spawn at a block centre (an eye box near a wall counts as inside it and suffocates);
            // cells inside an obstacle move east, as goals do.
            x = Math.floor(x) + 0.5;
            z = Math.floor(z) + 0.5;
            for (int i = 0; i < 6 && !level.getBlockState(BlockPos.containing(x, floorY, z)).isAir(); i++) {
                x += 1;
            }
            pig.moveTo(x, floorY, z, random.nextFloat() * 360, 0);
            if (!level.addFreshEntity(pig)) {
                throw new IllegalStateException("Could not create workload entity");
            }
            mobs.add(pig);
            var sum = sums.computeIfAbsent(groupOf[index], key -> new long[3]);
            sum[0] += pig.getBlockX();
            sum[1] += pig.getBlockZ();
            sum[2]++;
        }
        for (int group = 0; sums.containsKey(group); group++) {
            var sum = sums.get(group);
            anchors.add(new BlockPos((int) (sum[0] / sum[2]), floorY, (int) (sum[1] / sum[2])));
        }
        if (PHASES[phase].equals("learnerlib")) {
            for (int index = 0; index < mobs.size(); index++) {
                attach(mobs.get(index), index);
            }
        } else if (PHASES[phase].equals("pathnav")) {
            pathRandoms = new SplittableRandom[count];
            for (int index = 0; index < count; index++) {
                // Same per-pig goal streams as the learnerlib phase.
                pathRandoms[index] = new SplittableRandom(index * 7919L + 17);
                issued[index] = Long.MIN_VALUE;
            }
        }
        phaseTick = 0;
        callbacks = 0;
        goals = arrivals = blocked = 0;
    }

    private static void attach(PathfinderMob pig, int index) {
        var random = new SplittableRandom(index * 7919L + 17);
        var attached = api.attach(pig, ID, SETTINGS, agent -> {
            decisionsOf[index]++;
            var driver = agent.movement();
            var state = driver.state();
            boolean finished = state == Movement.State.IDLE || state == Movement.State.ARRIVED
                    || state == Movement.State.BLOCKED;
            // Each attempt's outcome counts once, however many decisions observe it.
            if (!finished) {
                settled[index] = false;
            } else if (state != Movement.State.IDLE && !settled[index]) {
                settled[index] = true;
                if (state == Movement.State.ARRIVED) {
                    arrivals++;
                    if (measuring) {
                        arrivalLatency.add(agent.now() - issuedAt[index]);
                    }
                }
                else blocked++;
            }
            if (finished) {
                var target = goal(agent.mob(), index, random, agent.now());
                // Wander picks a new goal after every outcome; converge waits for the group's next goal
                // (the driver retries a blocked route by itself).
                if (state == Movement.State.IDLE || MODE.equals("wander") || target.asLong() != issued[index]) {
                    goals++;
                    issued[index] = target.asLong();
                    issuedAt[index] = agent.now();
                    settled[index] = false;
                    driver.moveTo(target, RouteSearch.Mode.GROUND, 1.0);
                }
            }
            return Cognition.Status.RUNNING;
        });
        if (attached != null && MODE.equals("converge") && !SQUAD.equals("none")) {
            var id = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "workload_group_" + groupOf[index]);
            var board = api.squad((ServerLevel) pig.level(), id);
            if (board.members() == 0) {
                board.settings(new dev.chunkobservatory.api.Squad.Settings(32, 32, dev.chunkobservatory.api.Squad.Sharing.FULL));
                board.routeSharing(SQUAD.equals("trunk") ? dev.chunkobservatory.api.Squad.RouteSharing.TRUNK_SHARED
                        : dev.chunkobservatory.api.Squad.RouteSharing.EXACT_SHARED);
                squads.add(board);
            }
            var member = attached.squad(id);
            if (member != null) {
                attached.movement().share(member);
            }
        }
    }

    private static BlockPos goal(net.minecraft.world.entity.Mob pig, int index, SplittableRandom random, long now) {
        if (MODE.equals("converge")) {
            // A group's target moves every 160 ticks; members keep a 5 x 5 formation two blocks apart
            // around it, so their routes overlap without all ending on one block.
            int group = groupOf[index];
            var groupRandom = new SplittableRandom(group * 31L + (now / 160));
            var target = anchors.get(group).offset(groupRandom.nextInt(-GOAL_RADIUS, GOAL_RADIUS + 1), 0,
                    groupRandom.nextInt(-GOAL_RADIUS, GOAL_RADIUS + 1));
            int slot = index % 25;
            return clamp(target.offset((slot % 5 - 2) * 2, 0, (slot / 5 - 2) * 2));
        }
        return clamp(pig.blockPosition().offset(random.nextInt(-GOAL_RADIUS, GOAL_RADIUS + 1), 0,
                random.nextInt(-GOAL_RADIUS, GOAL_RADIUS + 1)));
    }

    /** Shared chunk table counters when the build under test has them; zeros otherwise (base builds). */
    private static long[] chunkLookups() {
        try {
            return (long[]) Movement.class.getMethod("chunkLookups").invoke(null);
        } catch (ReflectiveOperationException absent) {
            return new long[2];
        }
    }

    /**
     * Why routes were dropped (timeouts, revalidation failures, repairs, cardinal retries) on builds
     * that count them; zeros otherwise. Private counters, read reflectively.
     */
    private static long[] routeDrops() {
        var names = new String[]{"totalTimeouts", "totalInvalidated", "totalRepairs", "totalCardinalRetries"};
        var result = new long[names.length];
        for (int i = 0; i < names.length; i++) {
            // Each counter on its own: older builds have some of them.
            try {
                var field = Movement.class.getDeclaredField(names[i]);
                field.setAccessible(true);
                result[i] = field.getLong(null);
            } catch (ReflectiveOperationException | RuntimeException absent) {
                result[i] = 0;
            }
        }
        return result;
    }

    /** Runtime steering counters (nanos, passes, agents visited) when the build has them; zeros otherwise. */
    private static long[] steering() {
        var result = new long[4];
        try {
            for (int i = 0; i < 3; i++) {
                var field = api.getClass().getDeclaredField(new String[]{"steerNanos", "steerPasses", "steerVisited"}[i]);
                field.setAccessible(true);
                result[i] = field.getLong(api);
            }
        } catch (ReflectiveOperationException | RuntimeException absent) {
            java.util.Arrays.fill(result, 0);
        }
        try {
            result[3] = (long) Movement.class.getMethod("steeredTicks").invoke(null);
        } catch (ReflectiveOperationException absent) {
            result[3] = 0;
        }
        return result;
    }

    /**
     * Scheduler columns for the measured window: decisions, movement steps, late serves, the
     * runtime's lifetime maximum lateness, backlogged ticks; per-agent decisions (minimum, 10th
     * percentile, median, agents with none) and goal-to-arrival ticks (median, 95th percentile).
     * Zeros outside the learnerlib phase.
     */
    private static String scheduling() {
        var metrics = api.metrics();
        long[] perAgent = new long[decisionsOf.length];
        int starved = 0;
        for (int i = 0; i < perAgent.length; i++) {
            perAgent[i] = decisionsOf[i] - decisionsAtStart[i];
            if (perAgent[i] == 0) starved++;
        }
        boolean active = PHASES[phase].equals("learnerlib") && perAgent.length > 0;
        Arrays.sort(perAgent);
        long[] latency = arrivalLatency.stream().mapToLong(Long::longValue).sorted().toArray();
        // Live heap after full collections, once the window's GC counters are read: what the phase
        // keeps reachable (pigs, agents, caches), not allocation churn.
        System.gc();
        System.gc();
        var runtime = Runtime.getRuntime();
        long retained = (runtime.totalMemory() - runtime.freeMemory()) >> 20;
        return String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.1f,%d,%d,%d,%.0f,%d,%d,%d,%d,%d,%.2f,%d,%.2f,%.2f,%.1f,%.1f,%d,%d,%d,%d,%d,%d,%d,%s",
                metrics.decisions() - metricsStart[0], metrics.movementSteps() - metricsStart[1],
                metrics.lateServes() - metricsStart[2], metrics.maxLateness(), api.stats().deferredTicks() - metricsStart[3],
                active ? perAgent[0] : 0, active ? perAgent[perAgent.length / 10] : 0, active ? perAgent[perAgent.length / 2] : 0,
                active ? starved : 0, latency.length == 0 ? 0 : latency[latency.length / 2],
                latency.length == 0 ? 0 : latency[Math.min(latency.length - 1, (int) (latency.length * 0.95))],
                waitingSum / (double) SAMPLES, waitingMax, oldestWaitMax, retained, serveLimitSum / (double) SAMPLES,
                wallDriven, wallWaiting, wallPlanning, wallDone, wallBlocked,
                crowdSamples == 0 ? 0 : 100.0 * crowded / crowdSamples,
                countStuck(),
                walkSamples == 0 ? 0 : 100.0 * walkCrowded / walkSamples,
                standSamples == 0 ? 0 : 100.0 * standCrowded / standSamples,
                walkCrowded == 0 ? 0 : 100.0 * walkIntoStanding / walkCrowded,
                crowded == 0 ? 0 : 100.0 * crowdedSameGroup / crowded,
                standCrowdedWaiting, standCrowdedPlanning, standCrowdedDone,
                routeDrops()[0] - dropStart[0], routeDrops()[1] - dropStart[1],
                routeDrops()[2] - dropStart[2], routeDrops()[3] - dropStart[3],
                (LIMITS.isBlank() ? "default" : LIMITS.replace(',', '/')) + (SQUAD.equals("none") ? "" : "+squad-" + SQUAD));
    }

    private static int countStuck() {
        int count = 0;
        for (boolean value : stuck) {
            if (value) count++;
        }
        return count;
    }

    /** Reads the runtime's capacity snapshot after a measured tick, on builds that report one. */
    private static void sampleCapacity() {
        if (!capacityLooked) {
            capacityLooked = true;
            try {
                capacity = Observatory.class.getMethod("capacity");
            } catch (ReflectiveOperationException absent) {
                capacity = null;
            }
        }
        if (capacity == null || !PHASES[phase].equals("learnerlib")) {
            return;
        }
        try {
            var snapshot = capacity.invoke(api);
            var type = snapshot.getClass();
            int waiting = (int) type.getMethod("waiting").invoke(snapshot);
            long oldest = (long) type.getMethod("oldestWait").invoke(snapshot);
            waitingSum += waiting;
            waitingMax = Math.max(waitingMax, waiting);
            oldestWaitMax = Math.max(oldestWaitMax, oldest);
            try {
                serveLimitSum += (int) type.getMethod("callbackLimit").invoke(snapshot);
            } catch (NoSuchMethodException older) {
                serveLimitSum += api.limits().maxCallbacks();
            }
        } catch (ReflectiveOperationException | RuntimeException failed) {
            capacity = null;
        }
    }

    /** TerrainModel lookup counters, zero on builds without them. */
    private static long[] terrain() {
        var result = new long[4];
        try {
            var type = Class.forName("dev.chunkobservatory.api.TerrainModel");
            String[] names = {"planLookups", "planEvaluations", "revalidationLookups", "revalidationEvaluations"};
            for (int i = 0; i < names.length; i++) {
                var field = type.getDeclaredField(names[i]);
                field.setAccessible(true);
                result[i] = field.getLong(null);
            }
        } catch (ReflectiveOperationException | RuntimeException absent) {
            java.util.Arrays.fill(result, 0);
        }
        return result;
    }

    private static BlockPos clamp(BlockPos pos) {
        int x = Math.clamp(pos.getX(), center.getX() - area + 1, center.getX() + area - 2);
        int z = Math.clamp(pos.getZ(), center.getZ() - area + 1, center.getZ() + area - 2);
        var goal = new BlockPos(x, floorY, z);
        // Goals inside an obstacle move to the nearest free cell along X.
        for (int i = 0; i < 6 && !level.getBlockState(goal).isAir(); i++) {
            goal = goal.east();
        }
        return goal;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void entityPre(EntityTickEvent.Pre event) {
        if (api != null && event.getEntity().getType() == type) {
            entityStart = System.nanoTime();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void entityPost(EntityTickEvent.Post event) {
        if (api != null && entityStart != 0 && event.getEntity().getType() == type) {
            entityNanos += System.nanoTime() - entityStart;
            entityStart = 0;
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        started = System.nanoTime();
        if (api != null && PHASES[phase].equals("pathnav")) {
            drivePathNavigation();
        }
    }

    /**
     * Vanilla navigation under the learnerlib phase's rules: a decision every far interval per pig
     * (staggered), one outcome per attempt, a new wander goal after every outcome, converge goals only
     * when the group target moves. Arrival means navigation finished within 1.5 blocks of the goal.
     */
    private static void drivePathNavigation() {
        int interval = SETTINGS.farInterval();
        for (int index = 0; index < mobs.size(); index++) {
            if ((phaseTick + index) % interval != 0) {
                continue;
            }
            var pig = mobs.get(index);
            var navigation = pig.getNavigation();
            boolean finished = issued[index] == Long.MIN_VALUE || navigation.isDone();
            if (finished && issued[index] != Long.MIN_VALUE && !settled[index]) {
                settled[index] = true;
                var goal = BlockPos.of(issued[index]);
                double dx = pig.getX() - (goal.getX() + 0.5), dz = pig.getZ() - (goal.getZ() + 0.5);
                if (dx * dx + dz * dz <= 2.25) arrivals++;
                else blocked++;
            }
            if (finished) {
                var target = goal(pig, index, pathRandoms[index], phaseTick);
                if (issued[index] == Long.MIN_VALUE || MODE.equals("wander") || target.asLong() != issued[index]) {
                    goals++;
                    issued[index] = target.asLong();
                    settled[index] = false;
                    navigation.moveTo(target.getX() + 0.5, target.getY(), target.getZ() + 0.5, 1.0);
                }
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (api == null) {
            return;
        }
        long elapsed = System.nanoTime() - started;
        int index = phaseTick++ - WARMUP;
        if (index < 0) {
            return;
        }
        long thread = Thread.currentThread().threadId();
        if (index == 0) {
            maxTick = 0;
            callbacks = 0;
            cpuStart = THREADS.getThreadCpuTime(thread);
            allocationStart = THREADS.getThreadAllocatedBytes(thread);
            gcCountStart = gcCount();
            gcTimeStart = gcMillis();
            navigationStart = Movement.counters();
            measuredGoals = new long[]{goals, arrivals, blocked};
            entityNanos = 0;
            walked = 0;
            wallTicks = 0;
            wallMoving = 0;
            chunkStart = chunkLookups();
            steerStart = steering();
            terrainStart = terrain();
            dropStart = routeDrops();
            System.arraycopy(decisionsOf, 0, decisionsAtStart, 0, decisionsOf.length);
            arrivalLatency.clear();
            measuring = true;
            waitingSum = waitingMax = oldestWaitMax = serveLimitSum = 0;
            wallDriven = wallWaiting = wallPlanning = wallDone = wallBlocked = crowdSamples = crowded = 0;
            walkSamples = walkCrowded = standSamples = standCrowded = walkIntoStanding = 0;
            crowdedSameGroup = standCrowdedWaiting = standCrowdedPlanning = standCrowdedDone = 0;
            activityOf = new int[mobs.size()];
            indexOf = new java.util.IdentityHashMap<>();
            for (int i = 0; i < mobs.size(); i++) {
                indexOf.put(mobs.get(i), i);
            }
            stillTicks = new int[mobs.size()];
            stuck = new boolean[mobs.size()];
            var metrics = api.metrics();
            metricsStart = new long[]{metrics.decisions(), metrics.movementSteps(), metrics.lateServes(), api.stats().deferredTicks()};
            if (lastX.length != mobs.size()) {
                lastX = new double[mobs.size()];
                lastZ = new double[mobs.size()];
            }
        }
        for (int i = 0; i < mobs.size(); i++) {
            var pig = mobs.get(i);
            double moved = 0;
            if (index > 0) {
                double dx = pig.getX() - lastX[i], dz = pig.getZ() - lastZ[i];
                moved = Math.sqrt(dx * dx + dz * dz);
                walked += moved;
            }
            lastX[i] = pig.getX();
            lastZ[i] = pig.getZ();
            // 0 walking, 1 waiting for a heading, 2 planning, 3 done, 4 blocked
            int activity;
            var agent = PHASES[phase].equals("learnerlib") ? api.agent(pig) : null;
            if (agent != null) {
                var state = agent.movement().state();
                activity = switch (state) {
                    case MOVING -> pig.zza != 0 ? 0 : 1;
                    case PLANNING -> 2;
                    case BLOCKED -> 4;
                    default -> 3;
                };
            } else {
                activity = pig.getNavigation().isInProgress() ? (pig.zza != 0 ? 0 : 1) : 3;
            }
            activityOf[i] = activity;
            if (activity <= 1 && index > 0) {
                stillTicks[i] = moved < 0.02 ? stillTicks[i] + 1 : 0;
                if (stillTicks[i] >= 40) {
                    stuck[i] = true;
                }
            } else {
                stillTicks[i] = 0;
            }
            if (pig.horizontalCollision) {
                switch (activity) {
                    case 0 -> wallDriven++;
                    case 1 -> wallWaiting++;
                    case 2 -> wallPlanning++;
                    case 3 -> wallDone++;
                    default -> wallBlocked++;
                }
                wallTicks++;
                // A pig that still covered ground this tick slid along the wall while walking;
                // otherwise it stood or pushed against it.
                if (moved > 0.05) {
                    wallMoving++;
                }
            }
        }
        if (index % 8 == 0) {
            // After the activity pass, so a neighbour's activity is this tick's.
            for (int i = 0; i < mobs.size(); i++) {
                var pig = mobs.get(i);
                boolean walking = activityOf[i] == 0;
                crowdSamples++;
                if (walking) walkSamples++;
                else standSamples++;
                var box = pig.getBoundingBox().deflate(0.05);
                var others = level.getEntitiesOfClass(PathfinderMob.class, box, other -> other != pig && other.getType() == type);
                if (others.isEmpty()) {
                    continue;
                }
                crowded++;
                for (PathfinderMob other : others) {
                    Integer j = indexOf.get(other);
                    if (j != null && groupOf[j] == groupOf[i]) {
                        crowdedSameGroup++;
                        break;
                    }
                }
                if (!walking) {
                    standCrowded++;
                    switch (activityOf[i]) {
                        case 1 -> standCrowdedWaiting++;
                        case 2 -> standCrowdedPlanning++;
                        default -> standCrowdedDone++;
                    }
                    continue;
                }
                walkCrowded++;
                for (PathfinderMob other : others) {
                    Integer j = indexOf.get(other);
                    if (j != null && activityOf[j] != 0) {
                        walkIntoStanding++;
                        break;
                    }
                }
            }
        }
        sampleCapacity();
        var stats = api.stats();
        ticks[index] = elapsed;
        agentTimes[index] = stats.nanos();
        maxTick = Math.max(maxTick, elapsed);
        callbacks += stats.callbacks();
        if (index == SAMPLES - 1) {
            for (PathfinderMob pig : mobs) {
                if (pig.isRemoved()) {
                    throw new AssertionError("A workload pig was removed during the measurement: "
                            + pig.getRemovalReason() + " at " + pig.position() + " in phase " + PHASES[phase]);
                }
            }
            var nav = Movement.counters();
            var runtime = Runtime.getRuntime();
            System.out.printf(Locale.ROOT, "OBS_WORK %d,%s,%s,%s,%.4f,%s,%d,%.3f,%.3f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.4f,%.1f,%d,%d,%d,%d,%.4f,%d,%d,%d,%d,%d,%d,%d,%s,%s%n",
                    COUNTS[position], LABEL, PHASES[phase], summarize(ticks, true), maxTick / 1_000_000.0,
                    summarize(agentTimes, false), callbacks,
                    (THREADS.getThreadCpuTime(thread) - cpuStart) / 1_000_000.0,
                    (THREADS.getThreadAllocatedBytes(thread) - allocationStart) / 1_048_576.0,
                    gcCount() - gcCountStart, gcMillis() - gcTimeStart, (runtime.totalMemory() - runtime.freeMemory()) >> 20,
                    goals - measuredGoals[0], arrivals - measuredGoals[1], blocked - measuredGoals[2],
                    nav.searches() - navigationStart.searches(), nav.slices() - navigationStart.slices(),
                    nav.polled() - navigationStart.polled(), nav.samples() - navigationStart.samples(),
                    nav.sampleHits() - navigationStart.sampleHits(), nav.found() - navigationStart.found(),
                    nav.failed() - navigationStart.failed(),
                    entityNanos / 1_000_000.0 / Math.max(1, SAMPLES - 1), walked, wallTicks, wallMoving,
                    chunkLookups()[0] - chunkStart[0], chunkLookups()[1] - chunkStart[1],
                    (steering()[0] - steerStart[0]) / 1_000_000.0 / Math.max(1, SAMPLES - 1),
                    steering()[1] - steerStart[1], steering()[2] - steerStart[2], steering()[3] - steerStart[3],
                    terrain()[0] - terrainStart[0], terrain()[1] - terrainStart[1],
                    terrain()[2] - terrainStart[2], terrain()[3] - terrainStart[3], scheduling(), RUN);
            if (!squads.isEmpty() && PHASES[phase].equals("learnerlib")) {
                long reused = 0, trunks = 0, offered = 0;
                for (var board : squads) {
                    reused += board.traffic().routesReused();
                    offered += board.traffic().routesShared();
                    trunks += board.trunksReused();
                }
                System.out.printf(Locale.ROOT, "OBS_SQUAD %d,%s,%s,offered=%d,reused=%d,trunks=%d%n",
                        COUNTS[position], LABEL, SQUAD, offered, reused, trunks);
                squads.clear();
            }
            measuring = false;
            if (++phase == PHASES.length) {
                phase = 0;
                if (++position == COUNTS.length) {
                    for (PathfinderMob pig : mobs) {
                        var agent = api.agent(pig);
                        if (agent != null) {
                            agent.detach();
                        }
                    }
                    if (api.stats().agents() != 0) {
                        throw new AssertionError("Workload left managed agents");
                    }
                    System.out.println("OBS_WORK_DONE " + MODE);
                    api = null;
                    event.getServer().halt(false);
                    return;
                }
            }
            prepare();
        }
    }

    private static String summarize(long[] samples, boolean full) {
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        double mean = Arrays.stream(sorted).average().orElse(0) / 1_000_000;
        double median = (sorted[SAMPLES / 2 - 1] + sorted[SAMPLES / 2]) / 2_000_000.0;
        double p95 = sorted[(int) Math.ceil(SAMPLES * 0.95) - 1] / 1_000_000.0;
        double p99 = sorted[(int) Math.ceil(SAMPLES * 0.99) - 1] / 1_000_000.0;
        return full ? String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", mean, median, p95, p99)
                : String.format(Locale.ROOT, "%.4f,%.4f", mean, p99);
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
}
