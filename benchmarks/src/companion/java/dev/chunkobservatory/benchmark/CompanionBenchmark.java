package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import com.azure.azurecortex.api.action.Action;
import com.azure.azurecortex.api.action.ActionOutcome;
import com.azure.azurecortex.api.action.ActionStatus;
import com.azure.azurecortex.api.blackboard.Blackboard;
import com.azure.azurecortex.behavior.composite.PrioritySelector;
import com.azure.azurecortex.behavior.leaf.ActionNode;
import com.azure.azurecortex.runtime.CooldownTracker;
import com.azure.azurecortex.runtime.CortexRuntime;
import com.azure.azurecortex.runtime.InterruptCategory;
import com.mojang.datafixers.util.Pair;

import dev.chunkobservatory.api.Cognition;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.scores.Team;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.tslat.smartbrainlib.api.core.behaviour.ExtendedBehaviour;
import net.tslat.smartbrainlib.api.core.behaviour.FirstApplicableBehaviour;

@EventBusSubscriber(modid = "chunkobservatory")
public final class CompanionBenchmark {
    private enum Engine { OBSERVATORY, SMARTBRAINLIB, AZURECORTEX }
    // Descending priority. A valid investigation remains eligible during an emergency.
    private enum Mode {
        RETREAT, FOLLOW, INVESTIGATE, WAIT;
        int priority() { return 4 - ordinal(); }
    }
    private record Trial(Engine engine, int round) {}
    private record Phase(int tick, Mode expected) {}
    private static final Phase[] phases = {
            new Phase(0, Mode.FOLLOW), new Phase(24, Mode.INVESTIGATE),
            new Phase(57, Mode.RETREAT), new Phase(140, Mode.INVESTIGATE),
            new Phase(230, Mode.WAIT), new Phase(245, Mode.FOLLOW)
    };
    private static final int END = 345;
    private static final List<Trial> trials = new ArrayList<>();
    private static ServerLevel level;
    private static BlockPos origin;
    private static int loading = 35;
    private static int trialIndex;
    private static Scenario scenario;
    private static final boolean LIVE = "live".equals(System.getenv("OBS_COMP_SUITE"));
    private static final int[] POPULATIONS = {100, 500};
    private static final int CADENCE = 4;
    private static final String TEAM = "obs_companions";
    private static final List<Scenario> companions = new ArrayList<>();
    private static final long[] liveTickTimes = new long[END];
    private static final long[] liveWorkTimes = new long[END];
    private static Pig owner;
    private static BlockPos hazard;
    private static int populationIndex;
    private static int liveTick;
    private static long tickStarted;

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        level = event.getServer().overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, event.getServer());
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, event.getServer());
        level.setDayTime(6000);
        event.getServer().tickRateManager().setTickRate(100);
        var spawn = level.getSharedSpawnPos();
        int x = spawn.getX() >> 4, z = spawn.getZ() >> 4;
        origin = new BlockPos((x << 4) + 3, spawn.getY() + 12, (z << 4) + 7);
        level.setChunkForced(x, z, true);
        level.setChunkForced(x + 1, z, true);
        var engines = Engine.values();
        if (LIVE) {
            var team = level.getScoreboard().addPlayerTeam(TEAM);
            team.setCollisionRule(Team.CollisionRule.NEVER);
        }
        for (int round = 0; round <= (LIVE ? 3 : 6); round++) {
            for (int order = 0; order < engines.length; order++) {
                trials.add(new Trial(engines[(round + order) % engines.length], round));
            }
        }
        if (LIVE) {
            System.out.println("OBS_LIVE engine,population,round,completed,interrupted,retreat_arrivals,investigation_arrivals,follow_arrivals,loss_p95,danger_p95,resume_p95,expiry_p95,reacquire_p95,collisions,mspt_p95,work_p95_ms");
            return;
        }
        System.out.println("OBS_COMP engine,round,correct_ticks,total_ticks,follow_lag,loss_lag,danger_lag,resume_lag,expiry_lag,reacquire_lag,investigate_interrupted,retreat_arrival,resumed_arrival,final_arrival,collision_ticks,brain_mean_us,brain_p95_us");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        if (LIVE) {
            tickStarted = System.nanoTime();
            if (companions.isEmpty()) return;
            updateWorld();
            long started = System.nanoTime();
            for (int i = liveTick % CADENCE; i < companions.size(); i += CADENCE) {
                companions.get(i).advance();
            }
            liveWorkTimes[liveTick] = System.nanoTime() - started;
            return;
        }
        if (scenario != null) scenario.advance();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (level == null || loading-- > 0) return;
        if (LIVE) {
            livePost(event);
            return;
        }
        if (scenario != null) {
            scenario.observe();
            if (scenario.tick < END) return;
            scenario.report();
            scenario.mob.discard();
            scenario = null;
        }
        if (trialIndex == trials.size()) {
            level = null;
            event.getServer().halt(false);
            return;
        }
        if (trialIndex == 0) {
            for (int x = -2; x <= 19; x++) {
                for (int z = -4; z <= 4; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                }
            }
        }
        scenario = new Scenario(trials.get(trialIndex++));
    }

    private static void updateWorld() {
        switch (liveTick) {
            case 24 -> {
                position(owner, origin.east(15));
                for (int z = -4; z <= 4; z++) {
                    for (int y = 0; y < 3; y++) {
                        level.setBlockAndUpdate(origin.offset(8, y, z), Blocks.STONE.defaultBlockState());
                    }
                }
            }
            case 57 -> level.setBlockAndUpdate(hazard, Blocks.MAGMA_BLOCK.defaultBlockState());
            case 140 -> level.setBlockAndUpdate(hazard, Blocks.STONE.defaultBlockState());
            case 245 -> position(owner, origin.east(5).south(2));
            default -> { }
        }
    }

    private static void position(Pig pig, BlockPos pos) {
        pig.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, -90, 0);
        pig.setOnGround(true);
    }

    private static void livePost(ServerTickEvent.Post event) {
        if (!companions.isEmpty()) {
            liveTickTimes[liveTick] = System.nanoTime() - tickStarted;
            for (var companion : companions) companion.observe();
            if (++liveTick < END) return;
            var trial = trials.get(trialIndex - 1);
            if (trial.round() > 0) reportLive(trial);
            for (var companion : companions) {
                var mob = companion.mob;
                level.getScoreboard().removePlayerFromTeam(mob.getScoreboardName());
                mob.discard();
            }
            companions.clear();
            owner.discard();
        }
        if (trialIndex == trials.size()) {
            trialIndex = 0;
            if (++populationIndex == POPULATIONS.length) {
                level = null;
                event.getServer().halt(false);
                return;
            }
        }
        for (int x = -2; x <= 19; x++) {
            for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            }
        }
        for (int z = -4; z <= 4; z++) {
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(origin.offset(8, y, z), Blocks.AIR.defaultBlockState());
            }
        }
        hazard = origin.south(4).below();
        owner = EntityType.PIG.create(level);
        owner.setNoAi(true);
        owner.setInvulnerable(true);
        position(owner, origin.east(6));
        if (!level.addFreshEntity(owner)) throw new IllegalStateException("Could not spawn owner");
        liveTick = 0;
        var trial = trials.get(trialIndex++);
        for (int i = 0; i < POPULATIONS[populationIndex]; i++) {
            companions.add(new Scenario(trial));
        }
    }

    private static void reportLive(Trial trial) {
        int complete = 0, interrupted = 0, retreats = 0, searches = 0, follows = 0, collisions = 0;
        int[][] delays = new int[phases.length][companions.size()];
        for (int i = 0; i < companions.size(); i++) {
            var mob = companions.get(i);
            if (mob.investigateInterrupted) interrupted++;
            if (mob.retreatArrival) retreats++;
            if (mob.resumedArrival) searches++;
            if (mob.finalArrival) follows++;
            if (mob.investigateInterrupted && mob.retreatArrival && mob.resumedArrival && mob.finalArrival
                    && Arrays.stream(mob.lag).allMatch(value -> value >= 0)) complete++;
            collisions += mob.collisionTicks;
            for (int p = 0; p < phases.length; p++) delays[p][i] = mob.lag[p] < 0 ? Integer.MAX_VALUE : mob.lag[p];
        }
        System.out.printf(Locale.ROOT, "OBS_LIVE %s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f%n",
                trial.engine(), companions.size(), trial.round(), complete, interrupted, retreats, searches, follows,
                p95(delays[1]), p95(delays[2]), p95(delays[3]), p95(delays[4]), p95(delays[5]), collisions,
                p95Millis(liveTickTimes), p95Millis(liveWorkTimes));
    }

    private static int p95(int[] values) {
        Arrays.sort(values);
        int value = values[(int) Math.ceil(values.length * 0.95) - 1];
        return value == Integer.MAX_VALUE ? -1 : value;
    }

    private static double p95Millis(long[] values) {
        long[] copy = values.clone();
        Arrays.sort(copy);
        return copy[(int) Math.ceil(copy.length * 0.95) - 1] / 1_000_000.0;
    }

    private static final class Scenario {
        private final Trial trial;
        private final Pig mob;
        private final Runnable brain;
        private final int[] lag = new int[phases.length];
        private final long[] brainTimes = new long[END];
        private int tick;
        private int phase;
        private int correct;
        private int collisionTicks;
        private Mode active;
        private boolean investigateInterrupted;
        private boolean retreatArrival;
        private boolean resumedArrival;
        private boolean finalArrival;
        private BlockPos visible;
        private BlockPos lastSeen;
        private int observedAt;
        private boolean danger;
        private BlockPos commanded;

        Scenario(Trial trial) {
            this.trial = trial;
            Arrays.fill(lag, -1);
            mob = EntityType.PIG.create(level);
            mob.goalSelector.removeAllGoals(goal -> true);
            mob.targetSelector.removeAllGoals(goal -> true);
            mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(32);
            mob.setPersistenceRequired();
            mob.moveTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5, -90, 0);
            mob.setOnGround(true);
            if (LIVE) {
                level.getScoreboard().addPlayerToTeam(mob.getScoreboardName(), level.getScoreboard().getPlayerTeam(TEAM));
            }
            if (!level.addFreshEntity(mob)) throw new IllegalStateException("Could not spawn companion");
            brain = switch (trial.engine()) {
                case OBSERVATORY -> observatory();
                case SMARTBRAINLIB -> smartBrain();
                case AZURECORTEX -> azure();
            };
        }

        private boolean eligible(Mode mode) {
            return switch (mode) {
                case RETREAT -> danger;
                case FOLLOW -> visible != null;
                case INVESTIGATE -> visible == null && lastSeen != null;
                case WAIT -> true;
            };
        }

        private boolean keep(Mode mode) {
            if (!eligible(mode)) return false;
            return switch (mode) {
                case RETREAT -> true;
                case FOLLOW, INVESTIGATE -> !danger;
                case WAIT -> !danger && visible == null && lastSeen == null;
            };
        }

        private Runnable observatory() {
            var choices = new ArrayList<Cognition.Choice<Scenario>>();
            for (var mode : Mode.values()) {
                choices.add(new Cognition.Choice<>(input -> input.eligible(mode) ? mode.priority() : Double.NEGATIVE_INFINITY,
                        new Cognition.Action<>() {
                            @Override public Cognition.Status tick(Scenario input) {
                                input.active = mode;
                                return Cognition.Status.RUNNING;
                            }
                            @Override public void stop(Scenario input) { input.stopped(mode); }
                        }));
            }
            var program = Cognition.utility(choices, 0);
            return () -> program.tick(this);
        }

        private Runnable smartBrain() {
            var selector = new FirstApplicableBehaviour<Pig>(smartAction(Mode.RETREAT), smartAction(Mode.FOLLOW),
                    smartAction(Mode.INVESTIGATE), smartAction(Mode.WAIT));
            return () -> {
                long now = level.getGameTime();
                if (selector.getStatus() == Behavior.Status.RUNNING) selector.tickOrStop(level, mob, now);
                if (selector.getStatus() == Behavior.Status.STOPPED) selector.tryStart(level, mob, now);
            };
        }

        private ExtendedBehaviour<Pig> smartAction(Mode mode) {
            return new ExtendedBehaviour<Pig>() {
                @Override protected List<Pair<MemoryModuleType<?>, MemoryStatus>> getMemoryRequirements() { return List.of(); }
                @Override protected boolean shouldKeepRunning(Pig entity) { return keep(mode); }
                @Override protected void start(Pig entity) { active = mode; }
                @Override protected void stop(Pig entity) { stopped(mode); }
            }.startCondition(entity -> eligible(mode)).noTimeout();
        }

        private Runnable azure() {
            var selector = PrioritySelector.of(azureAction(Mode.RETREAT), azureAction(Mode.FOLLOW),
                    azureAction(Mode.INVESTIGATE), azureAction(Mode.WAIT));
            return new CortexRuntime<>(mob, null, selector)::tick;
        }

        private ActionNode<Pig, Void> azureAction(Mode mode) {
            return ActionNode.when(entity -> eligible(mode), new Action<Pig, Void>() {
                @Override public void start(Pig entity, Blackboard board, CooldownTracker cooldown) { active = mode; }
                @Override public ActionOutcome<Void> tick(Pig entity, Blackboard board, CooldownTracker cooldown) {
                    // Let the runtime preempt a still-valid investigation when RETREAT appears.
                    if (mode == Mode.WAIT && !keep(mode) || !eligible(mode)) return ActionOutcome.success();
                    return ActionOutcome.running();
                }
                @Override public void stop(Pig entity, Blackboard board, CooldownTracker cooldown, ActionStatus reason) {
                    if (mode != Mode.INVESTIGATE || !danger || reason == ActionStatus.INTERRUPTED) stopped(mode);
                }
                @Override public boolean isInterruptible() { return true; }
                @Override public int priority() { return mode.priority(); }
                @Override public InterruptCategory interruptCategory() {
                    return mode == Mode.RETREAT ? InterruptCategory.EMERGENCY : InterruptCategory.NORMAL;
                }
            }, mode.priority());
        }

        private void stopped(Mode mode) {
            if (mode == Mode.INVESTIGATE && danger && active == mode) {
                investigateInterrupted = true;
            }
            active = null;
            mob.getNavigation().stop();
            commanded = null;
        }

        void advance() {
            if (LIVE) {
                visible = mob.distanceToSqr(owner) <= 24 * 24 && mob.hasLineOfSight(owner)
                        ? owner.blockPosition() : null;
                danger = mob.distanceToSqr(Vec3.atCenterOf(hazard)) <= 12 * 12
                        && level.getBlockState(hazard).is(Blocks.MAGMA_BLOCK);
            } else {
                visible = tick < 24 ? origin.east(15) : tick >= 245 ? origin.east(15).south(2) : null;
                danger = tick >= 57 && tick < 140;
            }
            if (visible != null) {
                lastSeen = visible;
                observedAt = tick;
            } else if (tick - observedAt >= 207) {
                lastSeen = null;
            }
            long started = System.nanoTime();
            brain.run();
            brainTimes[tick] = System.nanoTime() - started;

            BlockPos destination = switch (active == null ? Mode.WAIT : active) {
                case FOLLOW -> visible;
                case INVESTIGATE -> lastSeen;
                case RETREAT -> origin;
                case WAIT -> null;
            };
            if (destination != null && !arrived(destination)
                    && (!destination.equals(commanded) || mob.getNavigation().isDone() && tick % 10 == 0)) {
                var path = mob.getNavigation().createPath(destination, 0);
                if (path != null && mob.getNavigation().moveTo(path, 1.2)) commanded = destination;
            }
        }

        private boolean arrived(BlockPos destination) {
            return mob.position().distanceToSqr(Vec3.atBottomCenterOf(destination)) < 0.75 * 0.75;
        }

        void observe() {
            if (phase + 1 < phases.length && tick == phases[phase + 1].tick()) phase++;
            if (active == phases[phase].expected()) {
                correct++;
                if (lag[phase] < 0) lag[phase] = tick - phases[phase].tick();
            }
            if (mob.horizontalCollision) collisionTicks++;
            switch (phase) {
                case 2 -> retreatArrival |= arrived(origin);
                case 3 -> resumedArrival |= arrived(origin.east(LIVE ? 6 : 15));
                case 5 -> finalArrival |= arrived(origin.east(LIVE ? 5 : 15).south(2));
                default -> { }
            }
            tick++;
        }

        void report() {
            if (trial.round() == 0) return;
            double mean = Arrays.stream(brainTimes).average().orElseThrow() / 1_000.0;
            Arrays.sort(brainTimes);
            double p95 = brainTimes[(int) Math.ceil(0.95 * END) - 1] / 1_000.0;
            System.out.printf(Locale.ROOT, "OBS_COMP %s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%b,%b,%b,%b,%d,%.3f,%.3f%n",
                    trial.engine(), trial.round(), correct, END, lag[0], lag[1], lag[2], lag[3], lag[4], lag[5],
                    investigateInterrupted, retreatArrival, resumedArrival, finalArrival, collisionTicks, mean, p95);
        }
    }
}
