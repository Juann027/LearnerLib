package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.NavigationProfile;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Terrain geometry and entity matrix for 2.2.0. Every course is built in lane coordinates and
 * rotated through the four horizontal directions, so stairs and doors face every orientation.
 * Each trial records the physically expected outcome; a correct refusal counts as correct.
 * Both navigators get the same mob, spawn, goal, speed and timeout.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class GeometryBenchmark {
    private static final int TIMEOUT = 400;
    private static final double SPEED = 1.0;
    private static final int LENGTH = 18;
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "geometry_benchmark");
    private static final Observatory.Settings SETTINGS = new Observatory.Settings(1, 1, 24, false, false, false);
    private static final List<Trial> trials = new ArrayList<>();
    private static ServerLevel level;
    private static Observatory api;
    private static BlockPos base;
    private static int index = -1;
    private static int loading = 40;
    private static long started;
    private static Trial trial;
    private static Mob mob;
    private static Observatory.Agent agent;
    private static BlockPos goal;
    private static Vec3 previous;
    private static double distance;
    private static int elapsed;
    private static int collisions;
    private static long issueNanos;
    private static boolean vanillaStarted;
    private static int firstMoving;
    private static Lane lane;

    enum Body { CHICKEN, PIG, ZOMBIE, SPIDER, RAVAGER, ZOMBIE_OPENER }

    /** Courses with the bodies they are run with and whether each body can physically complete them. */
    enum Course {
        STAIRS(3), CORNER_STAIRS(3), MIXED_LEVELS(3), PARTIAL_SURFACES(3), UNEVEN(3), DROP_THREE(3),
        DROP_FIVE(3), OPEN_DOOR(1), CLOSED_DOOR(1), FENCE_GATE_OPEN(1), FENCE_GATE_CLOSED(1),
        LOW_TRAPDOORS(1), FENCE_SLALOM(5), TWO_WIDE_GAP(5), ONE_WIDE_GAP(5);

        final int width;

        Course(int width) {
            this.width = width;
        }

        List<Body> bodies() {
            return switch (this) {
                case STAIRS -> List.of(Body.CHICKEN, Body.PIG, Body.ZOMBIE, Body.SPIDER, Body.RAVAGER);
                case CORNER_STAIRS, MIXED_LEVELS, PARTIAL_SURFACES, UNEVEN -> List.of(Body.PIG, Body.ZOMBIE, Body.RAVAGER);
                case DROP_THREE, DROP_FIVE -> List.of(Body.PIG, Body.ZOMBIE);
                case OPEN_DOOR, FENCE_GATE_OPEN, FENCE_GATE_CLOSED -> List.of(Body.CHICKEN, Body.PIG, Body.ZOMBIE);
                case CLOSED_DOOR -> List.of(Body.ZOMBIE, Body.ZOMBIE_OPENER);
                case LOW_TRAPDOORS -> List.of(Body.PIG, Body.ZOMBIE);
                case FENCE_SLALOM -> List.of(Body.PIG, Body.ZOMBIE, Body.SPIDER);
                case TWO_WIDE_GAP, ONE_WIDE_GAP -> List.of(Body.ZOMBIE, Body.SPIDER, Body.RAVAGER);
            };
        }

        /** Physical expectation: can this body reach the goal without breaking or teleporting? */
        boolean traversable(Body body) {
            return switch (this) {
                case DROP_FIVE, FENCE_GATE_CLOSED -> false;
                case OPEN_DOOR -> body != Body.PIG;           // A 0.9 body touches the open leaf in a one-wide lane.
                case CLOSED_DOOR -> body == Body.ZOMBIE_OPENER;
                case LOW_TRAPDOORS -> body == Body.PIG;        // 1.95 tall bodies do not fit under 1.8125 blocks.
                case ONE_WIDE_GAP -> body == Body.ZOMBIE;      // 1.4 and 1.95 bodies do not fit one block.
                // The slalom openings are one block wide (2.2.0 correction: the first run expected the
                // 1.4 spider to pass; vanilla spiders only pass by climbing, which is not modelled).
                case FENCE_SLALOM -> body != Body.SPIDER;
                default -> true;
            };
        }
    }

    enum Engine { VANILLA, OBSERVATORY }

    record Trial(Course course, Body body, Direction direction, Engine engine) {}

    /** Lane coordinates: forward along the direction, lateral to its clockwise side, up. */
    record Lane(BlockPos origin, Direction forward) {
        BlockPos at(int along, int up, int side) {
            var right = forward.getClockWise();
            return origin.relative(forward, along).relative(right, side).above(up);
        }
    }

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
        base = new BlockPos((spawn.getX() >> 4 << 4) + 8, spawn.getY() + 20, (spawn.getZ() >> 4 << 4) + 8);
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) {
                level.setChunkForced((base.getX() >> 4) + cx, (base.getZ() >> 4) + cz, true);
            }
        }
        String only = System.getenv("OBS_GEOMETRY_COURSE");
        int repeats = Integer.parseInt(System.getenv().getOrDefault("OBS_GEOMETRY_REPEATS", "1"));
        for (int repeat = 0; repeat < repeats; repeat++) {
            for (var course : Course.values()) {
                if (only != null && !only.equals(course.name())) continue;
                for (var body : course.bodies()) {
                    for (var direction : Direction.Plane.HORIZONTAL) {
                        for (int order = 0; order < 2; order++) {
                            var engine = Engine.values()[(order + repeat + direction.get2DDataValue()) % 2];
                            if (body == Body.ZOMBIE_OPENER && engine == Engine.VANILLA) continue; // No vanilla door goal.
                            trials.add(new Trial(course, body, direction, engine));
                        }
                    }
                }
            }
        }
        System.out.println("OBS_GEOMETRY course,body,direction,engine,expected,arrived,correct,ticks,first_moving_tick,distance,goal_error,collision_ticks,searches,repairs,failures,last_failure,adapter_ms");
    }

    private static void clear() {
        for (int x = -22; x <= 22; x++) {
            for (int z = -22; z <= 22; z++) {
                level.setBlock(base.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 2);
                for (int y = 0; y <= 8; y++) {
                    level.setBlock(base.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
                }
            }
        }
    }

    private static void set(int along, int up, int side, BlockState state) {
        level.setBlock(lane.at(along, up, side), state, 2);
    }

    private static BlockState stair(Direction facing, StairsShape shape) {
        return Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.SHAPE, shape);
    }

    /** Builds walls around the lane and the course geometry; returns the goal height in blocks. */
    private static int build(Course course) {
        int half = course.width / 2;
        for (int along = -3; along <= LENGTH + 2; along++) {
            for (int up = 0; up < 7; up++) {
                set(along, up, -half - 1, Blocks.STONE.defaultBlockState());
                set(along, up, half + 1, Blocks.STONE.defaultBlockState());
                if (along == -3 || along == LENGTH + 2) {
                    for (int side = -half; side <= half; side++) set(along, up, side, Blocks.STONE.defaultBlockState());
                }
            }
        }
        var f = lane.forward();
        int rise = 0;
        switch (course) {
            case STAIRS -> {
                for (int side = -half; side <= half; side++) {
                    for (int step = 0; step < 3; step++) {
                        for (int up = 0; up < step; up++) set(8 + step, up, side, Blocks.STONE.defaultBlockState());
                        set(8 + step, step, side, stair(f, StairsShape.STRAIGHT));
                    }
                    for (int along = 11; along <= LENGTH + 1; along++) {
                        for (int up = 0; up < 3; up++) set(along, up, side, Blocks.STONE.defaultBlockState());
                    }
                }
                rise = 3;
            }
            case CORNER_STAIRS -> {
                // Inner and outer corner shapes as the only steps, across the full lane width.
                for (int side = -half; side <= half; side++) {
                    set(7, 0, side, stair(f, StairsShape.INNER_LEFT));
                    set(8, 0, side, Blocks.STONE.defaultBlockState());
                    set(8, 1, side, stair(f, StairsShape.OUTER_RIGHT));
                    for (int along = 9; along <= LENGTH + 1; along++) {
                        set(along, 0, side, Blocks.STONE.defaultBlockState());
                        set(along, 1, side, Blocks.STONE.defaultBlockState());
                    }
                }
                rise = 2;
            }
            case MIXED_LEVELS -> {
                for (int side = -half; side <= half; side++) {
                    set(6, 0, side, Blocks.STONE_SLAB.defaultBlockState());
                    set(7, 0, side, stair(f, StairsShape.STRAIGHT));
                    set(8, 0, side, Blocks.STONE.defaultBlockState());
                    set(8, 1, side, Blocks.STONE_SLAB.defaultBlockState());
                    set(9, 0, side, Blocks.STONE.defaultBlockState());
                    set(9, 1, side, stair(f, StairsShape.STRAIGHT));
                    for (int along = 10; along <= LENGTH + 1; along++) {
                        set(along, 0, side, Blocks.STONE.defaultBlockState());
                        set(along, 1, side, Blocks.STONE.defaultBlockState());
                    }
                }
                rise = 2;
            }
            case PARTIAL_SURFACES -> {
                for (int side = -half; side <= half; side++) {
                    int along = 3;
                    for (int layers = 2; layers <= 8; layers += 2) {
                        set(along++, 0, side, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers));
                    }
                    set(along++, 0, side, Blocks.WHITE_CARPET.defaultBlockState());
                    set(along++, 0, side, Blocks.OAK_TRAPDOOR.defaultBlockState());
                    set(along++, 0, side, Blocks.STONE_SLAB.defaultBlockState());
                    set(along++, 0, side, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3));
                    set(along++, 0, side, Blocks.DAYLIGHT_DETECTOR.defaultBlockState());
                }
            }
            case UNEVEN -> {
                int[] heights = {0, 0, 1, 1, 2, 1, 1, 0, 1, 2, 2, 3, 2, 1, 1, 0, 0, 0, 0, 0};
                for (int along = 0; along <= LENGTH + 1; along++) {
                    int h = heights[Math.min(along, heights.length - 1)];
                    for (int side = -half; side <= half; side++) {
                        int height = Math.max(0, h + (side == half && along % 3 == 0 ? 1 : 0));
                        for (int up = 0; up < height; up++) set(along, up, side, Blocks.DIRT.defaultBlockState());
                        if (along % 4 == 2 && height > 0 && side == -half) {
                            set(along, height, side, Blocks.STONE_SLAB.defaultBlockState());
                        }
                    }
                }
            }
            case DROP_THREE, DROP_FIVE -> {
                int height = course == Course.DROP_THREE ? 3 : 5;
                for (int along = -2; along <= 8; along++) {
                    for (int side = -half; side <= half; side++) {
                        for (int up = 0; up < height; up++) set(along, up, side, Blocks.STONE.defaultBlockState());
                    }
                }
                rise = -height;
            }
            case OPEN_DOOR, CLOSED_DOOR -> {
                var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, f)
                        .setValue(DoorBlock.OPEN, course == Course.OPEN_DOOR);
                set(8, 0, 0, door);
                set(8, 1, 0, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            }
            case FENCE_GATE_OPEN, FENCE_GATE_CLOSED -> set(8, 0, 0, Blocks.OAK_FENCE_GATE.defaultBlockState()
                    .setValue(FenceGateBlock.FACING, f).setValue(FenceGateBlock.OPEN, course == Course.FENCE_GATE_OPEN));
            case LOW_TRAPDOORS -> {
                for (int along = 6; along <= 10; along++) {
                    set(along, 1, 0, Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP));
                }
            }
            case FENCE_SLALOM -> {
                for (int side = -half; side <= half; side++) {
                    if (side != half) set(5, 0, side, Blocks.OAK_FENCE.defaultBlockState());
                    if (side != -half) set(9, 0, side, Blocks.COBBLESTONE_WALL.defaultBlockState());
                    if (side != half) set(13, 0, side, Blocks.OAK_FENCE.defaultBlockState());
                }
            }
            case TWO_WIDE_GAP, ONE_WIDE_GAP -> {
                for (int side = -half; side <= half; side++) {
                    if (side != 0 && (side != 1 || course == Course.ONE_WIDE_GAP)) {
                        for (int up = 0; up < 4; up++) set(9, up, side, Blocks.STONE.defaultBlockState());
                    }
                }
            }
        }
        return rise;
    }

    private static void prepare(Trial run) {
        clear();
        lane = new Lane(base.relative(run.direction().getOpposite(), 8), run.direction());
        int rise = build(run.course());
        var departure = lane.at(0, Math.max(0, -rise), 0);
        goal = lane.at(LENGTH, Math.max(0, rise), 0);
        if (run.course() == Course.UNEVEN) {
            departure = lane.at(0, 0, 0);
            goal = lane.at(LENGTH, 0, 0);
        }
        mob = switch (run.body()) {
            case CHICKEN -> EntityType.CHICKEN.create(level);
            case PIG -> EntityType.PIG.create(level);
            case ZOMBIE, ZOMBIE_OPENER -> EntityType.ZOMBIE.create(level);
            case SPIDER -> EntityType.SPIDER.create(level);
            case RAVAGER -> EntityType.RAVAGER.create(level);
        };
        mob.goalSelector.removeAllGoals(goal -> true);
        mob.targetSelector.removeAllGoals(goal -> true);
        mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(48);
        mob.setInvulnerable(true);
        mob.setPersistenceRequired();
        mob.setSilent(true);
        var start = surface(departure);
        mob.moveTo(start.x, start.y, start.z, run.direction().toYRot(), 0);
        if (!level.addFreshEntity(mob)) {
            throw new IllegalStateException("Benchmark entity could not be added");
        }
        mob.setOnGround(true);
        trial = run;
        previous = mob.position();
        elapsed = 0;
        distance = 0;
        collisions = 0;
        issueNanos = 0;
        firstMoving = -1;
        vanillaStarted = false;
        if (run.engine() == Engine.OBSERVATORY) {
            agent = api.attach(mob, ID, SETTINGS, current -> {
                current.movement().moveTo(goal, RouteSearch.Mode.GROUND, SPEED);
                return Cognition.Status.RUNNING;
            });
            if (run.body() == Body.ZOMBIE_OPENER) {
                agent.movement().profile(NavigationProfile.of(mob).withDoors(pos -> true));
            }
        }
    }

    /** Feet position on the collision surface of a cell. */
    private static Vec3 surface(BlockPos pos) {
        var center = Vec3.atBottomCenterOf(pos);
        var below = level.getBlockState(pos.below()).getCollisionShape(level, pos.below());
        var here = level.getBlockState(pos).getCollisionShape(level, pos);
        double y = pos.getY();
        if (!here.isEmpty() && here.max(Direction.Axis.Y) < 1) {
            y += here.max(Direction.Axis.Y);
        } else if (!below.isEmpty() && below.max(Direction.Axis.Y) > 1) {
            y += below.max(Direction.Axis.Y) - 1;
        }
        return new Vec3(center.x, y, center.z);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        started = System.nanoTime();
        if (mob == null || trial.engine() != Engine.VANILLA || (vanillaStarted && elapsed % 20 != 0)) {
            return;
        }
        long start = System.nanoTime();
        var navigation = mob.getNavigation();
        if (navigation.isDone()) {
            var path = navigation.createPath(goal, 0);
            if (path != null) {
                vanillaStarted = navigation.moveTo(path, SPEED);
            }
        }
        issueNanos += System.nanoTime() - start;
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
            var position = mob.position();
            distance += position.distanceTo(previous);
            previous = position;
            elapsed++;
            if (mob.horizontalCollision) {
                collisions++;
            }
            if (agent != null) {
                issueNanos += api.stats().nanos();
                if (firstMoving < 0 && agent.movement().state() == Movement.State.MOVING) {
                    firstMoving = elapsed;
                }
            } else if (firstMoving < 0 && !mob.getNavigation().isDone()) {
                firstMoving = elapsed;
            }
            var target = surface(goal);
            double remaining = position.distanceTo(target);
            boolean arrived = remaining * remaining < 0.40;
            boolean refused = agent != null && agent.movement().state() == Movement.State.BLOCKED && elapsed >= 120;
            if (!arrived && elapsed < TIMEOUT && !refused) {
                return;
            }
            boolean expected = trial.course().traversable(trial.body());
            var diagnostics = agent == null ? null : agent.movement().diagnostics();
            System.out.printf(Locale.ROOT, "OBS_GEOMETRY %s,%s,%s,%s,%s,%s,%s,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%s,%.4f%n",
                    trial.course(), trial.body(), trial.direction(), trial.engine(), expected, arrived, arrived == expected,
                    elapsed, firstMoving, distance, remaining, collisions,
                    diagnostics == null ? -1 : diagnostics.searches(), diagnostics == null ? -1 : diagnostics.repairs(),
                    diagnostics == null ? -1 : diagnostics.failures(),
                    diagnostics == null ? "-" : diagnostics.lastFailure(), issueNanos / 1_000_000.0);
            if (agent != null) {
                agent.detach();
                agent = null;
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
