package dev.chunkobservatory.api;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import dev.chunkobservatory.ChunkObservatory;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/** Public server-side API. Runtime and agent methods are confined to the owning server thread. */
public interface Observatory {
    static Observatory get(MinecraftServer server) {
        return ChunkObservatory.api(server);
    }

    record Activity(long ticks, long placed, long broken) {}
    record Limits(long budgetNanos, int maxCallbacks) {
        public Limits {
            if (budgetNanos < 50_000 || budgetNanos > 10_000_000 || maxCallbacks < 1 || maxCallbacks > 2048) {
                throw new IllegalArgumentException("Invalid AI budget");
            }
        }
    }
    record Stats(int agents, int callbacks, long nanos, long deferredTicks, int queuedRoutes, long rejectedRoutes) {}

    /** Registered-agent limit used when nothing configures another one (since 2.2.0). */
    int DEFAULT_MAX_AGENTS = 4096;
    /**
     * Highest registered-agent limit a runtime accepts (since 2.2.0). Every queue the scheduler keeps
     * is bounded by the number of registered agents, so this also bounds them.
     */
    int MAX_AGENTS_CEILING = 65_536;

    /**
     * Scheduler load right now (since 2.2.0). {@code registered} counts attached agents; {@code served}
     * counts agents the last scheduler tick actually ran, which is bounded by {@link Limits}.
     * {@code waiting} counts agents already due that the last tick left for later and
     * {@code oldestWait} the ticks the longest of them has waited. {@code callbackUse} and
     * {@code budgetUse} are the last tick's share of its callback and time limits (above 1 when one
     * callback overran the budget). {@code freeSlots} is how many more agents may register.
     */
    record Capacity(int registered, int maxAgents, int freeSlots, int served, int waiting, long oldestWait,
                    double callbackUse, double budgetUse, boolean degraded, int callbackLimit, long budgetLimit) {}

    /**
     * Opt-in adaptive limits (since 2.2.0). While the agent that has waited longest has waited at
     * least {@code targetWaitTicks} past its due tick, and the measured server tick stays below
     * 85% of {@code targetTickNanos}, the scheduler raises its per-tick limits step by step from
     * {@link #limits()} toward {@code ceiling}. When the tick goes over the target it cuts them by
     * a quarter; when waits stay short it lowers them slowly back toward {@link #limits()}.
     * Off unless set.
     */
    record Adaptive(Limits ceiling, long targetTickNanos, int targetWaitTicks) {
        public Adaptive {
            java.util.Objects.requireNonNull(ceiling);
            if (targetTickNanos < 1_000_000 || targetTickNanos > 200_000_000) {
                throw new IllegalArgumentException("Target tick must be 1-200 ms");
            }
            if (targetWaitTicks < 1 || targetWaitTicks > 100) {
                throw new IllegalArgumentException("Target wait must be 1-100 ticks");
            }
        }

        public Adaptive(Limits ceiling, long targetTickNanos) {
            this(ceiling, targetTickNanos, 3);
        }
    }

    /**
     * Scheduler counters since server start (since 2.2.0). {@code decisions} counts completed program
     * ticks, {@code movementSteps} driver advances; {@code callbacks} in {@link Stats} counts both.
     * Lateness is measured in ticks between when an agent was due and when it was served.
     */
    record Metrics(long decisions, long movementSteps, long wakesServed, long lateServes, long maxLateness,
                   long degradedTicks, boolean degraded, int engaged, long[] latenessHistogram) {
        public Metrics {
            latenessHistogram = latenessHistogram.clone();
        }

        @Override public long[] latenessHistogram() {
            return latenessHistogram.clone();
        }
    }

    record Settings(int nearInterval, int farInterval, int range, boolean vision, boolean signals, boolean persistent) {
        public static final Settings DEFAULT = new Settings(4, 24, 32, true, true, true);
        /** For agents that need frequent decisions even when players are outside sensory range. */
        public static final Settings RESPONSIVE = new Settings(4, 10, 32, true, true, true);
        /** Ambient creatures (since 2.2.0): slow decisions, short range, no vision scan, no persistence. */
        public static final Settings AMBIENT = new Settings(10, 80, 16, false, true, false);
        /** Standard intelligent mobs (since 2.2.0); identical to {@link #DEFAULT}. */
        public static final Settings STANDARD = DEFAULT;
        /** Companions that must follow and react quickly even when the owner is out of sight (since 2.2.0). */
        public static final Settings COMPANION = new Settings(2, 10, 32, true, true, true);
        /** Tactical combat entities and bosses (since 2.2.0): frequent decisions and a wider sensor range. */
        public static final Settings TACTICAL = new Settings(2, 8, 40, true, true, true);
        /** Advanced NPCs with persistent memory and moderate cadence (since 2.2.0). */
        public static final Settings NPC = new Settings(4, 20, 32, true, true, true);

        public Settings {
            if (nearInterval < 1 || farInterval < nearInterval || farInterval > 200 || range < 1 || range > 48) {
                throw new IllegalArgumentException("Invalid sensor or scheduling settings");
            }
        }
    }

    interface Agent {
        Mob mob();
        ServerLevel level();
        long now();
        Cognition.Blackboard blackboard();
        Evidence evidence();
        Movement.Driver movement();
        /** Selects candidates for this agent's enabled vision sensor. Called on the server thread. */
        void visionTargets(Class<? extends LivingEntity> type, Predicate<LivingEntity> filter);
        boolean observed(UUID subject);
        double healthFraction();
        int light();
        void wake();
        void detach();
        void publish(ResourceLocation group, Evidence.Observation observation);
        Evidence.Observation shared(ResourceLocation group);

        /**
         * Bounded spatial and episodic memory of this agent (since 2.2.0), created on first use and
         * persisted with the agent's evidence when its settings are persistent.
         */
        default SpatialMemory memory() {
            throw new UnsupportedOperationException("Spatial memory is not supported by this agent");
        }

        /** Decaying outcome statistics of this agent (since 2.2.0), created on first use. */
        default Adaptation adaptation() {
            throw new UnsupportedOperationException("Adaptation is not supported by this agent");
        }

        /**
         * Joins (or returns this agent's membership of) the squad {@code id} in this agent's level
         * (since 2.2.0). Returns null when the squad is full. Membership ends on detach.
         */
        default Squad.Member squad(ResourceLocation id) {
            throw new UnsupportedOperationException("Squads are not supported by this agent");
        }

        /**
         * Marks this agent as engaged (combat, chase, urgent task) for {@code ticks} ticks (since 2.2.0):
         * it keeps the near decision interval even without players in range and is exempt from
         * overload degradation. 0 clears the mark.
         */
        default void engage(int ticks) {
            throw new UnsupportedOperationException("Engagement is not supported by this agent");
        }
    }

    record Route(RouteSearch.Status status, List<BlockPos> nodes) {
        public Route {
            nodes = List.copyOf(nodes);
        }
    }

    Agent attach(Mob mob, ResourceLocation id, Settings settings, Cognition.Action<Agent> program);
    Agent agent(Mob mob);
    SpatialProfile recent(UUID player);
    CompletionStage<Activity> activity(ServerLevel level, ChunkPos chunk, UUID player);
    CompletableFuture<Route> path(RouteSearch.Grid grid, RouteSearch.Mode mode, BlockPos start, BlockPos goal, int limit);
    void signal(ServerLevel level, UUID subject, Vec3 position, Evidence.Sense sense, int radius);
    Limits limits();
    void limits(Limits limits);
    Stats stats();

    /** Most agents that may be registered at once (since 2.2.0); {@link #DEFAULT_MAX_AGENTS} unless changed. */
    default int maxAgents() {
        return DEFAULT_MAX_AGENTS;
    }

    /**
     * Changes the registered-agent limit, from 1 to {@link #MAX_AGENTS_CEILING} (since 2.2.0). Lowering
     * it below the current count detaches nobody; new attachments are refused until the count drops
     * under the limit. Per-tick work stays bounded by {@link #limits()} whatever this limit is.
     */
    default void maxAgents(int maxAgents) {
        throw new UnsupportedOperationException("This runtime has a fixed agent limit");
    }

    /** Adaptive limits, or null when off (since 2.2.0). */
    default Adaptive adaptive() {
        return null;
    }

    /** Turns adaptive limits on, or off with null (since 2.2.0). */
    default void adaptive(Adaptive adaptive) {
        throw new UnsupportedOperationException("Adaptive limits are not supported by this runtime");
    }

    /** Scheduler load right now (since 2.2.0). */
    default Capacity capacity() {
        throw new UnsupportedOperationException("Capacity is not reported by this runtime");
    }

    /** Scheduler metrics (since 2.2.0). */
    default Metrics metrics() {
        throw new UnsupportedOperationException("Metrics are not supported by this runtime");
    }

    /**
     * Developer-level decaying chunk activity of all eligible players in {@code level} (since 2.2.0).
     * This is aggregate telemetry for consumer mods; it is not given to agents automatically.
     */
    default ActivityMap field(ServerLevel level) {
        throw new UnsupportedOperationException("Activity fields are not supported by this runtime");
    }

    /**
     * Whether overload degradation is enabled (since 2.2.0, off by default). When enabled, after a
     * sustained backlog the scheduler doubles the far interval of agents that are neither near a
     * player nor engaged, until the backlog clears. Off keeps the 2.1.7 scheduling.
     */
    default boolean degradation() {
        return false;
    }

    default void degradation(boolean enabled) {
        throw new UnsupportedOperationException("Overload degradation is not supported by this runtime");
    }

    /** The squad {@code id} of {@code level}, created on first use (since 2.2.0). */
    default Squad squad(ServerLevel level, ResourceLocation id) {
        throw new UnsupportedOperationException("Squads are not supported by this runtime");
    }
}
