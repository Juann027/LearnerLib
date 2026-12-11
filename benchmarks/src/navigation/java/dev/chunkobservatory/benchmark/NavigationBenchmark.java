package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.Locale;

import com.azure.azurecortex.action.movement.MoveToDestinationAction;
import com.azure.azurecortex.api.action.ActionOutcome;
import com.azure.azurecortex.api.action.ActionStatus;
import com.azure.azurecortex.api.blackboard.Blackboard;
import com.azure.azurecortex.api.blackboard.CommonBlackboardKeys;
import com.azure.azurecortex.config.CortexConfig;
import com.azure.azurecortex.navigation.astar.AStarPathfinder;
import com.azure.azurecortex.runtime.CooldownTracker;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Identical spawns and targets, with each navigator using its own controller and replanning. */
@EventBusSubscriber(modid = "chunkobservatory")
public final class NavigationBenchmark {
    private static final int REPEATS = 3;
    private static final int TIMEOUT = 360;
    private static final double SPEED = 1.2;
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "nav_benchmark");
    private static final Observatory.Settings SETTINGS = new Observatory.Settings(1, 1, 24, false, false, false);
    private static final ArrayList<Trial> trials = new ArrayList<>();
    private static ServerLevel level;
    private static Observatory api;
    private static BlockPos origin;
    private static int index = -1;
    private static int loading = 30;
    private static MoveToDestinationAction<Mob, String> azureAction;
    private static Blackboard azureBoard;
    private static CooldownTracker azureCooldown;
    private static boolean azureRunning;
    private static int elapsed;
    private static long started;
    private static Mob mob;
    private static Observatory.Agent agent;
    private static BlockPos goal;
    private static Vec3 previous;
    private static double distance;
    private static long totalNanos;
    private static long peakNanos;
    private static long issueNanos;
    private static boolean vanillaStarted;
    private static int firstProgress;
    private static int collisions;
    private static int firstWithinTwo;
    private static BlockPos departure;
    private static int wallTick;
    private static double zAtInsertion;
    private static int lateralDelay;

    private enum Course {
        STRAIGHT, WALL, STEP, NEW_WALL, WIDE, SWIM, FLY, LATE_WALL,
        LOWER_SLAB, UPPER_SLAB, STAIRS, STAIRCASE, OPEN_DOOR, CLOSED_DOOR, SLAB_DESTINATION, WET_SLAB;

        boolean terrain() {
            return switch (this) {
                case LOWER_SLAB, UPPER_SLAB, STAIRS, STAIRCASE, OPEN_DOOR, CLOSED_DOOR, SLAB_DESTINATION, WET_SLAB -> true;
                default -> false;
            };
        }

        boolean checksSlabSafety() { return this == SLAB_DESTINATION || this == WET_SLAB; }
    }
    private enum Engine { VANILLA, OBSERVATORY, AZURECORTEX, OBSERVATORY_DEFAULT }

    private record Trial(Course course, Engine engine, int repeat, boolean reverse) {}

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        var server = event.getServer();
        level = server.overworld();
        api = Observatory.get(server);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.setDayTime(18000);
        server.tickRateManager().setTickRate(100);
        var spawn = level.getSharedSpawnPos();
        int chunkX = spawn.getX() >> 4;
        int chunkZ = spawn.getZ() >> 4;
        origin = new BlockPos((chunkX << 4) + 5, spawn.getY() + 14, (chunkZ << 4) + 8);
        level.setChunkForced(chunkX, chunkZ, true);
        level.setChunkForced(chunkX + 1, chunkZ, true);
        String suite = System.getenv("OBS_NAV_SUITE");
        if (!"azure-default".equals(suite)) {
            CortexConfig.get().enableIncrementalPathfinding = true;
            CortexConfig.get().incrementalPathfindingNodeBudget = 4;
        }
        System.out.printf("OBS_NAV_CONFIG incremental=%s nodes_per_tick=%d%n",
                CortexConfig.get().enableIncrementalPathfinding, CortexConfig.get().incrementalPathfindingNodeBudget);
        boolean mobility = "mobility".equals(suite);
        boolean slabSafety = "slab-safety".equals(suite);
        boolean stairsOnly = "stairs".equals(suite);
        boolean terrain = "terrain".equals(suite) || slabSafety || stairsOnly;
        boolean dynamic = "dynamic".equals(suite);
        var engines = terrain ? new Engine[]{Engine.VANILLA, Engine.OBSERVATORY}
                : mobility || dynamic ? new Engine[]{Engine.VANILLA, Engine.OBSERVATORY_DEFAULT} : Engine.values();
        for (int repeat = 0; repeat < REPEATS; repeat++) {
            for (var course : Course.values()) {
                if (terrain != course.terrain() || slabSafety != course.checksSlabSafety()) continue;
                if (stairsOnly && course != Course.STAIRS && course != Course.STAIRCASE) continue;
                if (!terrain && (dynamic ? course != Course.NEW_WALL && course != Course.LATE_WALL
                        : course == Course.LATE_WALL || mobility != (course == Course.SWIM || course == Course.FLY))) {
                    continue;
                }
                for (int order = 0; order < engines.length; order++) {
                    var engine = engines[(order + repeat) % engines.length];
                    trials.add(new Trial(course, engine, repeat + 1, false));
                    if (terrain) trials.add(new Trial(course, engine, repeat + 1, true));
                }
            }
        }
        System.out.println("OBS_NAV course,engine,repeat,arrived,ticks,first_progress_tick,first_within_two_ticks,distance,goal_error,collision_ticks,mspt_mean,mspt_max,adapter_ms,wall_to_lateral_ticks");
    }

    private static void prepare(Trial run) {
        for (int z = -5; z <= 5; z++) {
            for (int x = -4; x <= 21; x++) {
                var floor = origin.offset(x, -1, z);
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
                for (int y = 0; y <= 5; y++) {
                    level.setBlockAndUpdate(floor.above(y + 1), Blocks.AIR.defaultBlockState());
                }
            }
        }
        departure = origin;
        goal = origin.east(17);
        switch (run.course()) {
            case WALL, WIDE -> wall();
            case STEP -> {
                // Full-width rise with a goal on top. The transition requires a physical step or jump.
                for (int z = -5; z <= 5; z++) {
                    for (int x = 8; x <= 21; x++) {
                        level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.STONE.defaultBlockState());
                    }
                }
                goal = goal.above();
            }
            case LOWER_SLAB, UPPER_SLAB, STAIRS, STAIRCASE, OPEN_DOOR, CLOSED_DOOR, SLAB_DESTINATION, WET_SLAB -> terrain(run.course());
            case FLY, SWIM -> {
                for (int x = -4; x <= 21; x++) {
                    for (int z = -5; z <= 5; z++) {
                        for (int y = 0; y < 5; y++) {
                            var material = Blocks.AIR;
                            if (run.course() == Course.SWIM) {
                                material = (x == -4 || x == 21 || Math.abs(z) == 5) ? Blocks.GLASS : Blocks.WATER;
                            }
                            level.setBlockAndUpdate(origin.offset(x, y, z), material.defaultBlockState());
                        }
                    }
                }
                goal = goal.above(2);
            }
            default -> {}
        }
        if (run.reverse()) {
            var east = goal;
            goal = departure;
            departure = east;
        }
        mob = switch (run.course()) {
            case WIDE -> EntityType.SPIDER.create(level);
            case FLY -> EntityType.BEE.create(level);
            case SWIM -> EntityType.COD.create(level);
            default -> EntityType.PIG.create(level);
        };
        mob.goalSelector.removeAllGoals(goal -> true);
        mob.targetSelector.removeAllGoals(goal -> true);
        mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(48);
        mob.setInvulnerable(true);
        mob.setPersistenceRequired();
        var departureCenter = center(departure);
        mob.moveTo(departureCenter.x, departureCenter.y, departureCenter.z, run.reverse() ? 90 : -90, 0);
        if (!level.addFreshEntity(mob)) {
            throw new IllegalStateException("Benchmark entity could not be added");
        }
        if (run.course() != Course.FLY && run.course() != Course.SWIM) {
            mob.setOnGround(true);  // The spawn is centered on the solid arena floor.
        }
        vanillaStarted = false;
        previous = mob.position();
        elapsed = 0;
        distance = 0;
        totalNanos = 0;
        peakNanos = 0;
        issueNanos = 0;
        firstProgress = 0;
        collisions = 0;
        firstWithinTwo = 0;
        wallTick = -1;
        lateralDelay = -1;
        if (run.engine() == Engine.OBSERVATORY || run.engine() == Engine.OBSERVATORY_DEFAULT) {
            var settings = run.engine() == Engine.OBSERVATORY_DEFAULT ? Observatory.Settings.DEFAULT : SETTINGS;
            agent = api.attach(mob, ID, settings, current -> {
                var mode = switch (run.course()) {
                    case SWIM -> RouteSearch.Mode.SWIM;
                    case FLY -> RouteSearch.Mode.FLY;
                    default -> RouteSearch.Mode.GROUND;
                };
                current.movement().moveTo(goal, mode, SPEED);
                return Cognition.Status.RUNNING;
            });
        } else if (run.engine() == Engine.AZURECORTEX) {
            azureAction = new MoveToDestinationAction<>(AStarPathfinder.INSTANCE, SPEED, 1, 20, TIMEOUT);
            azureBoard = new Blackboard();
            azureCooldown = new CooldownTracker();
            azureRunning = false;
        }
    }

    private static void terrain(Course course) {
        // Keep the lane within the forced chunks, with high sides to prevent detours.
        for (int x = -4; x <= 21; x++) {
            for (int y = 0; y < 6; y++) {
                level.setBlockAndUpdate(origin.offset(x, y, -1), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, y, 1), Blocks.STONE.defaultBlockState());
            }
        }
        for (int x : new int[]{-4, 21}) {
            for (int y = 0; y < 6; y++) {
                level.setBlockAndUpdate(origin.offset(x, y, 0), Blocks.STONE.defaultBlockState());
            }
        }
        var obstacle = origin.east(8);
        switch (course) {
            case LOWER_SLAB, UPPER_SLAB -> level.setBlockAndUpdate(obstacle,
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE,
                            course == Course.LOWER_SLAB ? SlabType.BOTTOM : SlabType.TOP));
            case SLAB_DESTINATION -> level.setBlockAndUpdate(goal, Blocks.STONE_SLAB.defaultBlockState());
            case WET_SLAB -> level.setBlockAndUpdate(obstacle,
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true));
            case STAIRS, STAIRCASE -> {
                int rises = course == Course.STAIRS ? 1 : 3;
                var stair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST);
                for (int x = 8; x <= 20; x++) {
                    int height = Math.min(x - 8, rises);
                    for (int y = 0; y < height; y++) {
                        level.setBlockAndUpdate(origin.offset(x, y, 0), Blocks.STONE.defaultBlockState());
                    }
                    if (x < 8 + rises) level.setBlockAndUpdate(origin.offset(x, height, 0), stair);
                }
                goal = goal.above(rises);
            }
            case OPEN_DOOR, CLOSED_DOOR -> {
                var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST)
                        .setValue(DoorBlock.OPEN, course == Course.OPEN_DOOR);
                level.setBlockAndUpdate(obstacle, door);
                level.setBlockAndUpdate(obstacle.above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            }
            default -> throw new IllegalArgumentException("Expected a terrain course");
        }
    }

    private static Vec3 center(BlockPos pos) {
        var center = Vec3.atBottomCenterOf(pos);
        var block = level.getBlockState(pos);
        return block.getBlock() instanceof SlabBlock && block.getValue(SlabBlock.TYPE) == SlabType.BOTTOM
                ? center.add(0, 0.5, 0) : center;
    }

    private static void wall() {
        for (int z = -2; z <= 2; z++) {
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(origin.offset(7, y, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        started = System.nanoTime();
        if (mob == null) {
            return;
        }
        var run = trials.get(index);
        int insertion = switch (run.course()) {
            case NEW_WALL -> 12;
            case LATE_WALL -> 28;
            default -> -1;
        };
        if (elapsed == insertion) {
            wallTick = elapsed;
            zAtInsertion = mob.getZ();
            wall();
        }
        if (run.engine() == Engine.VANILLA && (!vanillaStarted || elapsed % 20 == 0)) {
            long start = System.nanoTime();
            var navig = mob.getNavigation();
            if (navig.isDone()) {
                var path = navig.createPath(goal, 0);
                if (path != null) {
                    vanillaStarted = navig.moveTo(path, SPEED);
                }
            }
            issueNanos += System.nanoTime() - start;
        } else if (run.engine() == Engine.AZURECORTEX) {
            var start = System.nanoTime();
            azureCooldown.tick();
            if (!azureRunning && elapsed % 20 == 0) {
                azureBoard.set(CommonBlackboardKeys.DESTINATION, goal);
                azureAction.start(mob, azureBoard, azureCooldown);
                azureRunning = true;
            }
            if (azureRunning) {
                var status = azureAction.tick(mob, azureBoard, azureCooldown);
                if (!(status instanceof ActionOutcome.Running<?>)) {
                    azureRunning = false;
                }
            }
            issueNanos += System.nanoTime() - start;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (api == null) {
            return;
        }
        if (loading > 0) {
            loading--;
            return;
        }
        if (mob != null) {
            long spent = System.nanoTime() - started;
            peakNanos = Math.max(peakNanos, spent);
            totalNanos += spent;
            var position = mob.position();
            distance += position.distanceTo(previous);
            previous = position;
            elapsed++;
            if (wallTick >= 0 && lateralDelay < 0 && Math.abs(position.z - zAtInsertion) >= 0.25) {
                lateralDelay = elapsed - wallTick;
            }
            if (firstProgress == 0 && position.distanceToSqr(center(departure)) >= 0.25) {
                firstProgress = elapsed;
            }
            if (mob.horizontalCollision) {
                collisions++;
            }
            var remaining = position.distanceTo(center(goal));
            if (firstWithinTwo == 0 && remaining <= 2.0) {
                firstWithinTwo = elapsed;
            }
            if (agent != null) {
                issueNanos += api.stats().nanos();
            }
            boolean arrived = remaining * remaining < 0.40;
            if (!arrived && elapsed < TIMEOUT) {
                return;
            }
            var run = trials.get(index);
            System.out.printf(Locale.ROOT, "OBS_NAV %s,%s,%d,%s,%d,%d,%d,%.3f,%.3f,%d,%.4f,%.4f,%.4f,%d%n",
                    run.course().name() + (run.reverse() ? "_REVERSE" : ""), run.engine(), run.repeat(), arrived, elapsed, firstProgress, firstWithinTwo,
                    distance, remaining, collisions, totalNanos / (elapsed * 1_000_000.0),
                    peakNanos / 1_000_000.0, issueNanos / 1_000_000.0, lateralDelay);
            if (agent != null) {
                // 2.2.0 diagnostics: planning work behind the trial (searches include local repairs).
                var diagnostics = agent.movement().diagnostics();
                System.out.printf(Locale.ROOT, "OBS_NAV_DIAG %s,%s,%d,%d,%d,%d,%d,%d,%d,%s%n",
                        run.course().name() + (run.reverse() ? "_REVERSE" : ""), run.engine(), run.repeat(),
                        diagnostics.searches(), diagnostics.repairs(), diagnostics.repaired(), diagnostics.replans(),
                        diagnostics.failures(), diagnostics.expansions(), diagnostics.lastFailure());
                agent.detach();
                agent = null;
            }
            if (azureAction != null) {
                azureAction.stop(mob, azureBoard, azureCooldown, ActionStatus.INTERRUPTED);
                azureAction = null;
            }
            mob.discard();
            mob = null;
        }
        if (++index == trials.size()) {
            api = null;
            event.getServer().halt(false);
            return;
        }
        prepare(trials.get(index));
    }
}
