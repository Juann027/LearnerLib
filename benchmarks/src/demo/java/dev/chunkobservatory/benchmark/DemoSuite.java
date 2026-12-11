package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.SpatialMemory;
import dev.chunkobservatory.api.Squad;
import dev.chunkobservatory.api.Tactics;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Development-only gameplay demonstrations for 2.2.0. Every scenario runs real agents through the
 * public API (Tactics, SpatialMemory, Adaptation, Squad, Evidence) in a dedicated server. Targets are
 * vanilla mobs moved by vanilla navigation; nothing is teleported and no outcome is scripted: the
 * suite only builds the arena, introduces events and records which milestones the agents reached.
 * Output: {@code OBS_DEMO scenario,milestone,reached,tick,detail} and one {@code OBS_DEMO_RESULT}.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class DemoSuite {
    private static ServerLevel level;
    private static Observatory api;
    private static BlockPos base;
    private static final List<Scenario> scenarios = new ArrayList<>();
    private static int index;
    private static int warmup = 40;
    private static final boolean TRACE = System.getenv("OBS_DEMO_TRACE") != null;

    private abstract static class Scenario {
        final String name;
        final int timeout;
        final Map<String, String> milestones = new LinkedHashMap<>();
        final List<Mob> mobs = new ArrayList<>();
        BlockPos origin;
        int tick;

        Scenario(String name, int timeout, String... expected) {
            this.name = name;
            this.timeout = timeout;
            for (var milestone : expected) milestones.put(milestone, null);
        }

        abstract void setup();

        /** Returns true when the scenario has nothing left to show. */
        abstract boolean step();

        void reach(String milestone, String detail, Object... args) {
            if (milestones.get(milestone) == null) {
                milestones.put(milestone, tick + ";" + String.format(Locale.ROOT, detail, args).replace(',', ';'));
            }
        }

        boolean reached(String milestone) {
            return milestones.get(milestone) != null;
        }

        String summary() {
            return "";
        }

        void finish() {
            int ok = 0;
            for (var entry : milestones.entrySet()) {
                var value = entry.getValue();
                if (value != null) ok++;
                String[] parts = value == null ? new String[] {"-1", "not reached"} : value.split(";", 2);
                System.out.printf(Locale.ROOT, "OBS_DEMO %s,%s,%s,%s,%s%n", name, entry.getKey(), value != null, parts[0], parts[1]);
            }
            System.out.printf(Locale.ROOT, "OBS_DEMO_RESULT %s,%d/%d,ticks=%d,%s%n", name, ok, milestones.size(), tick,
                    summary().replace(',', ';'));
            for (var mob : mobs) {
                var agent = api.agent(mob);
                if (agent != null) agent.detach();
                mob.discard();
            }
        }

        BlockPos at(int x, int y, int z) {
            return origin.offset(x, y, z);
        }

        void block(int x, int y, int z, net.minecraft.world.level.block.state.BlockState state) {
            level.setBlock(at(x, y, z), state, 2);
        }

        void wall(int x0, int z0, int x1, int z1, int height) {
            for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++)
                    for (int y = 0; y < height; y++) block(x, y, z, Blocks.STONE.defaultBlockState());
        }

        Mob spawn(EntityType<? extends Mob> type, int x, int z) {
            return spawn(type, x, 0, z);
        }

        Mob spawn(EntityType<? extends Mob> type, int x, int y, int z) {
            var mob = type.create(level);
            mob.moveTo(at(x, 0, z).getX() + 0.5, origin.getY() + y, at(x, 0, z).getZ() + 0.5, 0, 0);
            mob.setPersistenceRequired();
            mob.setSilent(true);
            mob.goalSelector.removeAllGoals(goal -> true);
            mob.targetSelector.removeAllGoals(goal -> true);
            if (!level.addFreshEntity(mob)) throw new IllegalStateException("spawn failed");
            mobs.add(mob);
            return mob;
        }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        var server = event.getServer();
        level = server.overworld();
        api = Observatory.get(server);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DOFIRETICK).set(false, server);
        level.setDayTime(6000);
        var spawn = level.getSharedSpawnPos();
        base = new BlockPos((spawn.getX() >> 4 << 4) + 8, spawn.getY(), (spawn.getZ() >> 4 << 4) + 8);
        for (int cx = -3; cx <= 3; cx++)
            for (int cz = -3; cz <= 3; cz++)
                level.setChunkForced((base.getX() >> 4) + cx, (base.getZ() >> 4) + cz, true);
        String only = System.getenv("OBS_DEMO_SCENARIO");
        for (var scenario : List.of(new Companion(), new Investigator(), new Territorial(), new Tactical(), new Group())) {
            if (only == null || only.equals(scenario.name)) scenarios.add(scenario);
        }
        System.out.println("OBS_DEMO scenario,milestone,reached,tick,detail");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void tick(ServerTickEvent.Post event) {
        if (api == null) return;
        if (warmup > 0) {
            if (--warmup == 0) prepare(scenarios.get(0));
            return;
        }
        var scenario = scenarios.get(index);
        scenario.tick++;
        boolean done;
        try {
            done = scenario.step() || scenario.tick >= scenario.timeout;
        } catch (RuntimeException failure) {
            failure.printStackTrace();
            scenario.milestones.put("no_exception", null);
            done = true;
        }
        if (!done) return;
        scenario.finish();
        if (++index == scenarios.size()) {
            api = null;
            event.getServer().halt(false);
            return;
        }
        prepare(scenarios.get(index));
    }

    private static void prepare(Scenario scenario) {
        scenario.origin = base.offset(-40, 0, -40);
        for (int x = -2; x <= 82; x++)
            for (int z = -2; z <= 82; z++) {
                var pos = scenario.origin.offset(x, 0, z);
                level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 2);
                for (int y = 0; y < 6; y++) level.setBlock(pos.above(y), Blocks.AIR.defaultBlockState(), 2);
            }
        scenario.origin = scenario.origin.offset(30, 0, 30);
        scenario.setup();
    }

    private static boolean within(Mob mob, Vec3 point, double distance) {
        return mob.position().distanceTo(point) <= distance;
    }

    private static Vec3 center(BlockPos pos) {
        return Vec3.atBottomCenterOf(pos);
    }

    /** Moves a vanilla mob along waypoints with its own navigation; dwell ticks at each. */
    private static final class Walker {
        final Mob mob;
        final List<BlockPos> waypoints;
        final int[] dwell;
        final double speed;
        int next;
        int wait;

        Walker(Mob mob, List<BlockPos> waypoints, int[] dwell, double speed) {
            this.mob = mob;
            this.waypoints = waypoints;
            this.dwell = dwell;
            this.speed = speed;
        }

        void tick() {
            if (next >= waypoints.size()) return;
            var goal = waypoints.get(next);
            if (mob.blockPosition().closerThan(goal, 1.2)) {
                if (wait++ >= dwell[next]) {
                    next++;
                    wait = 0;
                }
                return;
            }
            if (mob.getNavigation().isDone()) mob.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, speed);
        }

        boolean finished() {
            return next >= waypoints.size();
        }
    }

    // =========================================================================== Scenario 1

    /**
     * Companion: follows a walking target over steps, loses sight when the target walks behind a
     * wall, investigates the last known position, avoids campfires placed on its way, resumes
     * following and reacquires the target.
     */
    private static final class Companion extends Scenario {
        static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_companion");
        Mob companion;
        Mob target;
        Walker walker;
        Observatory.Agent agent;
        Tactics.Investigation investigation;
        Tactics.Resumable resumable;
        boolean lost;
        int unseen;
        int hazardContacts;
        BlockPos hazard;
        int interruptions;

        Companion() {
            super("companion", 1600, "followed", "complex_terrain", "lost_contact", "investigated_last_known",
                    "danger_remembered", "danger_avoided", "resumed_objective", "reacquired");
        }

        @Override void setup() {
            // A raised step platform with stairs on both sides, then a wall hiding an alcove.
            for (int z = -3; z <= 3; z++) {
                block(6, 0, z, Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
                block(7, 0, z, Blocks.STONE.defaultBlockState());
                block(8, 0, z, Blocks.STONE.defaultBlockState());
                block(9, 0, z, Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST));
            }
            wall(16, -1, 16, 12, 3);    // Long wall: the alcove east of it is hidden from the west side.
            wall(17, 12, 22, 12, 3);
            target = spawn(EntityType.ZOMBIE, 3, 0);
            target.setInvulnerable(true);
            companion = spawn(EntityType.WOLF, 0, 0);
            companion.setInvulnerable(true);
            walker = new Walker(target, List.of(at(13, 0, 0), at(19, 0, -4), at(19, 0, 9), at(4, 0, 9)),
                    new int[] {20, 0, 260, 0}, 1.8);
            var subject = target.getUUID();
            investigation = Tactics.investigate(Tactics.lead(current -> subject), new Tactics.Search(1.0, 6, 6, 80, 900, 0.01));
            var pursue = Tactics.pursue(current -> subject, new Tactics.Pursuit(0.9, 2.5, 2.0));
            Cognition.Action<Observatory.Agent> follow = current -> {
                var estimate = current.evidence().estimate(subject, current.now());
                if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                    investigation.stop(current);
                    var status = pursue.tick(current);
                    if (status == Cognition.Status.SUCCESS) current.movement().stop();
                    return Cognition.Status.RUNNING;
                }
                pursue.stop(current);
                investigation.tick(current);
                return Cognition.Status.RUNNING;
            };
            var retreat = Tactics.retreat(current -> hazard == null ? null : center(hazard), 4, 1.1);
            resumable = Tactics.resumable(follow,
                    current -> hazard != null && current.mob().position().distanceTo(center(hazard)) < 2.2, retreat);
            agent = api.attach(companion, ID, Observatory.Settings.COMPANION, current -> {
                perceiveHazards(current);
                resumable.tick(current);
                return Cognition.Status.RUNNING;
            });
            agent.visionTargets(LivingEntity.class, entity -> entity.getUUID().equals(subject));
            Tactics.avoidRemembered(agent);
        }

        /** Consumer perception: campfires within six blocks become DANGER memories. */
        private void perceiveHazards(Observatory.Agent current) {
            var center = current.mob().blockPosition();
            for (var pos : BlockPos.betweenClosed(center.offset(-6, -1, -6), center.offset(6, 1, 6))) {
                if (level.getBlockState(pos).getBlock() instanceof CampfireBlock) {
                    current.memory().remember(SpatialMemory.Kind.DANGER, level.dimension(), pos.immutable(),
                            SpatialMemory.Source.PERCEIVED, 0.9, current.now(), 2400);
                }
            }
        }

        @Override boolean step() {
            walker.tick();
            long now = agent.now();
            var estimate = agent.evidence().estimate(target.getUUID(), now);
            if (TRACE && tick >= 30 && tick <= 70) {
                System.out.printf(Locale.ROOT, "OBS_DEMO_PATH t%d c(%.2f %.2f %.2f) origin %s rem %s state %s%n", tick,
                        companion.getX() - origin.getX(), companion.getY() - origin.getY(), companion.getZ() - origin.getZ(),
                        investigation.origin() == null ? null : investigation.origin().subtract(Vec3.atLowerCornerOf(origin)),
                        agent.movement().remaining().stream().map(p -> p.subtract(origin).toShortString()).toList(),
                        agent.movement().state());
            }
            if (TRACE && tick <= 200 && tick % 4 == 0) {
                var d = agent.movement().diagnostics();
                System.out.printf(Locale.ROOT, "OBS_DEMO_DIAG t%d c(%.2f %.2f %.2f) state %s rem %d searches %d exp %d replans %d repairs %d inv %s pursueGoalDist %.1f%n",
                        tick, companion.getX() - origin.getX(), companion.getY() - origin.getY(), companion.getZ() - origin.getZ(),
                        agent.movement().state(), agent.movement().remaining().size(), d.searches(), d.expansions(), d.replans(),
                        d.repairs(), investigation.phase(), companion.distanceTo(target));
            }
            if (TRACE && tick % 20 == 0) {
                System.out.printf(Locale.ROOT, "OBS_DEMO_TRACE companion t%d c(%.1f %.1f %.1f) target(%.1f %.1f %.1f) wp%d est %s state %s fail %s inv %s%n",
                        tick, companion.getX() - origin.getX(), companion.getY() - origin.getY(), companion.getZ() - origin.getZ(),
                        target.getX() - origin.getX(), target.getY() - origin.getY(), target.getZ() - origin.getZ(), walker.next,
                        estimate == null ? null : estimate.knowledge(), agent.movement().state(), agent.movement().failure(),
                        investigation.phase());
            }
            boolean observed = estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED;
            double gap = companion.distanceTo(target);
            if (observed && gap < 5 && tick > 20) reach("followed", "distance %.1f", gap);
            if (companion.getY() >= origin.getY() + 0.9 && companion.getX() > at(6, 0, 0).getX()) {
                reach("complex_terrain", "climbed step platform y %.2f", companion.getY() - origin.getY());
            }
            unseen = observed ? 0 : unseen + 1;
            if (reached("followed") && unseen >= 20 && !lost) {
                lost = true;
                reach("lost_contact", "unseen 20 ticks knowledge %s", estimate == null ? null : estimate.knowledge());
            }
            if (lost && (investigation.phase() == Tactics.Phase.APPROACH || investigation.phase() == Tactics.Phase.SEARCH)) {
                reach("investigated_last_known", "phase %s origin %s", investigation.phase(),
                        investigation.origin() == null ? null : BlockPos.containing(investigation.origin()).toShortString());
            }
            if (lost && observed) {
                reach("reacquired", "distance %.1f after investigation visited %d points", gap, investigation.visited());
                lost = false;
            }
            // Introduce danger once the companion is following again after the investigation.
            if (hazard == null && reached("reacquired") && walker.next >= 3) {
                var ahead = companion.blockPosition().relative(Direction.WEST, 3);
                hazard = new BlockPos(ahead.getX(), origin.getY(), ahead.getZ());
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++)
                        level.setBlock(hazard.offset(dx, 0, dz), Blocks.CAMPFIRE.defaultBlockState(), 3);
            }
            if (hazard != null) {
                var box = new AABB(hazard).inflate(1, 0, 1);
                if (companion.getBoundingBox().intersects(box)) hazardContacts++;
                if (agent.memory().near(SpatialMemory.Kind.DANGER, level.dimension(), hazard, 2, now) > 0) {
                    reach("danger_remembered", "danger memory at %s", hazard.toShortString());
                }
            }
            if (hazard != null && walker.finished() && observed && gap < 5) {
                if (hazardContacts == 0) reach("danger_avoided", "no contact with the campfires");
                reach("resumed_objective", "following after danger; interruptions %d", resumable.interruptions());
                return true;
            }
            return false;
        }

        @Override String summary() {
            var d = companion.isAlive() ? agent.movement().diagnostics() : null;
            return String.format(Locale.ROOT, "hazard contacts %d interruptions %d searches %d repairs %d memory %d",
                    hazardContacts, resumable.interruptions(), d == null ? -1 : d.searches(), d == null ? -1 : d.repairs(),
                    agent.memory().size());
        }
    }

    // =========================================================================== Scenario 2

    /** Investigator: hears a vibration, approaches, searches, updates on a new sound, then gives up. */
    private static final class Investigator extends Scenario {
        static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_investigator");
        final UUID source = new UUID(42, 42);
        Mob creature;
        Observatory.Agent agent;
        Tactics.Investigation investigation;
        double confidenceBefore = -1;
        int secondSignal = -1;
        String knowledge = "";

        Investigator() {
            super("investigator", 1800, "perceived", "moved_to_source", "searched_area", "confidence_updated", "abandoned",
                    "no_omniscience");
        }

        @Override void setup() {
            creature = spawn(EntityType.ZOMBIE, 0, 0);
            creature.setInvulnerable(true);
            investigation = Tactics.investigate(Tactics.lead(current -> source), new Tactics.Search(1.0, 5, 4, 80, 1200, 0.01));
            agent = api.attach(creature, ID, new Observatory.Settings(2, 2, 32, false, true, false), current -> {
                if (current.evidence().estimate(source, current.now()) != null || investigation.phase() == Tactics.Phase.APPROACH
                        || investigation.phase() == Tactics.Phase.SEARCH) {
                    investigation.tick(current);
                }
                return Cognition.Status.RUNNING;
            });
        }

        @Override boolean step() {
            long now = agent.now();
            if (tick == 20) {
                api.signal(level, source, center(at(16, 0, 4)), Evidence.Sense.VIBRATION, 24);
                if (agent.evidence().estimate(source, now) == null) {
                    reach("no_omniscience", "no estimate of the source before its first sound");
                }
            }
            var estimate = agent.evidence().estimate(source, now);
            if (estimate != null) {
                knowledge = estimate.knowledge().name();
                reach("perceived", "knowledge %s confidence %.3f", estimate.knowledge(), estimate.confidence());
            }
            if (within(creature, center(at(16, 0, 4)), 2.5)) reach("moved_to_source", "at the vibration");
            if (investigation.visited() >= 2) reach("searched_area", "visited %d search points", investigation.visited());
            if (reached("searched_area") && secondSignal < 0) {
                confidenceBefore = estimate == null ? 0 : estimate.confidence();
                api.signal(level, source, center(at(20, 0, -8)), Evidence.Sense.HEARING, 24);
                secondSignal = tick;
            }
            if (secondSignal > 0 && tick == secondSignal + 3 && estimate != null && estimate.confidence() > confidenceBefore) {
                reach("confidence_updated", "confidence %.3f -> %.3f restarts %d", confidenceBefore, estimate.confidence(),
                        investigation.restarts());
            }
            if (secondSignal > 0 && investigation.phase() == Tactics.Phase.ABANDONED) {
                reach("abandoned", "visited %d skipped %d confidence %.3f", investigation.visited(), investigation.skipped(),
                        investigation.confidence());
                return true;
            }
            return false;
        }

        @Override String summary() {
            return "phase " + investigation.phase() + " restarts " + investigation.restarts() + " knowledge " + knowledge
                    + " searched memories " + agent.memory().recall(SpatialMemory.Kind.SEARCHED, level.dimension(), agent.now()).size();
        }
    }

    // =========================================================================== Scenario 3

    /**
     * Territorial: patrols waypoints given by the consumer, one of which is walled in; the failed
     * route is remembered and skipped on later laps. A block broken inside the territory (reported by
     * the consumer as a sound) is investigated; an injury sends the creature back to its den.
     */
    private static final class Territorial extends Scenario {
        static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_territorial");
        final UUID intruder = new UUID(77, 77);
        Mob guardian;
        Observatory.Agent agent;
        Cognition.Action<Observatory.Agent> patrol;
        Tactics.Investigation investigation;
        BlockPos den;
        BlockPos sealed;
        int laps;
        int failuresAtLapTwo = -1;
        boolean injured;
        int brokeAt = -1;
        boolean returning;

        Territorial() {
            super("territorial", 3000, "permitted_context", "patrolled", "invalid_route_remembered", "invalid_route_skipped",
                    "reacted_to_activity", "returned_to_safe");
        }

        @Override void setup() {
            den = at(-6, 0, 0);
            sealed = at(8, 0, 8);
            wall(7, 7, 9, 9, 3);
            level.setBlock(sealed, Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(sealed.above(), Blocks.AIR.defaultBlockState(), 2);
            block(0, 0, 10, Blocks.OAK_LOG.defaultBlockState());
            guardian = spawn(EntityType.ZOMBIE, -6, 0);
            guardian.setInvulnerable(true);
            var route = List.of(at(8, 0, -8), sealed, at(-8, 0, 8), at(-8, 0, -8));
            patrol = Tactics.patrol(route, 1.0, 10);
            investigation = Tactics.investigate(Tactics.lead(current -> intruder), new Tactics.Search(1.0, 4, 3, 60, 600, 0.01));
            agent = api.attach(guardian, ID, Observatory.Settings.STANDARD, current -> {
                if (injured) {
                    var safe = current.memory().nearest(SpatialMemory.Kind.SAFE, level.dimension(), current.mob().blockPosition(),
                            current.now(), 0.1);
                    if (safe != null) {
                        returning = true;
                        current.movement().moveTo(safe.pos(), dev.chunkobservatory.api.RouteSearch.Mode.GROUND, 1.0);
                    }
                    return Cognition.Status.RUNNING;
                }
                var lead = current.evidence().estimate(intruder, current.now());
                if (lead != null || investigation.phase() == Tactics.Phase.APPROACH || investigation.phase() == Tactics.Phase.SEARCH) {
                    patrol.stop(current);
                    investigation.tick(current);
                    return Cognition.Status.RUNNING;
                }
                patrol.tick(current);
                return Cognition.Status.RUNNING;
            });
            // Explicitly permitted context: the consumer hands the creature its den.
            agent.memory().remember(SpatialMemory.Kind.SAFE, level.dimension(), den, SpatialMemory.Source.PROVIDED, 1, agent.now(), 72000);
            Tactics.avoidRemembered(agent);
        }

        @Override boolean step() {
            long now = agent.now();
            if (agent.memory().nearest(SpatialMemory.Kind.SAFE, level.dimension(), den, now, 0.5) != null) {
                reach("permitted_context", "den provided by the consumer at %s", den.toShortString());
            }
            var visited = agent.memory().recall(SpatialMemory.Kind.VISITED, level.dimension(), now);
            int lap = visited.stream().mapToInt(SpatialMemory.Place::reinforcements).max().orElse(-1) + 1;
            laps = Math.max(laps, lap);
            if (visited.size() >= 3) reach("patrolled", "visited %d waypoints", visited.size());
            if (agent.memory().near(SpatialMemory.Kind.NAVIGATION_FAILURE, level.dimension(), sealed, 2, now) > 0) {
                reach("invalid_route_remembered", "failure memory at the sealed waypoint");
            }
            int failures = agent.movement().diagnostics().failures();
            if (laps >= 2 && failuresAtLapTwo < 0) failuresAtLapTwo = failures;
            if (laps >= 3 && reached("invalid_route_remembered") && failures == failuresAtLapTwo) {
                reach("invalid_route_skipped", "no new navigation failures over a full lap (total %d)", failures);
            }
            if (reached("invalid_route_skipped") && brokeAt < 0) {
                level.destroyBlock(at(0, 0, 10), false);
                api.signal(level, intruder, center(at(0, 0, 10)), Evidence.Sense.HEARING, 32);
                brokeAt = tick;
            }
            if (brokeAt > 0 && (investigation.phase() == Tactics.Phase.APPROACH || investigation.phase() == Tactics.Phase.SEARCH)) {
                reach("reacted_to_activity", "investigating the broken block (%s)", investigation.phase());
            }
            if (reached("reacted_to_activity") && !injured && within(guardian, center(at(0, 0, 10)), 3)) {
                injured = true; // The consumer's rule: an injury at the intrusion site sends it home.
            }
            if (injured && within(guardian, center(den), 1.5)) {
                reach("returned_to_safe", "back at the den after %d ticks", tick - brokeAt);
                return true;
            }
            return false;
        }

        @Override String summary() {
            return "laps " + laps + " failures " + agent.movement().diagnostics().failures() + " returning " + returning;
        }
    }

    // =========================================================================== Scenario 4

    /**
     * Tactical hostile: prefers charging, but the target stands on an unreachable pillar; after
     * repeated failed charges the learned utility switches to holding a 5-8 block distance. Low health
     * makes it retreat; once healed it resumes holding the band.
     */
    private static final class Tactical extends Scenario {
        static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_tactical");
        Mob attacker;
        Mob target;
        Observatory.Agent agent;
        String choice = "";
        String previousChoice = "";
        int charges;
        int healAt = -1;
        boolean wounded;

        Tactical() {
            super("tactical", 2400, "pursued", "repositioned_around_obstacle", "repeated_failures", "strategy_changed",
                    "kept_distance", "retreated", "resumed_combat");
        }

        @Override void setup() {
            wall(10, 0, 10, 0, 3);           // Pillar
            wall(1, -3, 1, 3, 2);            // Two-high obstacle: blocks movement, not the view of the pillar top
            target = spawn(EntityType.VILLAGER, 10, 3, 0);
            target.setInvulnerable(true);
            target.setNoAi(true);
            attacker = spawn(EntityType.ZOMBIE, -2, 0);
            attacker.setInvulnerable(true);
            var subject = target.getUUID();
            java.util.function.Function<Observatory.Agent, Vec3> where = current -> {
                var estimate = current.evidence().estimate(subject, current.now());
                return estimate == null ? null : estimate.position();
            };
            var charge = Tactics.pursue(current -> subject, new Tactics.Pursuit(1.0, 1.5, 2.0));
            var hold = Tactics.keepDistance(where, 5, 8, 1.0);
            Cognition.Action<Observatory.Agent> named = new Cognition.Action<>() {
                final Cognition.Action<Observatory.Agent> utility = Cognition.utility(List.of(
                        Tactics.learned("charge", current -> 1.0, tagged("charge", charge)),
                        Tactics.learned("hold", current -> 0.7, tagged("hold", hold))), 0.02);

                @Override public Cognition.Status tick(Observatory.Agent current) { return utility.tick(current); }
                @Override public void stop(Observatory.Agent current) { utility.stop(current); }
            };
            var retreat = Tactics.retreat(where, 12, 1.2);
            agent = api.attach(attacker, ID, Observatory.Settings.TACTICAL,
                    Cognition.selector(List.of(
                            Cognition.when(current -> current.healthFraction() < 0.5, tagged("retreat", retreat)),
                            Cognition.when(current -> current.healthFraction() >= 0.5 && where.apply(current) != null, named))));
            agent.visionTargets(LivingEntity.class, entity -> entity.getUUID().equals(subject));
        }

        private Cognition.Action<Observatory.Agent> tagged(String name, Cognition.Action<Observatory.Agent> action) {
            return new Cognition.Action<>() {
                @Override public Cognition.Status tick(Observatory.Agent current) {
                    if (!choice.equals(name)) {
                        previousChoice = choice;
                        choice = name;
                        if (name.equals("charge")) charges++;
                    }
                    var status = action.tick(current);
                    if (name.equals("charge") && status == Cognition.Status.FAILURE) chargeFailures++;
                    if (name.equals("hold") && status == Cognition.Status.SUCCESS) holds++;
                    return status;
                }

                @Override public void stop(Observatory.Agent current) { action.stop(current); }
            };
        }

        int chargeFailures;
        int holds;
        double minX = Double.MAX_VALUE;

        @Override boolean step() {
            long now = agent.now();
            if (choice.equals("charge") && agent.movement().diagnostics().searches() > 0) {
                reach("pursued", "charge requested a route (searches %d state %s)", agent.movement().diagnostics().searches(),
                        agent.movement().state());
            }
            if (attacker.getX() > at(1, 0, 0).getX() + 1.5) {
                reach("repositioned_around_obstacle", "passed the obstacle wall at z %.1f", attacker.getZ() - origin.getZ());
            }
            if (chargeFailures >= 2) reach("repeated_failures", "%d failed charges; charge bias %.2f", chargeFailures,
                    agent.adaptation().bias("charge", now));
            if (reached("repeated_failures") && choice.equals("hold")) {
                reach("strategy_changed", "hold chosen after %d failed charges (charge score %.2f vs hold %.2f)", chargeFailures,
                        agent.adaptation().adjust("charge", 1, now), agent.adaptation().adjust("hold", 0.7, now));
            }
            double d = Math.hypot(attacker.getX() - target.getX(), attacker.getZ() - target.getZ());
            if (reached("strategy_changed") && d >= 5 && d <= 8 && holds > 0) reach("kept_distance", "distance %.2f", d);
            if (reached("kept_distance") && !wounded && healAt < 0) {
                attacker.setInvulnerable(false);
                attacker.setHealth(attacker.getMaxHealth() * 0.3f);
                attacker.setInvulnerable(true);
                wounded = true;
            }
            if (wounded && healAt < 0 && d >= 12) {
                reach("retreated", "distance %.2f at health %.0f%%", d, 100 * attacker.getHealth() / attacker.getMaxHealth());
                attacker.setHealth(attacker.getMaxHealth());
                healAt = tick;
            }
            if (healAt > 0 && tick > healAt + 10 && d >= 5 && d <= 8) {
                reach("resumed_combat", "back in band at %.2f after healing", d);
                return true;
            }
            return false;
        }

        @Override String summary() {
            return String.format(Locale.ROOT, "charges %d charge failures %d holds %d choice %s charge %s hold %s", charges,
                    chargeFailures, holds, choice, agent.adaptation().explain("charge", agent.now()),
                    agent.adaptation().explain("hold", agent.now()));
        }
    }

    // =========================================================================== Scenario 5

    /**
     * Group: four squad members; only the lookout can see the target. The sighting is shared, two
     * members claim the two flanker roles and reserve opposite sides, the fourth investigates the
     * shared lead instead of duplicating a flank.
     */
    private static final class Group extends Scenario {
        static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_group");
        static final ResourceLocation SQUAD = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_pack");
        final List<Observatory.Agent> agents = new ArrayList<>();
        final List<String> roles = new ArrayList<>();
        final List<Integer> sharedAt = new ArrayList<>();
        final List<Integer> observedAt = new ArrayList<>();
        final boolean[] arrived = new boolean[4];
        Mob target;
        Squad squad;

        Group() {
            super("group", 1200, "event_perceived", "evidence_shared", "roles_assigned", "positions_not_duplicated",
                    "bounded_communication");
        }

        @Override void setup() {
            wall(-3, -6, -3, 6, 3);          // Members west of this wall cannot see the target.
            target = spawn(EntityType.VILLAGER, 10, 0);
            target.setInvulnerable(true);
            target.setNoAi(true);
            var subject = target.getUUID();
            squad = api.squad(level, SQUAD);
            int[][] spawns = {{2, 0}, {-8, -3}, {-8, 0}, {-8, 3}};
            for (int i = 0; i < 4; i++) {
                var mob = spawn(EntityType.ZOMBIE, spawns[i][0], spawns[i][1]);
                mob.setInvulnerable(true);
                int self = i;
                roles.add("");
                sharedAt.add(-1);
                observedAt.add(-1);
                var flank = Tactics.flank(current -> {
                    var estimate = current.evidence().estimate(subject, current.now());
                    return estimate == null ? null : estimate.position();
                }, current -> current.squad(SQUAD), 5, 1.0);
                var investigate = Tactics.investigate(Tactics.lead(current -> subject), new Tactics.Search(1.0, 4, 2, 60, 600, 0.01));
                var agent = api.attach(mob, ID, Observatory.Settings.TACTICAL, current -> {
                    var member = current.squad(SQUAD);
                    long now = current.now();
                    for (var observation : member.received(now)) current.evidence().remember(observation);
                    var estimate = current.evidence().estimate(subject, now);
                    if (estimate == null) return Cognition.Status.RUNNING;
                    if (estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                        member.share(estimate, now, 200);
                        if (observedAt.get(self) < 0) observedAt.set(self, tick);
                    } else if (estimate.knowledge() == Evidence.Knowledge.SHARED && sharedAt.get(self) < 0) {
                        sharedAt.set(self, tick);
                    }
                    if (self == 0) return Cognition.Status.RUNNING; // The lookout keeps watching.
                    if (roles.get(self).isEmpty()) {
                        roles.set(self, member.claim("flanker", 2, now, 1200) ? "flanker" : "investigator");
                    }
                    if (roles.get(self).equals("flanker")) {
                        if (!arrived[self] && flank.tick(current) == Cognition.Status.SUCCESS) arrived[self] = true;
                    } else {
                        investigate.tick(current);
                    }
                    return Cognition.Status.RUNNING;
                });
                agent.visionTargets(LivingEntity.class, entity -> entity.getUUID().equals(subject));
                agents.add(agent);
            }
        }

        @Override boolean step() {
            if (observedAt.get(0) >= 0) reach("event_perceived", "lookout saw the target at tick %d", observedAt.get(0));
            long informed = sharedAt.stream().skip(1).filter(t -> t >= 0).count();
            if (informed >= 3) reach("evidence_shared", "3 members informed by the squad; first own sighting %s", observedAt);
            long flankers = roles.stream().filter("flanker"::equals).count();
            long investigators = roles.stream().filter("investigator"::equals).count();
            if (flankers == 2 && investigators == 1) reach("roles_assigned", "2 flankers 1 investigator");
            if (reached("roles_assigned") && tick > 300) {
                var a = flankerPosition(0);
                var b = flankerPosition(1);
                double tz = target.getZ();
                if (a != null && b != null && Math.signum(a.z - tz) != Math.signum(b.z - tz) && a.distanceTo(b) > 4) {
                    reach("positions_not_duplicated", "flankers on opposite sides %.1f blocks apart; conflicts %d",
                            a.distanceTo(b), squad.traffic().conflicts());
                }
                var traffic = squad.traffic();
                // Each member reads at most the bounded sighting board per decision: linear, not all-to-all.
                long bound = (long) api.metrics().decisions() * 16;
                if (traffic.delivered() <= bound) {
                    reach("bounded_communication", "shared %d delivered %d reservations %d (bound %d)", traffic.shared(),
                            traffic.delivered(), traffic.reservations(), bound);
                }
                return reached("positions_not_duplicated");
            }
            return false;
        }

        private Vec3 flankerPosition(int which) {
            int seen = 0;
            for (int i = 1; i < agents.size(); i++) {
                if (roles.get(i).equals("flanker") && seen++ == which) return agents.get(i).mob().position();
            }
            return null;
        }

        @Override String summary() {
            return "roles " + roles + " traffic " + squad.traffic();
        }
    }
}
