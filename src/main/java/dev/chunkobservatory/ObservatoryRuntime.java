package dev.chunkobservatory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.function.Predicate;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import dev.chunkobservatory.api.ActivityMap;
import dev.chunkobservatory.api.Adaptation;
import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Environment;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import dev.chunkobservatory.api.SpatialMemory;
import dev.chunkobservatory.api.SpatialProfile;
import dev.chunkobservatory.api.Squad;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

final class ObservatoryRuntime implements Observatory, AutoCloseable {
    private static final int SIGNAL_CAPACITY = 256;
    private static final int GROUP_CAPACITY = 256;
    private static final int SQUAD_CAPACITY = 256;
    private static final int SQUADS_PER_AGENT = 4;
    /** Consecutive backlogged ticks before far agents are degraded, and clean ticks before recovery. */
    static final int DEGRADE_AFTER = 20;
    static final int RECOVER_AFTER = 40;
    private final MinecraftServer server;
    private final ActivityTracker tracker;
    private final BiConsumer<String, Throwable> error;
    final RecentActivity recent = new RecentActivity();
    private final IdentityHashMap<Mob, Managed> agents = new IdentityHashMap<>();
    /** Walking agents in deep fluid, kept afloat every tick whatever the serve limits (bounded by the agents). */
    private final java.util.ArrayList<Managed> afloat = new java.util.ArrayList<>();
    // Stable insertion order coalesces repeated requests and bounds the queue by attached agents.
    private final LinkedHashSet<Managed> wakes = new LinkedHashSet<>();
    private boolean serveWake = true;
    // Ordered by due tick, then by scheduling order (FIFO within a tick).
    private final DueQueue due = new DueQueue();
    private final Map<ServerLevel, SignalRing> signals = new IdentityHashMap<>();
    private final Map<Group, Evidence.Observation> groups = new HashMap<>();
    private final Map<Group, Squad> squads = new HashMap<>();
    private final Map<ResourceKey<Level>, ActivityField> fields = new HashMap<>();
    private final ThreadPoolExecutor paths = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16), task -> new Thread(task, "chunk-observatory-path"));
    private Limits limits = new Limits(2_000_000, 256);
    private int maxAgents = DEFAULT_MAX_AGENTS;
    private Adaptive adaptive;
    /** How far the adaptive limits have moved from {@link #limits} toward the ceiling, 0 to 1. */
    private double adaptiveLevel;
    private int quietTicks, cutCooldown;
    /** Start of the current server tick and a smoothed measure of whole ticks, in nanoseconds. */
    private long tickStart;
    private double smoothedTick;
    /** The last backlogged tick stopped on its time budget rather than its serve limit. */
    private boolean timeBound;
    long tick;
    private long order;
    private int callbacks;
    private long nanos;
    private long deferred;
    private boolean backlogged;
    private long rejected;
    private boolean closed;
    private long decisions;
    private long movementSteps;
    private long wakesServed;
    private long lateServes;
    private long maxLateness;
    private long degradedTicks;
    private final long[] lateness = new long[8];
    private boolean degraded;
    private boolean degradation;
    private int backlogStreak;
    private int cleanStreak;
    private int engaged;

    private record Group(ServerLevel level, ResourceLocation id) {}
    private record Signal(UUID subject, Vec3 position, Evidence.Sense sense, int radius, long tick) {}

    private static final class SignalRing {
        final Signal[] events = new Signal[SIGNAL_CAPACITY];
        long next;

        void add(Signal event) {
            events[(int) (next++ % SIGNAL_CAPACITY)] = event;
        }
    }

    ObservatoryRuntime(MinecraftServer server, ActivityTracker tracker, BiConsumer<String, Throwable> error) {
        this.server = server;
        this.tracker = tracker;
        this.error = error;
    }

    @Override public Agent attach(Mob mob, ResourceLocation id, Settings settings, Cognition.Action<Agent> program) {
        checkThread();
        if (!(mob.level() instanceof ServerLevel level) || level.getServer() != server || mob.isRemoved()) {
            throw new IllegalArgumentException("Mob does not belong to this server");
        }
        if (agents.containsKey(mob)) {
            throw new IllegalStateException("Agent already attached");
        }
        if (agents.size() >= maxAgents) {
            throw new IllegalStateException("Agent capacity reached (" + maxAgents + " registered agents)");
        }
        var agent = new Managed(mob, level, Objects.requireNonNull(id), Objects.requireNonNull(settings),
                Objects.requireNonNull(program));
        agents.put(mob, agent);
        agent.nextDecision = tick + 1 + Math.floorMod(mob.getUUID().hashCode(), settings.nearInterval());
        schedule(agent, agent.nextDecision);
        return agent;
    }

    @Override public Agent agent(Mob mob) {
        checkThread();
        return agents.get(mob);
    }

    void detach(Mob mob) {
        var agent = agents.remove(mob);
        if (agent == null) {
            return;
        }
        due.remove(agent);
        wakes.remove(agent);
        if (agent.afloat) {
            afloat.remove(agent);
            agent.afloat = false;
        }
        if (agent.steering) {
            // Without a backlog steerAll() may not run for a long time; drop the reference now so
            // a detached agent and its mob are not kept alive by the steering list.
            for (int i = 0; i < steeringSize; i++) {
                if (steering[i] == agent) {
                    System.arraycopy(steering, i + 1, steering, i, steeringSize - i - 1);
                    steering[--steeringSize] = null;
                    break;
                }
            }
            agent.steering = false;
        }
        try {
            agent.program.stop(agent);
        } catch (RuntimeException failure) {
            error.accept("Error detaching Observatory agent " + agent.id, failure);
        } finally {
            agent.movement.stop();
            agent.leaveSquads();
        }
    }

    void unload(ServerLevel level) {
        signals.remove(level);
        groups.keySet().removeIf(key -> key.level() == level);
        squads.keySet().removeIf(key -> key.level() == level);
    }

    @Override public ActivityMap field(ServerLevel level) {
        checkThread();
        checkLevel(level);
        return field(level.dimension());
    }

    private ActivityField field(ResourceKey<Level> dimension) {
        return fields.computeIfAbsent(dimension, ignored -> new ActivityField(() -> server.overworld().getGameTime()));
    }

    /** Credits {@code ticks} of presence to the player's chunk. Server thread. */
    void presence(ServerPlayer player, int ticks, long now) {
        field(player.serverLevel().dimension()).presence(player.chunkPosition().toLong(), player.getUUID().hashCode(), ticks, now);
    }

    /** Records a block edit in the player's activity field. Server thread. */
    void edit(ServerLevel level, long chunk, ServerPlayer player, long now) {
        field(level.dimension()).edit(chunk, player.getUUID().hashCode(), now);
    }

    @Override public Squad squad(ServerLevel level, ResourceLocation id) {
        checkThread();
        checkLevel(level);
        return squadFor(level, Objects.requireNonNull(id));
    }

    private Squad squadFor(ServerLevel level, ResourceLocation id) {
        var key = new Group(level, id);
        var squad = squads.get(key);
        if (squad == null) {
            if (squads.size() >= SQUAD_CAPACITY) {
                squads.values().removeIf(Squad::isEmpty);
                if (squads.size() >= SQUAD_CAPACITY) {
                    throw new IllegalStateException("Squad capacity reached");
                }
            }
            squad = new Squad(Squad.Settings.DEFAULT);
            squads.put(key, squad);
        }
        return squad;
    }

    @Override public int maxAgents() {
        checkThread();
        return maxAgents;
    }

    @Override public void maxAgents(int maxAgents) {
        checkThread();
        if (maxAgents < 1 || maxAgents > MAX_AGENTS_CEILING) {
            throw new IllegalArgumentException("Agent limit must be 1-" + MAX_AGENTS_CEILING);
        }
        this.maxAgents = maxAgents;
    }

    @Override public Adaptive adaptive() {
        checkThread();
        return adaptive;
    }

    @Override public void adaptive(Adaptive adaptive) {
        checkThread();
        this.adaptive = adaptive;
        adaptiveLevel = 0;
        quietTicks = 0;
        cutCooldown = 0;
        smoothedTick = 0;
    }

    @Override public Capacity capacity() {
        checkThread();
        int waiting = due.countDue(tick);
        long oldest = !due.isEmpty() && due.first().due <= tick ? tick - due.first().due : 0;
        return new Capacity(agents.size(), maxAgents, Math.max(0, maxAgents - agents.size()), callbacks, waiting,
                oldest, callbacks / (double) callbackLimit(), nanos / (double) budgetLimit(), degraded,
                callbackLimit(), budgetLimit());
    }

    @Override public Metrics metrics() {
        checkThread();
        return new Metrics(decisions, movementSteps, wakesServed, lateServes, maxLateness, degradedTicks, degraded,
                engaged, lateness);
    }

    @Override public SpatialProfile recent(UUID player) {
        checkThread();
        return recent.snapshot(player, server.overworld().getGameTime());
    }

    @Override public CompletionStage<Activity> activity(ServerLevel level, ChunkPos chunk, UUID player) {
        checkThread();
        checkLevel(level);
        var future = tracker.query(new RegionStore.Chunk(level.dimension().location().toString(), chunk.toLong()), player);
        if (future == null) {
            return CompletableFuture.failedFuture(new RejectedExecutionException("Activity reader is busy"));
        }
        return future.thenApply(data -> new Activity(data.ticks(), data.placed(), data.broken())).minimalCompletionStage();
    }

    @Override public CompletableFuture<Route> path(RouteSearch.Grid grid, RouteSearch.Mode mode, BlockPos start,
                                                   BlockPos goal, int limit) {
        checkThread();
        var search = new RouteSearch(mode, start, goal, Objects.requireNonNull(grid)::cost, limit);
        var task = new PathTask(search);
        try {
            paths.execute(task);
        } catch (RejectedExecutionException full) {
            rejected++;
            task.result.completeExceptionally(full);
        }
        return task.result;
    }

    private static final class PathTask implements Runnable {
        final RouteSearch search;
        final CompletableFuture<Route> result = new CompletableFuture<>();

        PathTask(RouteSearch search) {
            this.search = search;
        }

        @Override public void run() {
            try {
                while (!result.isDone() && !Thread.currentThread().isInterrupted()) {
                    var status = search.advance(32);
                    if (status != RouteSearch.Status.SEARCHING) {
                        result.complete(new Route(status, search.path()));
                    }
                }
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            } finally {
                result.cancel(false);
            }
        }
    }

    @Override public void signal(ServerLevel level, UUID subject, Vec3 position, Evidence.Sense sense, int radius) {
        checkThread();
        checkLevel(level);
        Objects.requireNonNull(subject);
        if (radius < 1 || radius > 48 || !Double.isFinite(position.lengthSqr())
                || (sense != Evidence.Sense.HEARING && sense != Evidence.Sense.VIBRATION && sense != Evidence.Sense.TRAIL)) {
            throw new IllegalArgumentException("Invalid sensory signal");
        }
        if (!agents.isEmpty()) {
            signals.computeIfAbsent(level, ignored -> new SignalRing())
                    .add(new Signal(subject, position, sense, radius, level.getGameTime()));
        }
    }

    @Override public Limits limits() {
        checkThread();
        return limits;
    }

    @Override public void limits(Limits limits) {
        checkThread();
        this.limits = Objects.requireNonNull(limits);
    }

    @Override public Stats stats() {
        checkThread();
        return new Stats(agents.size(), callbacks, nanos, deferred, paths.getQueue().size(), rejected);
    }

    /**
     * True for a walking body in lava or deeper in water than it can stand. It must keep jumping,
     * as vanilla FloatGoal does, or it sinks to the floor and drowns. Swimmers and flyers are left
     * to their own movement.
     */
    private static boolean sinks(Mob mob) {
        return !mob.isNoGravity() && !(mob.getNavigation() instanceof WaterBoundPathNavigation)
                && (mob.isInLava() || mob.isInWater() && mob.getFluidHeight(FluidTags.WATER) > mob.getFluidJumpThreshold());
    }

    private void floatAll() {
        for (int i = afloat.size() - 1; i >= 0; i--) {
            var agent = afloat.get(i);
            if (agents.get(agent.mob) != agent || !agent.mob.isAlive() || !sinks(agent.mob)) {
                agent.afloat = false;
                afloat.remove(i);
            } else {
                agent.mob.getJumpControl().jump();
            }
        }
    }

    boolean hasAgents() {
        return !agents.isEmpty();
    }

    void runTick() {
        callbacks = 0;
        engaged = 0;
        if (!afloat.isEmpty()) {
            floatAll();
        }
        if (due.isEmpty() || due.first().due > tick) {
            if (backlogged) {
                // A tick between backlogged serves: deferred routes keep their heading.
                long start = System.nanoTime();
                steerAll();
                nanos = System.nanoTime() - start;
            } else {
                nanos = 0;
            }
            backlogged = false;
            pressure(false);
            return;
        }
        long start = System.nanoTime();
        int callbackLimit = callbackLimit();
        long budgetLimit = budgetLimit();
        while (!due.isEmpty() && due.first().due <= tick && callbacks < callbackLimit
                && System.nanoTime() - start < budgetLimit) {
            Managed agent;
            if (serveWake && !wakes.isEmpty() && wakes.getFirst().wakeTick <= tick) {
                var oldest = due.first();
                agent = oldest.nextDecision <= tick && wakes.contains(oldest) ? oldest : wakes.getFirst();
                wakes.remove(agent);
                due.remove(agent);
                serveWake = false;
                wakesServed++;
            } else {
                agent = due.pollFirst();
                if (agent.nextDecision <= tick) {
                    wakes.remove(agent);
                }
                serveWake = true;
            }
            callbacks++;
            long late = tick - agent.due;
            if (late > 0) {
                lateServes++;
                maxLateness = Math.max(maxLateness, late);
            }
            lateness[late <= 0 ? 0 : Math.min(7, 64 - Long.numberOfLeadingZeros(late))]++;
            if (!agent.mob.isAlive() || agent.level != agent.mob.level()) {
                detach(agent.mob);
                continue;
            }
            try {
                if (tick >= agent.nextDecision) {
                    agent.nextDecision = Long.MAX_VALUE;
                    agent.near = agent.update();
                    decisions++;
                    boolean urgent = agent.engagedUntil > tick;
                    if (urgent) {
                        engaged++;
                    }
                    long interval = agent.near || urgent ? agent.settings.nearInterval()
                            : agent.settings.farInterval() * (degraded ? 2L : 1L);
                    agent.nextDecision = Math.min(agent.nextDecision, tick + interval);
                }
                if (agents.get(agent.mob) == agent) {
                    // Smaller route-search slices only help when time ran out; when the serve
                    // count ran out, they just spread each search over more waits in the queue.
                    var state = agent.movement.advance(agent.level, backlogged && timeBound ? 4 : 12);
                    movementSteps++;
                    boolean active = state == Movement.State.MOVING || state == Movement.State.PLANNING;
                    if (!agent.afloat && sinks(agent.mob)) {
                        // Kept afloat every tick from now on, served or not, or it sinks between serves.
                        agent.afloat = true;
                        afloat.add(agent);
                    }
                    long nextMovement = tick + (backlogged ? 2 : 1);
                    schedule(agent, active ? Math.min(agent.nextDecision, nextMovement) : agent.nextDecision);
                }
            } catch (RuntimeException failure) {
                error.accept("Error ticking Observatory agent " + agent.id, failure);
                detach(agent.mob);
            }
        }
        boolean wasBacklogged = backlogged;
        backlogged = !due.isEmpty() && due.first().due <= tick;
        timeBound = backlogged && callbacks < callbackLimit;
        if (backlogged) {
            deferred++;
        }
        if (backlogged || wasBacklogged) {
            // Deferred and every-other-tick routes keep their validated heading instead of stopping.
            steerAll();
        }
        nanos = System.nanoTime() - start;
        pressure(backlogged);
        adapt(backlogged && adaptive != null && tick - due.first().due >= adaptive.targetWaitTicks());
    }

    /** Called when a server tick starts, so whole-tick time can steer the adaptive limits. */
    void beginServerTick() {
        tickStart = System.nanoTime();
    }

    private int callbackLimit() {
        if (adaptive == null || adaptiveLevel <= 0) {
            return limits.maxCallbacks();
        }
        int ceiling = Math.max(limits.maxCallbacks(), adaptive.ceiling().maxCallbacks());
        return limits.maxCallbacks() + (int) Math.round(adaptiveLevel * (ceiling - limits.maxCallbacks()));
    }

    private long budgetLimit() {
        if (adaptive == null || adaptiveLevel <= 0) {
            return limits.budgetNanos();
        }
        long ceiling = Math.max(limits.budgetNanos(), adaptive.ceiling().budgetNanos());
        return limits.budgetNanos() + Math.round(adaptiveLevel * (ceiling - limits.budgetNanos()));
    }

    /**
     * Additive increase while agents wait past the target and the tick has headroom, a cut by a quarter (then a
     * short pause) when the smoothed tick passes the target, and a slow return to the base limits
     * after 40 ticks without waiting agents. The measured tick covers this tick up to the end of
     * the scheduler's work, which includes the world and entity ticks before it.
     */
    private void adapt(boolean waiting) {
        if (adaptive == null) {
            return;
        }
        if (tickStart != 0) {
            long elapsed = System.nanoTime() - tickStart;
            smoothedTick = smoothedTick == 0 ? elapsed : smoothedTick * 0.8 + elapsed * 0.2;
        }
        if (cutCooldown > 0) {
            cutCooldown--;
        }
        long target = adaptive.targetTickNanos();
        if (smoothedTick > target) {
            if (cutCooldown == 0 && adaptiveLevel > 0) {
                adaptiveLevel = adaptiveLevel < 0.02 ? 0 : adaptiveLevel * 0.75;
                cutCooldown = 5;
            }
            quietTicks = 0;
        } else if (waiting) {
            quietTicks = 0;
            if (cutCooldown == 0 && smoothedTick < target * 0.85) {
                adaptiveLevel = Math.min(1, adaptiveLevel + 1 / 64.0);
            }
        } else if (++quietTicks > 40) {
            adaptiveLevel = Math.max(0, adaptiveLevel - 1 / 128.0);
        }
    }

    /** Time spent in {@link #steerAll}, its calls and the agents it visited; only grow (diagnostics). */
    private long steerNanos, steerPasses, steerVisited;

    // Agents whose driver reported a heading that steer() may still reuse. Every other agent's
    // steer() would return false, so steerAll() visits only these, in the order they reported.
    private Managed[] steering = new Managed[64];
    private int steeringSize;

    private void steering(Managed agent) {
        if (agent.steering) {
            return;
        }
        agent.steering = true;
        if (steeringSize == steering.length) {
            // Drop detached agents and spent headings before growing, so the list stays bounded
            // even when the scheduler is never backlogged and steerAll() does not run.
            int kept = 0;
            for (int i = 0; i < steeringSize; i++) {
                var other = steering[i];
                if (agents.get(other.mob) == other && other.movement.steerable(other.level.getGameTime())) {
                    steering[kept++] = other;
                } else {
                    other.steering = false;
                }
            }
            Arrays.fill(steering, kept, steeringSize, null);
            steeringSize = kept;
            if (steeringSize == steering.length) {
                steering = Arrays.copyOf(steering, steeringSize * 2);
            }
        }
        steering[steeringSize++] = agent;
    }

    private void steerAll() {
        long begin = System.nanoTime();
        int kept = 0;
        for (int i = 0; i < steeringSize; i++) {
            var agent = steering[i];
            long gameTime = agent.level.getGameTime();
            if (agents.get(agent.mob) == agent) {
                agent.movement.steer(gameTime);
                if (agent.movement.steerable(gameTime)) {
                    steering[kept++] = agent;
                    continue;
                }
            }
            agent.steering = false;
        }
        Arrays.fill(steering, kept, steeringSize, null);
        steerVisited += steeringSize;
        steeringSize = kept;
        steerNanos += System.nanoTime() - begin;
        steerPasses++;
    }

    /**
     * Overload degradation: after {@link #DEGRADE_AFTER} consecutive backlogged ticks, agents that
     * are neither near a player nor engaged use twice their far interval, until the scheduler has
     * been clean for {@link #RECOVER_AFTER} ticks. Near, engaged and moving agents are unaffected and
     * the due queue stays ordered by due tick, so every agent is still served (no starvation).
     */
    @Override public boolean degradation() {
        checkThread();
        return degradation;
    }

    @Override public void degradation(boolean enabled) {
        checkThread();
        degradation = enabled;
        if (!enabled) {
            degraded = false;
            backlogStreak = 0;
            cleanStreak = 0;
        }
    }

    private void pressure(boolean late) {
        if (!degradation) {
            return;
        }
        if (late) {
            cleanStreak = 0;
            if (++backlogStreak >= DEGRADE_AFTER) {
                degraded = true;
            }
        } else {
            backlogStreak = 0;
            if (degraded && ++cleanStreak >= RECOVER_AFTER) {
                degraded = false;
                cleanStreak = 0;
            }
        }
        if (degraded) {
            degradedTicks++;
        }
    }

    /**
     * Indexed binary min-heap of agents by (due, order). It serves agents in exactly the order the
     * previous {@code TreeSet} with the same comparator did, since order values are unique, without
     * allocating a tree node per scheduling or comparing through lambdas.
     */
    private final class DueQueue {
        private Managed[] heap = new Managed[64];
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        Managed first() {
            if (size == 0) {
                throw new java.util.NoSuchElementException();
            }
            return heap[0];
        }

        Managed pollFirst() {
            if (size == 0) {
                return null;
            }
            var first = heap[0];
            removeAt(0);
            return first;
        }

        void add(Managed agent) {
            if (agent.queued >= 0) {
                throw new IllegalStateException("Agent already queued");
            }
            if (size == heap.length) {
                heap = Arrays.copyOf(heap, size * 2);
            }
            heap[size] = agent;
            agent.queued = size;
            up(size++);
        }

        boolean remove(Managed agent) {
            int index = agent.queued;
            if (index < 0 || index >= size || heap[index] != agent) {
                return false;
            }
            removeAt(index);
            return true;
        }

        private void removeAt(int index) {
            var removed = heap[index];
            removed.queued = -1;
            var last = heap[--size];
            heap[size] = null;
            if (index < size) {
                heap[index] = last;
                last.queued = index;
                down(index);
                if (heap[index] == last) {
                    up(index);
                }
            }
        }

        private static boolean before(Managed a, Managed b) {
            return a.due < b.due || (a.due == b.due && a.order < b.order);
        }

        private void up(int index) {
            var agent = heap[index];
            while (index > 0) {
                int parent = (index - 1) >>> 1;
                var above = heap[parent];
                if (!before(agent, above)) {
                    break;
                }
                heap[index] = above;
                above.queued = index;
                index = parent;
            }
            heap[index] = agent;
            agent.queued = index;
        }

        private void down(int index) {
            var agent = heap[index];
            int half = size >>> 1;
            while (index < half) {
                int child = 2 * index + 1;
                int right = child + 1;
                if (right < size && before(heap[right], heap[child])) {
                    child = right;
                }
                var below = heap[child];
                if (!before(below, agent)) {
                    break;
                }
                heap[index] = below;
                below.queued = index;
                index = child;
            }
            heap[index] = agent;
            agent.queued = index;
        }

        /** Agents due at or before {@code tick}; visits only those and their direct children. */
        int countDue(long tick) {
            if (size == 0) {
                return 0;
            }
            int count = 0;
            int[] stack = new int[32];
            int top = 0;
            stack[top++] = 0;
            while (top > 0) {
                int index = stack[--top];
                if (heap[index].due > tick) {
                    continue;
                }
                count++;
                int child = 2 * index + 1;
                if (top + 2 > stack.length) {
                    stack = Arrays.copyOf(stack, stack.length * 2);
                }
                if (child < size) stack[top++] = child;
                if (child + 1 < size) stack[top++] = child + 1;
            }
            return count;
        }

        void clear() {
            for (int i = 0; i < size; i++) {
                heap[i].queued = -1;
                heap[i] = null;
            }
            size = 0;
        }
    }

    private void schedule(Managed agent, long time) {
        due.remove(agent);
        agent.due = time;
        agent.order = order++;
        due.add(agent);
    }

    private void checkLevel(ServerLevel level) {
        if (level.getServer() != server) {
            throw new IllegalArgumentException("Level does not belong to this server");
        }
    }

    private void checkThread() {
        if (closed || !server.isSameThread()) {
            throw new IllegalStateException("Observatory requires the active server thread");
        }
    }

    @Override public void close() {
        dev.chunkobservatory.api.Movement.releaseChunks();
        for (var mob : agents.keySet().toArray(Mob[]::new)) {
            detach(mob);
        }
        signals.clear();
        groups.clear();
        squads.clear();
        fields.clear();
        Arrays.fill(steering, 0, steeringSize, null);
        steeringSize = 0;
        for (var pending : paths.shutdownNow()) {
            ((PathTask) pending).result.cancel(false);
        }
        closed = true;
    }

    private final class Managed implements Agent {
        final Mob mob;
        final ServerLevel level;
        final ResourceLocation id;
        final Settings settings;
        final Cognition.Action<Agent> program;
        final Cognition.Blackboard board = new Cognition.Blackboard();
        final Movement.Driver movement;
        final Evidence evidence;
        UUID seen;
        long cursor;
        long due;
        long order;
        /** Position in {@link #due}, or -1 when not queued. */
        int queued = -1;
        long localTick;
        long nextDecision;
        long wakeTick;
        long engagedUntil;
        boolean near;
        boolean steering;
        boolean afloat;
        SpatialMemory memory;
        Adaptation adaptation;
        Map<ResourceLocation, Squad.Member> memberships;
        int visionCursor;
        Class<? extends LivingEntity> visionType;
        Predicate<LivingEntity> visionFilter;

        @Override public void visionTargets(Class<? extends LivingEntity> type, Predicate<LivingEntity> filter) {
            checkThread();
            Objects.requireNonNull(type);
            visionFilter = Objects.requireNonNull(filter);
            visionType = type;
            visionCursor = 0;
        }

        Managed(Mob mob, ServerLevel level, ResourceLocation id, Settings settings, Cognition.Action<Agent> program) {
            this.mob = mob;
            this.level = level;
            this.id = id;
            this.settings = settings;
            this.program = program;
            movement = new Movement.Driver(mob, driver -> steering(this));
            localTick = level.getGameTime();
            evidence = settings.persistent()
                    ? mob.getData(ObservatoryData.MEMORY).acquire(id, localTick) : new Evidence();
            var ring = signals.get(level);
            cursor = ring == null ? 0 : ring.next;
        }

        boolean update() {
            localTick = level.getGameTime();
            board.expire(localTick);
            evidence.expire(localTick);
            seen = null;
            boolean near = settings.vision() ? scanVision()
                    : level.hasNearbyAlivePlayer(mob.getX(), mob.getY(), mob.getZ(), settings.range());
            if (settings.signals()) {
                scanSignals();
            }
            var result = program.tick(this);
            if (agents.get(mob) == this) {
                if (result != Cognition.Status.RUNNING) {
                    program.stop(this);
                }
            }
            return near;
        }

        private boolean scanVision() {
            int range = settings.range();
            LivingEntity best = null;
            double nearest = range * (double) range;
            Vec3 eye = mob.getEyePosition();
            Vec3 view = mob.getLookAngle();
            boolean near = false;
            List<? extends LivingEntity> candidates;
            if (visionType != null) {
                candidates = level.getEntitiesOfClass(visionType, mob.getBoundingBox().inflate(range));
            } else if (level.players().size() <= 16) {
                candidates = level.players();
            } else {
                candidates = level.getEntitiesOfClass(ServerPlayer.class, mob.getBoundingBox().inflate(range));
            }
            int count = candidates.size();
            int start = count == 0 ? 0 : Math.floorMod(visionCursor, count);
            LivingEntity first = null;
            LivingEntity second = null;
            int inspected = visionType == null ? count : Math.min(16, count);
            for (int offset = 0; offset < inspected; offset++) {
                var target = candidates.get((start + offset) % count);
                if (target == mob || !target.isAlive() || target.isSpectator() || target instanceof FakePlayer) {
                    continue;
                }
                double x = target.getX() - eye.x;
                double y = target.getEyeY() - eye.y;
                double z = target.getZ() - eye.z;
                double distance = x * x + y * y + z * z;
                if (distance > range * (double) range) {
                    continue;
                }
                if (visionType != null && !visionFilter.test(target)) {
                    continue;
                }
                near = true;
                if (target.isInvisible()
                        || x * view.x + y * view.y + z * view.z < -0.17 * Math.sqrt(distance)
                        || !level.hasChunkAt(target.blockPosition())) {
                    continue;
                }
                double effective = Math.min(range, 8 + level.getMaxLocalRawBrightness(target.blockPosition()) * 2);
                if (distance <= effective * effective) {
                    if (first == null) {
                        first = target;
                        visionCursor = (start + offset + 1) % count;
                    } else if (second == null) {
                        second = target;
                    }
                    if (distance <= nearest) {
                        nearest = distance;
                        best = target;
                    }
                }
            }
            if (visionType != null && first == null && count > 0) {
                visionCursor = (start + inspected) % count;
            }
            if (best != null && !observeVisible(best, range)) {
                var alternate = first == best ? second : first;
                if (alternate != null) {
                    observeVisible(alternate, range);
                }
            }
            return near;
        }

        private boolean observeVisible(LivingEntity target, int range) {
            var visible = Environment.visibility(level, mob, target.getEyePosition(), range);
            if (visible != Environment.Visibility.DIRECT && visible != Environment.Visibility.PERIPHERAL) {
                return false;
            }
            seen = target.getUUID();
            evidence.remember(new Evidence.Observation(seen, Evidence.Sense.VISION, target.position(),
                    target.getDeltaMovement(), localTick, 600, visible == Environment.Visibility.DIRECT ? 1 : 0.6));
            return true;
        }

        private void scanSignals() {
            var ring = signals.get(level);
            if (ring == null) {
                return;
            }
            cursor = Math.max(cursor, ring.next - 24);
            int rays = 2;
            while (cursor < ring.next) {
                var signal = ring.events[(int) (cursor++ % SIGNAL_CAPACITY)];
                long age = localTick - signal.tick();
                if (age < 0 || age > 160 || signal.subject().equals(mob.getUUID())) {
                    continue;
                }
                double distance = mob.position().distanceTo(signal.position());
                int radius = Math.min(settings.range(), signal.radius());
                if (distance >= radius) {
                    continue;
                }
                double certainty = (1 - distance / radius) * 0.7;
                if (signal.sense() != Evidence.Sense.TRAIL) {
                    boolean clear = rays-- > 0 && Environment.visible(level, mob, signal.position().add(0, 0.2, 0));
                    if (!clear) {
                        certainty *= signal.sense() == Evidence.Sense.VIBRATION ? 0.65 : 0.35;
                    }
                }
                evidence.remember(new Evidence.Observation(signal.subject(), signal.sense(), signal.position(),
                        Vec3.ZERO, signal.tick(), signal.sense() == Evidence.Sense.TRAIL ? 600 : 200, certainty));
            }
        }

        @Override public Mob mob() { return mob; }
        @Override public ServerLevel level() { return level; }
        @Override public long now() { return localTick; }
        @Override public Cognition.Blackboard blackboard() { return board; }
        @Override public Evidence evidence() { return evidence; }
        @Override public Movement.Driver movement() { return movement; }
        @Override public boolean observed(UUID subject) { return subject.equals(seen); }
        @Override public double healthFraction() { return mob.getHealth() / Math.max(1.0, mob.getMaxHealth()); }
        @Override public int light() { return level.getMaxLocalRawBrightness(mob.blockPosition()); }

        @Override public SpatialMemory memory() {
            checkThread();
            if (memory == null) {
                memory = settings.persistent() ? mob.getData(ObservatoryData.MEMORY).places(localTick)
                        : new SpatialMemory(StoredMemory.PLACES);
            }
            return memory;
        }

        @Override public Adaptation adaptation() {
            checkThread();
            if (adaptation == null) {
                adaptation = settings.persistent() ? mob.getData(ObservatoryData.MEMORY).adaptation()
                        : new Adaptation(Adaptation.Settings.DEFAULT);
            }
            return adaptation;
        }

        @Override public Squad.Member squad(ResourceLocation group) {
            checkThread();
            Objects.requireNonNull(group);
            if (agents.get(mob) != this) {
                throw new IllegalStateException("Agent is detached");
            }
            if (memberships == null) {
                memberships = new HashMap<>(4);
            }
            var member = memberships.get(group);
            if (member != null && member.active()) {
                return member;
            }
            memberships.remove(group);
            if (memberships.size() >= SQUADS_PER_AGENT) {
                throw new IllegalStateException("Agent squad limit reached");
            }
            member = squadFor(level, group).join(mob.getUUID(), mob::position);
            if (member != null) {
                memberships.put(group, member);
            }
            return member;
        }

        void leaveSquads() {
            if (memberships == null) {
                return;
            }
            for (var entry : memberships.entrySet()) {
                entry.getValue().leave();
                var key = new Group(level, entry.getKey());
                var squad = squads.get(key);
                if (squad != null && squad.isEmpty()) {
                    squads.remove(key);
                }
            }
            memberships = null;
        }

        @Override public void engage(int ticks) {
            checkThread();
            if (ticks < 0 || ticks > 12_000) {
                throw new IllegalArgumentException("Engagement must be 0-12000 ticks");
            }
            engagedUntil = ticks == 0 ? 0 : tick + ticks;
            if (ticks > 0 && agents.get(mob) == this && nextDecision > tick + settings.nearInterval()) {
                nextDecision = tick + settings.nearInterval();
                if (due > nextDecision) {
                    schedule(this, nextDecision);
                }
            }
        }

        @Override public void wake() {
            checkThread();
            if (agents.get(mob) == this) {
                if (wakes.add(this)) {
                    wakeTick = tick + 1;
                }
                nextDecision = Math.min(nextDecision, tick + 1);
                if (due > tick + 1) {
                    schedule(this, tick + 1);
                }
            }
        }

        @Override public void detach() {
            checkThread();
            if (agents.get(mob) == this) {
                ObservatoryRuntime.this.detach(mob);
            }
        }

        @Override public void publish(ResourceLocation group, Evidence.Observation observation) {
            checkThread();
            Objects.requireNonNull(group);
            Objects.requireNonNull(observation);
            if (groups.size() >= GROUP_CAPACITY) {
                groups.entrySet().removeIf(entry ->
                        entry.getValue().confidence(entry.getKey().level().getGameTime()) <= 0);
            }
            var key = new Group(level, group);
            var previous = groups.get(key);
            if ((previous == null && groups.size() < GROUP_CAPACITY)
                    || (previous != null && previous.tick() <= observation.tick())) {
                groups.put(key, observation);
            }
        }

        @Override public Evidence.Observation shared(ResourceLocation group) {
            checkThread();
            var body = groups.get(new Group(level, group));
            return body != null && body.confidence(localTick) > 0 ? body : null;
        }
    }
}
