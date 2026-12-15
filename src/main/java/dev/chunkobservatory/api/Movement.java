package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;

/** Movement helpers for opt-in agents. Call from the owning server thread. */
public final class Movement {
    private Movement() {}

    public enum State { IDLE, PLANNING, MOVING, ARRIVED, BLOCKED }

    /** Why the last plan or route attempt failed (since 2.2.0). */
    public enum Failure { NONE, UNREACHABLE, SEARCH_LIMIT, UNLOADED, OUT_OF_RANGE, UNSUPPORTED_BODY, INVALID_GOAL, STUCK, DOOR }

    /**
     * Route exchange between drivers, such as members of a {@link Squad} (since 2.2.0). A shared
     * route is never trusted blindly: the receiving driver revalidates every waypoint against its
     * own body and the current world, and replans when one fails.
     */
    public interface RouteShare {
        /** A recent route from near {@code start} to exactly {@code goal}, or null. */
        List<BlockPos> find(BlockPos start, BlockPos goal, long now);

        void offer(BlockPos start, BlockPos goal, List<BlockPos> path, long now);
    }

    /**
     * Counters for one driver (since 2.2.0). Searches include local repairs; {@code repaired} counts
     * repairs that spliced the rest of the old route instead of replanning it from scratch.
     */
    public record Diagnostics(int searches, int repairs, int repaired, int replans, int failures, long expansions,
                              Failure lastFailure, int reused) {}

    /**
     * Cumulative navigation counters of every {@link Driver} on the server thread, for diagnostics and
     * benchmarks. Values only grow; subtract two snapshots to measure an interval.
     *
     * @param searches route searches started, including local repairs and the cardinal retry
     * @param slices calls that advanced a search
     * @param polled frontier entries removed by those searches
     * @param samples terrain samples requested by searches (not counted by the 2.2.0 terrain model: 0)
     * @param sampleHits samples answered from a cache (not counted by the 2.2.0 terrain model: 0)
     * @param found searches that produced a route
     * @param failed searches that ended unreachable or at the node limit
     */
    public record Counters(long searches, long slices, long polled, long samples, long sampleHits, long found,
                           long failed) {}

    private static long totalSearches, totalSlices, totalPolled, totalFound, totalFailed, totalSteered;
    /**
     * Why active routes were dropped, for benchmarks (read reflectively; not API): a waypoint that
     * timed out, a route that revalidation found blocked, local repairs started, and the cardinal
     * retry after a search hit its node limit.
     */
    private static long totalTimeouts, totalInvalidated, totalRepairs, totalCardinalRetries;

    /** Longest gap, in ticks, over which {@link Driver#steer} reuses a validated waypoint target. */
    public static final int STEER_TICKS = 4;

    /** Ticks in which a deferred driver kept its validated heading; only grows. */
    public static long steeredTicks() {
        return totalSteered;
    }

    /** Reads the counters. Call from the server thread that runs the drivers. */
    public static Counters counters() {
        return new Counters(totalSearches, totalSlices, totalPolled, 0, 0, totalFound, totalFailed);
    }

    /**
     * Revalidates each waypoint before use. Specialized mobs should supply their own MoveControl.
     *
     * <p>Since 2.2.0 ground terrain is evaluated from collision shapes: the body rests on the
     * highest collision surface under its footprint and every transition sweeps the body box at the
     * higher surface. Rises above the step height use a jump up to the profile limit; descents are
     * limited by the profile's safe drop. Unloaded terrain is never treated as passable.
     */
    public static final class Driver {
        private static final int SEARCH_LIMIT = 384;
        private static final int REPAIR_LIMIT = 160;
        /** Squared distance at which a turning waypoint counts as reached when its corner is not clear. */
        private static final double TURN_REACH = 0.09;
        /** Distance a mob must close on its waypoint to count as progress, and ticks without it that count as stalled. */
        private static final double PROGRESS = 0.05;
        private static final int STALL_TICKS = 6;
        private static final int REPAIR_HORIZON = 12;
        private static final int REPAIR_MARGIN = 3;
        private final Mob mob;
        private NavigationProfile profile;
        private NavigationProfile active;
        private TerrainModel model;
        private LevelVolume volume;
        private ToIntFunction<BlockPos> penalty;
        private BlockPos goal;
        private BlockPos plannedGoal;
        /** The goal requested when {@link #plannedGoal} was resolved; they differ for corner-centred bodies. */
        private BlockPos requestedGoal;
        private RouteSearch.Mode mode;
        private RouteSearch search;
        private List<BlockPos> tail;
        private boolean cardinalRetry;
        private Path swimPath;
        private List<BlockPos> path = List.of();
        private BlockPos origin;
        private int index;
        private int age;
        private boolean shortcut;
        private int waypointTimeout = 12;
        /** Closest distance to the current waypoint so far, and the age at which it last shrank. */
        private double closest;
        private int progressAge;
        private long nextPlan;
        private long nextLookahead;
        // Last waypoint target validated by follow() and the tick it was validated, for steer().
        private Vec3 steerTarget;
        private long steeredAt;
        // Told about every new steer target, so a scheduler can steer only drivers that have one.
        private final java.util.function.Consumer<Driver> headings;
        private long doorsRefusedUntil;
        private int consecutiveFailures;
        private BlockPos failedGoal;
        private boolean doorRefused;
        private double speed;
        private State state = State.IDLE;
        private Failure failure = Failure.NONE;
        private int searches, repairs, repaired, replans, failures, reused;
        private RouteShare share;
        private long expansions;
        // Terrain changes (since 2.4.0-dev): off until a mod passes an access.
        private TerrainAccess terrain;
        private TerrainAccess.Refusal terrainRefusal = TerrainAccess.Refusal.NONE;
        private long terrainOffUntil;
        private long lastChange = Long.MIN_VALUE / 2;
        private TerrainWork.Rules workRules;
        private TerrainWork.Search workSearch;
        private boolean workRoute;
        private TerrainWork.Step pending;
        private final ArrayList<BlockPos> breaksLeft = new ArrayList<>();
        private BlockPos placeLeft;
        private BlockPos breaking;
        private long breakStart;
        private int breakTicks;
        private int lastStage = -1;

        public Driver(Mob mob) {
            this(mob, null);
        }

        /**
         * A driver that reports each new heading that {@link #steer} could reuse (since 2.2.0). The
         * listener runs on the server thread inside {@link #advance}, right after the waypoint was
         * validated, whoever called {@code advance}. A scheduler that defers drivers can keep the
         * reported drivers in a list and call {@code steer} only on them, dropping a driver once
         * {@link #steerable} is false; until the next report, {@code steer} would do nothing for it.
         *
         * @param headings called with this driver for every new heading, or null
         */
        public Driver(Mob mob, java.util.function.Consumer<Driver> headings) {
            this.mob = Objects.requireNonNull(mob);
            this.headings = headings;
        }

        public State moveTo(BlockPos goal, RouteSearch.Mode mode, double speed) {
            Objects.requireNonNull(goal);
            Objects.requireNonNull(mode);
            if (!Double.isFinite(speed) || speed <= 0 || speed > 4) {
                throw new IllegalArgumentException("Invalid movement speed");
            }
            this.speed = speed;
            if (mode != this.mode || this.goal == null
                    || (state == State.ARRIVED && !goal.equals(this.goal))) {
                resetPlan();
                this.mode = mode;
                model = null;
                state = State.PLANNING;
            } else if (!goal.equals(this.goal)) {
                // A new goal must not be steered toward the old route's waypoint while deferred.
                steerTarget = null;
            }
            this.goal = goal.immutable();
            return state;
        }

        /** Replaces the derived movement profile (since 2.2.0). Null restores the mob-derived profile. */
        public void profile(NavigationProfile profile) {
            this.profile = profile;
            model = null;
            resetPlan();
            if (goal != null && state != State.ARRIVED) {
                state = State.PLANNING;
            }
        }

        /** The explicit profile, or null when the driver derives one from the mob (since 2.2.0). */
        public NavigationProfile profile() {
            return profile;
        }

        /**
         * Optional extra cost per ground cell from 0 to 64, used by the planner only (since 2.2.0).
         * Runs on the server thread during planning; it must be cheap and must not touch the world.
         */
        public void penalty(ToIntFunction<BlockPos> penalty) {
            this.penalty = penalty;
        }

        /** The planner's cost penalty, or null; for tactics that add to it and restore it. */
        ToIntFunction<BlockPos> penaltyFunction() {
            return penalty;
        }

        /**
         * Shares routes with other drivers (since 2.2.0). Before searching, the driver asks for a
         * recent route to the same goal from an adjacent start; after a successful search it offers
         * its own. Null disables sharing. Only ground routes of bodies with the same profile should
         * share a channel.
         */
        public void share(RouteShare share) {
            this.share = share;
        }

        /**
         * Lets this driver break, dig or place blocks when no walking route exists (since 2.4.0-dev); null,
         * the default, turns it off. See {@link TerrainAccess} for every check made before a change.
         */
        public void terrain(TerrainAccess access) {
            if (access == terrain) {
                return;
            }
            terrain = access;
            terrainOffUntil = 0;
            terrainRefusal = TerrainAccess.Refusal.NONE;
            resetPlan();
            if (goal != null && state != State.ARRIVED) {
                state = State.PLANNING;
            }
        }

        /** The terrain access, or null when this driver changes no blocks (since 2.4.0-dev). */
        public TerrainAccess terrain() {
            return terrain;
        }

        /** Why the last terrain change was refused; NONE after one succeeded or before any (since 2.4.0-dev). */
        public TerrainAccess.Refusal terrainRefusal() {
            return terrainRefusal;
        }

        /** Whether the current route breaks or places blocks (since 2.4.0-dev). */
        public boolean changesTerrain() {
            return workRoute || workSearch != null;
        }

        /** Why the last plan failed; NONE after a successful plan (since 2.2.0). */
        public Failure failure() {
            return failure;
        }

        /** The remaining planned waypoints, as an immutable snapshot (since 2.2.0). */
        public List<BlockPos> remaining() {
            return index < path.size() ? List.copyOf(path.subList(index, path.size())) : List.of();
        }

        public Diagnostics diagnostics() {
            return new Diagnostics(searches, repairs, repaired, replans, failures, expansions, failure, reused);
        }

        /** During active routes the runtime schedules this separately from decision cadence. Each work unit is at most one search pop. */
        public State advance(ServerLevel level, int work) {
            if (goal != null && mode == RouteSearch.Mode.GROUND && keepsAfloat(mob)) {
                // A walking body that stepped or was pushed into deep fluid keeps its head up, as
                // vanilla FloatGoal does, also once arrived or blocked. Sunk to the floor of a pool,
                // its feet are a full block below the bank, no route starts there and it drowns.
                mob.getJumpControl().jump();
            }
            if (goal == null || state == State.ARRIVED) {
                return state;
            }
            if (mob.level() != level) {
                throw new IllegalArgumentException("Movement must advance in the mob's level");
            }
            try {
                return step(level, work);
            } finally {
                if (volume != null) {
                    volume.reset();
                }
                if (model != null) {
                    model.endRevalidation();
                }
            }
        }

        private State step(ServerLevel level, int work) {
            var body = profile != null ? profile : derived();
            if (body == null) {
                resetPlan();
                return fail(Failure.UNSUPPORTED_BODY);
            }
            long now = level.getGameTime();
            if (failedGoal != null && !goal.closerThan(failedGoal, 4)) {
                consecutiveFailures = 0;
                failedGoal = null;
            }
            if (doorsRefusedUntil > now && body.doorPermission() != null) {
                body = body.withDoors(null);
            }
            if (model == null || volume == null || volume.level != level || !sameBody(body, active)) {
                if (model != null) {
                    resetPlan();
                }
                active = body;
                volume = new LevelVolume(level);
                model = new TerrainModel(volume, mode, body, mob);
            }
            if (plannedGoal != null && tail == null && !goal.closerThan(plannedGoal, 4) && now >= nextPlan) {
                resetPlan();
            }
            if (index < path.size()) {
                advancePath(level);
                if (index < path.size() || state != State.PLANNING) {
                    return state;
                }
            }
            if (workSearch != null) {
                return advanceWork(level, work);
            }
            if (search == null) {
                if (now < nextPlan) {
                    return state;
                }
                nextPlan = now + backoff();
                if (!goal.closerThan(mob.blockPosition(), 56)) {
                    return fail(Failure.OUT_OF_RANGE);
                }
                model.caching(true);
                model.clear();
                if (!volume.available(goal.getX(), goal.getZ())) {
                    return fail(Failure.UNLOADED);
                }
                var resolved = resolveGoal(goal);
                if (resolved == null) {
                    return fail(Failure.INVALID_GOAL);
                }
                plannedGoal = resolved;
                requestedGoal = goal;
                origin = start();
                var known = share == null || mode != RouteSearch.Mode.GROUND ? null : share.find(origin, plannedGoal, now);
                if (known != null && !known.isEmpty() && usable(known.getFirst())) {
                    reused++;
                    consecutiveFailures = 0;
                    failure = Failure.NONE;
                    path = known;
                    index = 0;
                    model.clear();
                    state = State.MOVING;
                    advancePath(level);
                    return state;
                }
                search = beginSearch(origin, plannedGoal, SEARCH_LIMIT);
                state = State.PLANNING;
            }
            int slice = Math.clamp(work, 1, 32);
            long before = search.polled;
            var result = search.advance(slice);
            totalSlices++;
            totalPolled += search.polled - before;
            if (result != RouteSearch.Status.SEARCHING) {
                if (result == RouteSearch.Status.FOUND) totalFound++;
                else totalFailed++;
            }
            if (result == RouteSearch.Status.LIMIT && tail == null && mode == RouteSearch.Mode.GROUND && !cardinalRetry) {
                expansions += search.expanded();
                cardinalRetry = true;
                totalCardinalRetries++;
                model.clear();
                search = beginSearch(origin, plannedGoal, SEARCH_LIMIT);
                return state;
            }
            if (result != RouteSearch.Status.SEARCHING) {
                expansions += search.expanded();
                cardinalRetry = false;
                var found = search.path();
                search = null;
                if (tail != null) {
                    var rest = tail;
                    tail = null;
                    if (result == RouteSearch.Status.FOUND) {
                        repaired++;
                        var joined = new ArrayList<BlockPos>(found.size() + rest.size());
                        joined.addAll(found);
                        joined.addAll(rest);
                        path = List.copyOf(joined);
                        index = 0;
                        age = 0;
                        model.clear();
                        state = State.MOVING;
                        advancePath(level);
                        return state;
                    }
                    // The local detour failed: fall back to a full plan to the real goal.
                    replans++;
                    plannedGoal = null;
                    nextPlan = now;
                    model.clear();
                    state = State.PLANNING;
                    return state;
                }
                path = found;
                index = 0;
                model.clear();
                if (result == RouteSearch.Status.FOUND) {
                    consecutiveFailures = 0;
                    failure = Failure.NONE;
                    if (share != null && !path.isEmpty() && mode == RouteSearch.Mode.GROUND) {
                        share.offer(origin, plannedGoal, path, now);
                    }
                    if (path.isEmpty() && mob.position().distanceToSqr(waypoint(plannedGoal)) >= 0.40) {
                        path = List.of(plannedGoal);
                    }
                    state = path.isEmpty() ? arrivalState() : State.MOVING;
                    if (!path.isEmpty()) {
                        advancePath(level);
                    }
                } else {
                    path = List.of();
                    if (beginWork(level, body)) {
                        state = State.PLANNING;
                        return state;
                    }
                    plannedGoal = null;
                    fail(result == RouteSearch.Status.LIMIT ? Failure.SEARCH_LIMIT : Failure.UNREACHABLE);
                }
            }
            return state;
        }

        private State fail(Failure reason) {
            failure = reason;
            failedGoal = goal;
            failures++;
            consecutiveFailures = Math.min(consecutiveFailures + 1, 8);
            state = State.BLOCKED;
            return state;
        }

        /** Replanning after failures waits 20, 40, 80 then 160 ticks, so a hopeless goal stays cheap. */
        private int backoff() {
            return 20 << Math.min(3, Math.max(0, consecutiveFailures - 1));
        }

        /** The mob-derived profile, reusing the previous one while the body is unchanged. */
        private NavigationProfile derived() {
            if (!NavigationProfile.supports(mob)) {
                return null;
            }
            var last = active;
            if (last != null && profile == null && last.width() == Math.clamp(mob.getBbWidth(), 0.1, 2.98)
                    && last.height() == Math.clamp(mob.getBbHeight(), 0.1, 4)
                    && last.stepHeight() == Math.clamp(mob.maxUpStep(), 0, 1.5)
                    && last.safeDrop() == Math.clamp(mob.getMaxFallDistance(), 0, 16) && last.doorPermission() == null
                    && last.climbing() == null) {
                return last;
            }
            return NavigationProfile.of(mob);
        }

        static boolean sameBody(NavigationProfile a, NavigationProfile b) {
            return b != null && a.width() == b.width() && a.height() == b.height() && a.stepHeight() == b.stepHeight()
                    && a.jumpHeight() == b.jumpHeight() && a.canJump() == b.canJump() && a.safeDrop() == b.safeDrop()
                    && a.doorPermission() == b.doorPermission() && java.util.Objects.equals(a.climbing(), b.climbing());
        }

        /** The node the body rests in; a mob in the air above its floor uses the cell below. */
        /** Vertical, then horizontal search order for {@link #resolveGoal}: nearest first. */
        private static final int[][] GOAL_OFFSETS = {
                {0, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, -2, 0},
                {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1},
                {1, -1, 0}, {-1, -1, 0}, {0, -1, 1}, {0, -1, -1},
                {1, 1, 0}, {-1, 1, 0}, {0, 1, 1}, {0, 1, -1},
                {1, 0, 1}, {1, 0, -1}, {-1, 0, 1}, {-1, 0, -1}};

        /**
         * The node to plan to for a requested goal (since 2.2.0). Perceived positions are often not
         * standable cells (the edge of a stair, the air above a slab, mid-jump), so the nearest usable
         * node within one block horizontally (two below, one above) is chosen in a fixed order. A body
         * spanning an even number of columns is centred on block corners, so the four corner nodes that
         * cover each candidate column are tried too. Null when nothing nearby fits.
         */
        private BlockPos resolveGoal(BlockPos target) {
            int corners = model.offset == 0 ? 1 : 4;
            for (var offset : GOAL_OFFSETS) {
                for (int i = 0; i < corners; i++) {
                    int x = target.getX() + offset[0] - (i & 1);
                    int y = target.getY() + offset[1];
                    int z = target.getZ() + offset[2] - (i >> 1);
                    if (volume.available(x, z) && model.cost(x, y, z) > 0) {
                        return x == target.getX() && y == target.getY() && z == target.getZ() ? target : new BlockPos(x, y, z);
                    }
                }
            }
            return null;
        }

        private BlockPos start() {
            double offset = model.offset;
            var start = offset == 0 ? mob.blockPosition()
                    : BlockPos.containing(mob.getX() - offset, mob.getY(), mob.getZ() - offset);
            if (mode != RouteSearch.Mode.GROUND || model.cost(start.getX(), start.getY(), start.getZ()) > 0) {
                return start;
            }
            // The mob may stand where no node is: on the low step of a stair (the stair cell is not a
            // node, the cell above it is), mid-jump, or overlapping a neighbouring column. Choose the
            // node whose floor matches the feet, nearest first. Only floors the body can step onto or
            // drop from without falling further are accepted.
            double feet = mob.getY();
            BlockPos best = null;
            double bestScore = Double.MAX_VALUE;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        int x = start.getX() + dx, y = start.getY() + dy, z = start.getZ() + dz;
                        if (!volume.available(x, z) || model.cost(x, y, z) <= 0) {
                            continue;
                        }
                        double floor = model.floor(x, y, z);
                        double rise = floor - feet;
                        if (rise > Math.max(model.step, 0.6) + TerrainModel.EPSILON || rise < -1.3) {
                            continue;
                        }
                        double cx = x + 0.5 + offset - mob.getX();
                        double cz = z + 0.5 + offset - mob.getZ();
                        double score = cx * cx + cz * cz + Math.abs(rise);
                        if (score < bestScore) {
                            bestScore = score;
                            best = new BlockPos(x, y, z);
                        }
                    }
                }
            }
            return best == null ? start : best;
        }

        private RouteSearch beginSearch(BlockPos from, BlockPos to, int limit) {
            searches++;
            totalSearches++;
            var terrain = model;
            ToIntFunction<BlockPos> cost = penalty == null
                    ? pos -> terrain.cost(pos.getX(), pos.getY(), pos.getZ())
                    : pos -> {
                        int base = terrain.cost(pos.getX(), pos.getY(), pos.getZ());
                        return base <= 0 ? 0 : Math.min(255, base + Math.clamp(penalty.applyAsInt(pos), 0, 64));
                    };
            return new RouteSearch(mode, from, to, cost, terrain::edge, limit, true,
                    mode == RouteSearch.Mode.GROUND && !cardinalRetry,
                    mode == RouteSearch.Mode.GROUND ? Math.max(1, active.descentLimit()) : 1,
                    mode == RouteSearch.Mode.GROUND ? terrain.climb : 0);
        }

        private void advancePath(ServerLevel level) {
            if (mode != RouteSearch.Mode.SWIM || !(mob.getNavigation() instanceof WaterBoundPathNavigation navigation)) {
                follow(level);
                return;
            }
            if (swimPath == null) {
                if (!navigation.isDone()) {
                    state = State.BLOCKED;
                    return;
                }
                var nodes = new ArrayList<Node>(path.size());
                for (var point : path) {
                    var node = new Node(point.getX(), point.getY(), point.getZ());
                    node.type = PathType.WATER;
                    nodes.add(node);
                }
                var route = new Path(nodes, plannedGoal, true);
                if (!navigation.moveTo(route, speed)) {
                    resetPlan();
                    state = State.BLOCKED;
                    return;
                }
                swimPath = navigation.getPath();
            }
            if (mob.position().distanceToSqr(waypoint(plannedGoal)) < 0.40) {
                State arrived = arrivalState();
                resetPlan();
                state = arrived;
                return;
            }
            model.caching(false);
            if (navigation.getPath() != swimPath || navigation.isDone() || !usable(swimPath.getNextNodePos())) {
                resetPlan();
                state = State.BLOCKED;
                return;
            }
            navigation.setSpeedModifier(speed);
            state = State.MOVING;
        }

        private boolean usable(BlockPos pos) {
            return model.cost(pos.getX(), pos.getY(), pos.getZ()) > 0;
        }

        private void follow(ServerLevel level) {
            if (workRoute) {
                followWork(level);
                return;
            }
            // Revalidation reads the current world; planning caches are not reused here. Repeated
            // queries within this one step share a small memo that is discarded with the step.
            model.revalidating();
            doorRefused = false;
            BlockPos next = path.get(index);
            Vec3 target = waypoint(next);
            double reach = mob.position().distanceToSqr(target);
            if (reach < 0.40 && (reach < TURN_REACH || !turnsHere(level))) {
                index++;
                age = 0;
                if (index == path.size()) {
                    state = arrivalState();
                    halt();
                    return;
                }
                next = path.get(index);
                target = waypoint(next);
            }
            // A shortcut found below was checked on this tick from this position; checking it again
            // before moving would give the same answer.
            boolean checked = false;
            if (age == 0 && mode == RouteSearch.Mode.GROUND) {
                shortcut = false;
                waypointTimeout = 12;
                // A climb or a descent along a wall moves about 0.2 blocks a tick: allow for it.
                // Only profiles that climb get the extra time; others keep the 2.2.0 timeout.
                int rise = Math.abs(next.getY() - mob.getBlockY());
                if (model.climb > 0 && rise > 1) {
                    waypointTimeout += rise * 8;
                }
                int end = index;
                while (end + 1 < path.size() && end - index < 3
                        && path.get(end + 1).getY() == next.getY()) {
                    end++;
                }
                for (int i = end; i > index; i--) {
                    if (walkableSegment(path.get(i))) {
                        index = i;
                        next = path.get(i);
                        target = waypoint(next);
                        waypointTimeout += (int) Math.ceil(mob.position().distanceTo(target) * 6);
                        shortcut = true;
                        checked = true;
                        break;
                    }
                }
            }
            var previous = index > 0 ? path.get(index - 1) : origin;
            boolean clear = shortcut ? checked || walkableSegment(next)
                    : usable(next) && (previous == null || model.edge(previous, next));
            if (clear && model.doors) {
                clear = openDoors(level, previous, next);
            }
            if (clear && shortcut && level.getGameTime() >= nextLookahead) {
                nextLookahead = level.getGameTime() + 2;
                // Revalidate the cells immediately after a shortcut as well as its current segment.
                int ahead = Math.min(index + 4, path.size() - 1);
                for (int i = index + 1; i <= ahead; i++) {
                    var upcoming = path.get(i);
                    if (!upcoming.closerThan(mob.blockPosition(), 8)) {
                        break;
                    }
                    if (!usable(upcoming)) {
                        clear = false;
                        break;
                    }
                }
            }
            if (!clear) {
                totalInvalidated++;
                if (!doorRefused && repair(level)) {
                    return;
                }
                resetPlan();
                replans++;
                // Start replanning in the current slice when terrain invalidates an active route.
                nextPlan = level.getGameTime();
                state = State.PLANNING;
                return;
            }
            // A waypoint times out once its time is up and the mob has stopped closing in on it; a mob
            // still approaching (slower than the estimate: accelerating, turning, jostled) keeps going,
            // up to three times the estimate.
            double distance = mob.position().distanceTo(target);
            if (age == 0 || distance < closest - PROGRESS) {
                closest = distance;
                progressAge = age;
            }
            if (++age > waypointTimeout && (age - progressAge > STALL_TICKS || age > waypointTimeout * 3)) {
                totalTimeouts++;
                failure = Failure.STUCK;
                resetPlan();
                replans++;
                // A timed-out waypoint keeps the one-tick pause.
                nextPlan = level.getGameTime() + 1;
                state = State.PLANNING;
                return;
            }
            mob.getMoveControl().setWantedPosition(target.x, target.y, target.z, speed);
            steerTarget = target;
            steeredAt = level.getGameTime();
            if (headings != null) {
                headings.accept(this);
            }
        }

        /**
         * Whether {@link #steer} may still act at this or a later game time without a new heading
         * (since 2.2.0). Once false, it stays false until {@link #advance} validates a new waypoint.
         */
        public boolean steerable(long gameTime) {
            return steerTarget != null && gameTime - steeredAt <= STEER_TICKS;
        }

        /**
         * Keeps a moving mob heading for the waypoint that the last {@link #advance} validated, for ticks
         * in which the scheduler's budget deferred this driver (since 2.2.0). Vanilla move controls stop
         * after one tick without a new target, so a deferred mob would otherwise halt and restart. Reads
         * no terrain and changes no plan: waypoints, doors, arrival and obstacles are still checked only
         * in {@code advance}, and a target older than {@link #STEER_TICKS} ticks is not reused.
         *
         * @return whether the mob was steered
         */
        public boolean steer(long gameTime) {
            if (state != State.MOVING || steerTarget == null || gameTime == steeredAt
                    || gameTime - steeredAt > STEER_TICKS) {
                return false;
            }
            mob.getMoveControl().setWantedPosition(steerTarget.x, steerTarget.y, steerTarget.z, speed);
            totalSteered++;
            return true;
        }

        /**
         * Local repair: plan a short detour from the mob to the first still-usable waypoint beyond
         * the blocked one and keep the remainder of the route. Falls back to a full plan.
         */
        private boolean repair(ServerLevel level) {
            if (mode != RouteSearch.Mode.GROUND || plannedGoal == null || !goal.equals(requestedGoal)) {
                return false;
            }
            // Find the transition that is actually invalid, then rejoin a few nodes past it so the
            // detour can merge smoothly instead of hugging back to the blocked line.
            int last = path.size() - 1;
            int blocked = -1;
            for (int i = index; i <= Math.min(last, index + REPAIR_HORIZON); i++) {
                var previous = i > 0 ? path.get(i - 1) : origin;
                if (!usable(path.get(i)) || (previous != null && !model.edge(previous, path.get(i)))) {
                    blocked = i;
                    break;
                }
            }
            if (blocked < 0) {
                return false;
            }
            int rejoin = -1;
            for (int i = Math.min(last, blocked + REPAIR_MARGIN); i <= Math.min(last, blocked + REPAIR_HORIZON); i++) {
                if (usable(path.get(i))) {
                    rejoin = i;
                    break;
                }
            }
            if (rejoin < 0) {
                return false;
            }
            var rest = List.copyOf(path.subList(rejoin + 1, path.size()));
            var target = path.get(rejoin);
            var keepGoal = plannedGoal;
            resetPlan();
            repairs++;
            totalRepairs++;
            plannedGoal = keepGoal;
            model.caching(true);
            model.clear();
            origin = start();
            tail = rest;
            search = beginSearch(origin, target, REPAIR_LIMIT);
            state = State.PLANNING;
            return true;
        }

        /** Opens permitted closed wooden doors on the next transition; false when one stays closed. */
        private boolean openDoors(ServerLevel level, BlockPos from, BlockPos to) {
            if (from == null) {
                return true;
            }
            boolean[] ok = {true};
            model.doorsOn(from, to, door -> {
                if (!ok[0]) {
                    return;
                }
                if (!door.closerToCenterThan(mob.position(), 2.5)) {
                    return; // Still approaching; the door is opened when the mob is next to it.
                }
                if (!Environment.setWoodenDoor(level, mob, door, true, active.doorPermission())) {
                    ok[0] = false;
                }
            });
            doorRefused = !ok[0];
            if (doorRefused) {
                // Plan without doors for a while; the next advance rebuilds the terrain model.
                failure = Failure.DOOR;
                failures++;
                doorsRefusedUntil = level.getGameTime() + 200;
            }
            return ok[0];
        }

        /** Check the swept horizontal footprint, including the floor under every crossed column. */
        /**
         * Whether leaving the current waypoint now would cut a corner (since 2.2.0): the route turns
         * here and the body's sweep from where the mob stands to the following waypoint is not clear.
         * Leaving a turn early made mobs walk their side into the wall they were going around; the
         * mob then keeps heading for the turn's own cell until it is within {@link #TURN_REACH} or
         * the diagonal sweep is clear. Straight runs, other modes and the last waypoint are unchanged.
         */
        private boolean turnsHere(ServerLevel level) {
            if (mode != RouteSearch.Mode.GROUND || index + 1 >= path.size()) {
                return false;
            }
            var here = path.get(index);
            var after = path.get(index + 1);
            var before = index > 0 ? path.get(index - 1) : origin;
            if (before == null) {
                return false;
            }
            int ax = here.getX() - before.getX(), az = here.getZ() - before.getZ();
            int bx = after.getX() - here.getX(), bz = after.getZ() - here.getZ();
            if (ax == bx && az == bz) {
                return false;
            }
            return !walkableSegment(after);
        }

        private boolean walkableSegment(BlockPos end) {
            if (mob.blockPosition().getY() != end.getY() || !mob.onGround()
                    || Math.abs(end.getX() + 0.5 + model.offset - mob.getX()) > 5
                    || Math.abs(end.getZ() + 0.5 + model.offset - mob.getZ()) > 5) {
                return false;
            }
            double feet = model.floor(end);
            if (Double.isNaN(feet) || Math.abs(mob.getY() - feet) > 0.01) {
                return false;
            }
            double half = model.halfWidth;
            double ex = end.getX() + 0.5 + model.offset, ez = end.getZ() + 0.5 + model.offset;
            return model.bodyClear(Math.min(mob.getX(), ex) - half, feet + TerrainModel.EPSILON,
                    Math.min(mob.getZ(), ez) - half, Math.max(mob.getX(), ex) + half, feet + model.height,
                    Math.max(mob.getZ(), ez) + half, true) > 0
                    && model.segment(mob.getX(), mob.getZ(), end, feet);
        }

        /** Starts the terrain-changing search after the walking search failed; false when it does not apply. */
        private boolean beginWork(ServerLevel level, NavigationProfile body) {
            if (terrain == null || mode != RouteSearch.Mode.GROUND || tail != null || origin == null
                    || plannedGoal == null || level.getGameTime() < terrainOffUntil
                    || !TerrainAccess.limits().enabled() || !TerrainWork.Rules.supports(body)
                    || !EventHooks.canEntityGrief(level, mob)) {
                return false;
            }
            workRules = new TerrainWork.Rules(volume, terrain, mob, body);
            if (!terrain.breaks() && workRules.material == null) {
                workRules = null;
                return false;
            }
            searches++;
            workSearch = new TerrainWork.Search(workRules, origin, plannedGoal, penalty, TerrainWork.NODE_LIMIT);
            return true;
        }

        private State advanceWork(ServerLevel level, int work) {
            var result = workSearch.advance(Math.clamp(work, 1, 32) * 2);
            if (result == TerrainWork.Search.Status.SEARCHING) {
                return state;
            }
            expansions += workSearch.expanded;
            var found = workSearch.path();
            workSearch = null;
            model.clear();
            if (result == TerrainWork.Search.Status.FOUND && !found.isEmpty()) {
                consecutiveFailures = 0;
                failure = Failure.NONE;
                path = found;
                index = 0;
                age = 0;
                workRoute = true;
                pending = null;
                state = State.MOVING;
                advancePath(level);
                return state;
            }
            workRules = null;
            plannedGoal = null;
            path = List.of();
            return fail(result == TerrainWork.Search.Status.LIMIT ? Failure.SEARCH_LIMIT : Failure.UNREACHABLE);
        }

        /**
         * Follows a terrain-changing route: at each waypoint the move is checked again against the world,
         * its blocks are broken and placed one change at a time, and only then does the mob move.
         */
        private void followWork(ServerLevel level) {
            model.revalidating();
            long now = level.getGameTime();
            BlockPos next = path.get(index);
            Vec3 target = waypoint(next);
            if (pending != null && breaksLeft.isEmpty() && placeLeft == null && reachedWork(target)) {
                pending = null;
                index++;
                age = 0;
                if (index == path.size()) {
                    state = arrivalState();
                    halt();
                    workRoute = false;
                    return;
                }
                next = path.get(index);
                target = waypoint(next);
            }
            var from = index > 0 ? path.get(index - 1) : origin;
            if (pending == null) {
                pending = workRules.move(from, next);
                if (pending == null) {
                    totalInvalidated++;
                    resetPlan();
                    replans++;
                    nextPlan = now;
                    state = State.PLANNING;
                    return;
                }
                breaksLeft.clear();
                breaksLeft.addAll(pending.breaks());
                placeLeft = pending.place();
                age = 0;
                waypointTimeout = 40 + pending.changes() * (TerrainAccess.limits().agentCooldownTicks() + 20);
            }
            if (++age > waypointTimeout) {
                totalTimeouts++;
                failure = Failure.STUCK;
                resetPlan();
                replans++;
                nextPlan = now + 1;
                state = State.PLANNING;
                return;
            }
            if (!changeTerrain(level, from)) {
                return;
            }
            mob.getMoveControl().setWantedPosition(target.x, target.y, target.z, speed);
            steerTarget = target;
            steeredAt = now;
            if (headings != null) {
                headings.accept(this);
            }
        }

        private boolean reachedWork(Vec3 target) {
            return mob.position().distanceToSqr(target) < 0.40 && Math.abs(mob.getY() - target.y) < 0.5;
        }

        /** Makes at most one change; true once the move needs no more changes. */
        private boolean changeTerrain(ServerLevel level, BlockPos from) {
            long now = level.getGameTime();
            while (!breaksLeft.isEmpty()) {
                var pos = breaksLeft.getFirst();
                var current = level.getBlockState(pos);
                if (current.getFluidState().isEmpty() && current.getCollisionShape(level, pos).isEmpty()
                        && !TerrainWork.hazard(current)) {
                    breaksLeft.removeFirst();
                    stopBreaking();
                    continue;
                }
                steerTarget = null;
                if (!inReach(pos)) {
                    approach(from);
                    return false;
                }
                mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
                mob.getLookControl().setLookAt(Vec3.atCenterOf(pos));
                if (!pos.equals(breaking)) {
                    stopBreaking();
                    var refusal = TerrainWork.check(level, mob, terrain, pos, TerrainAccess.Change.BREAK);
                    if (refusal != TerrainAccess.Refusal.NONE) {
                        refuse(level, refusal);
                        return false;
                    }
                    int ticks = TerrainWork.breakTicks(current.getDestroySpeed(level, pos), terrain.speed);
                    if (!TerrainWork.reserve(level, pos, mob, ticks + 40)) {
                        return false; // Another mob is working on this block.
                    }
                    breaking = pos;
                    breakStart = now;
                    breakTicks = ticks;
                    waypointTimeout += ticks;
                }
                long done = now - breakStart;
                if (done < breakTicks) {
                    int stage = (int) (10 * done / breakTicks);
                    if (stage != lastStage) {
                        lastStage = stage;
                        level.destroyBlockProgress(mob.getId(), pos, stage);
                    }
                    if (done % 5 == 0) {
                        mob.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                    }
                    return false;
                }
                if (now < lastChange + TerrainAccess.limits().agentCooldownTicks() || !TerrainWork.spend(level)) {
                    return false;
                }
                var refusal = TerrainWork.breakBlock(level, mob, terrain, pos);
                stopBreaking();
                if (refusal != TerrainAccess.Refusal.NONE) {
                    refuse(level, refusal);
                    return false;
                }
                lastChange = now;
                terrainRefusal = TerrainAccess.Refusal.NONE;
                breaksLeft.removeFirst();
                model.clear();
                return false;
            }
            if (placeLeft == null) {
                return true;
            }
            steerTarget = null;
            var pos = placeLeft;
            if (!level.getBlockState(pos).canBeReplaced()) {
                // Something filled the cell; the move is checked again from the start.
                pending = null;
                return false;
            }
            if (pending.pillar()) {
                var center = Vec3.atBottomCenterOf(pos);
                double off = Math.abs(mob.getX() - center.x) + Math.abs(mob.getZ() - center.z);
                if (mob.getY() < pos.getY() + 1) {
                    mob.getMoveControl().setWantedPosition(center.x, mob.getY(), center.z, speed);
                    if (mob.onGround() && off < 0.4) {
                        mob.getJumpControl().jump();
                    }
                    return false;
                }
            } else if (!inReach(pos)) {
                approach(from);
                return false;
            }
            var material = terrain.supply.peek(mob);
            if (material == null) {
                refuse(level, TerrainAccess.Refusal.NO_MATERIAL);
                return false;
            }
            if (!level.isUnobstructed(material, pos, net.minecraft.world.phys.shapes.CollisionContext.empty())) {
                return false; // A mob or player stands there; wait.
            }
            if (now < lastChange + TerrainAccess.limits().agentCooldownTicks() || !TerrainWork.spend(level)) {
                return false;
            }
            var refusal = TerrainWork.placeBlock(level, mob, terrain, pos);
            if (refusal != TerrainAccess.Refusal.NONE) {
                refuse(level, refusal);
                return false;
            }
            lastChange = now;
            terrainRefusal = TerrainAccess.Refusal.NONE;
            placeLeft = null;
            model.clear();
            return true;
        }

        private boolean inReach(BlockPos pos) {
            return mob.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) <= 4.5 * 4.5;
        }

        private void approach(BlockPos from) {
            if (from != null) {
                var back = waypoint(from);
                mob.getMoveControl().setWantedPosition(back.x, back.y, back.z, speed);
            }
        }

        /** A refused change turns terrain changes off for a while and replans without them. */
        private void refuse(ServerLevel level, TerrainAccess.Refusal refusal) {
            terrainRefusal = refusal;
            TerrainWork.totalRefused++;
            terrainOffUntil = level.getGameTime() + TerrainWork.REFUSAL_TICKS;
            failures++;
            resetPlan();
            replans++;
            nextPlan = level.getGameTime();
            state = State.PLANNING;
        }

        private void stopBreaking() {
            if (breaking != null) {
                if (mob.level() instanceof ServerLevel level) {
                    level.destroyBlockProgress(mob.getId(), breaking, -1);
                    TerrainWork.release(level, breaking, mob);
                }
                breaking = null;
                lastStage = -1;
            }
        }

        private State arrivalState() {
            return plannedGoal != null && goal.equals(requestedGoal) ? State.ARRIVED : State.PLANNING;
        }

        public void stop() {
            goal = null;
            resetPlan();
            state = State.IDLE;
        }

        /**
         * True when the library keeps this mob afloat: a walking body that vanilla itself keeps afloat
         * (its navigation can float, which {@code FloatGoal} sets), in lava or deeper in water than it
         * can stand. Mobs that walk the bottom such as iron golems, swimmers, flyers and mobs whose
         * navigation cannot float are left to their own movement; a mod opts a mob out with
         * {@code mob.getNavigation().setCanFloat(false)} (since 2.2.0).
         */
        public static boolean keepsAfloat(Mob mob) {
            var navigation = mob.getNavigation();
            if (!navigation.canFloat() || navigation instanceof WaterBoundPathNavigation || mob.isNoGravity()) {
                return false;
            }
            return mob.isInLava() || mob.isInWater() && mob.getFluidHeight(FluidTags.WATER) > mob.getFluidJumpThreshold();
        }

        public State state() {
            return state;
        }

        private void resetPlan() {
            steerTarget = null;
            if (swimPath != null) {
                if (mob.getNavigation().getPath() == swimPath) {
                    mob.getNavigation().stop();
                    halt();
                }
                swimPath = null;
            } else if (!path.isEmpty() && (mode != RouteSearch.Mode.SWIM || !(mob.getNavigation() instanceof WaterBoundPathNavigation))) {
                halt();
            }
            cardinalRetry = false;
            index = 0;
            age = 0;
            shortcut = false;
            waypointTimeout = 12;
            path = List.of();
            plannedGoal = null;
            search = null;
            tail = null;
            origin = null;
            if (model != null) {
                model.clear();
            }
            workSearch = null;
            workRules = null;
            workRoute = false;
            pending = null;
            breaksLeft.clear();
            placeLeft = null;
            stopBreaking();
        }

        private void halt() {
            steerTarget = null;
            mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
        }

        private Vec3 waypoint(BlockPos pos) {
            var center = Vec3.atBottomCenterOf(pos);
            if (model == null) {
                return center;
            }
            double offset = model.offset;
            double feet = center.y;
            if (mode == RouteSearch.Mode.GROUND) {
                double floor = model.floor(pos);
                if (!Double.isNaN(floor)) {
                    feet = floor;
                }
            }
            // Bodies spanning an even number of columns travel between cell corners. At the goal they
            // finish on the requested cell's center when the body fits there.
            if (offset != 0 && pos.equals(plannedGoal) && model.fits(center.x, feet, center.z)) {
                return new Vec3(center.x, feet, center.z);
            }
            return new Vec3(center.x + offset, feet, center.z + offset);
        }
    }

    /**
     * Loaded chunks already looked up during the current server tick, shared by every driver on the
     * server thread. Route checks of neighbouring agents read the same few chunks many times per
     * tick; each vanilla lookup goes through the chunk source's own four-entry cache and map. Only
     * loaded chunks are kept, each entry belongs to one level so agents in several dimensions share
     * the table, and every entry is dropped when the server tick changes, when the mod sees a chunk
     * or level unload, and at the end of each server tick ({@link #releaseChunks()}), so no chunk
     * reference outlives the tick or the chunk. A kept chunk is answered only while it is still a
     * full chunk, so a chunk whose ticket is dropped during the tick reads as unloaded, as the
     * vanilla lookup does. Calls from any other thread bypass the table.
     */
    static final class TickChunks {
        private static final int SIZE = 512;
        private static final long[] keys = new long[SIZE];
        private static final LevelChunk[] chunks = new LevelChunk[SIZE];
        private static final ServerLevel[] levels = new ServerLevel[SIZE];
        private static int tick = Integer.MIN_VALUE;
        private static int stored;
        static long lookups, hits;

        static LevelChunk get(ServerLevel from, int x, int z) {
            var server = from.getServer();
            if (!server.isSameThread()) {
                return from.getChunkSource().getChunkNow(x, z);
            }
            int now = server.getTickCount();
            if (now != tick) {
                clear();
                tick = now;
            }
            lookups++;
            long key = ChunkPos.asLong(x, z);
            int slot = (int) (HashCommon.mix(key ^ System.identityHashCode(from)) & (SIZE - 1));
            for (int probe = 0; probe < 8; probe++) {
                int i = (slot + probe) & (SIZE - 1);
                var known = chunks[i];
                if (known == null) {
                    var loaded = from.getChunkSource().getChunkNow(x, z);
                    if (loaded != null && stored < SIZE / 2) {
                        keys[i] = key;
                        levels[i] = from;
                        chunks[i] = loaded;
                        stored++;
                    }
                    return loaded;
                }
                if (keys[i] == key && levels[i] == from) {
                    if (known.getFullStatus().isOrAfter(FullChunkStatus.FULL)) {
                        hits++;
                        return known;
                    }
                    // The chunk stopped being a full loaded chunk during this tick (its ticket was
                    // removed or it is unloading), so the vanilla lookup now answers null. Rare.
                    clear();
                    tick = now;
                    return from.getChunkSource().getChunkNow(x, z);
                }
            }
            return from.getChunkSource().getChunkNow(x, z);
        }

        static void clear() {
            if (stored > 0) {
                java.util.Arrays.fill(chunks, null);
                java.util.Arrays.fill(levels, null);
                stored = 0;
            }
            tick = Integer.MIN_VALUE;
        }

        static int held() {
            return stored;
        }

        /** A level with entries in the table, or null when it is empty. */
        static ServerLevel anyLevel() {
            if (stored == 0) {
                return null;
            }
            for (var level : levels) {
                if (level != null) {
                    return level;
                }
            }
            return null;
        }
    }

    /**
     * Drops the chunk references that drivers looked up during this tick (since 2.2.0). The mod calls
     * it at the end of every server tick and whenever a chunk or level unloads, whether or not the
     * runtime is in use; code that advances drivers outside the runtime may also call it after its
     * own batch. Server thread only; calls from other threads are ignored.
     */
    public static void releaseChunks() {
        var level = TickChunks.anyLevel();
        if (level == null || level.getServer().isSameThread()) {
            TickChunks.clear();
        }
    }

    /** Chunk lookups by drivers and how many were answered from this tick's table; only grow. */
    public static long[] chunkLookups() {
        return new long[]{TickChunks.lookups, TickChunks.hits};
    }

    /** Loaded-chunk view of a server level for the terrain model. Never loads or generates chunks. */
    static final class LevelVolume implements TerrainModel.Volume {
        final ServerLevel level;
        private LevelChunk chunk;
        private long chunkKey = Long.MIN_VALUE;

        LevelVolume(ServerLevel level) {
            this.level = level;
        }

        /** Forget the cached chunk so no chunk reference survives between ticks. */
        void reset() {
            chunk = null;
            chunkKey = Long.MIN_VALUE;
        }

        @Override public boolean available(int x, int z) {
            return level.getWorldBorder().isWithinBounds(x + 0.5, z + 0.5) && chunk(x >> 4, z >> 4) != null;
        }

        @Override public BlockState state(BlockPos.MutableBlockPos pos) {
            var loaded = chunk(pos.getX() >> 4, pos.getZ() >> 4);
            return loaded == null ? Blocks.BEDROCK.defaultBlockState() : loaded.getBlockState(pos);
        }

        private LevelChunk chunk(int x, int z) {
            long key = ChunkPos.asLong(x, z);
            if (key != chunkKey || chunk == null) {
                chunk = TickChunks.get(level, x, z);
                chunkKey = key;
            }
            return chunk;
        }

        @Override public BlockGetter getter() { return level; }
        @Override public int minY() { return level.getMinBuildHeight(); }
        @Override public int maxY() { return level.getMaxBuildHeight(); }
    }

    public static Vec3 steering(Vec3 current, Vec3 desired, double acceleration) {
        if (!Double.isFinite(acceleration) || acceleration < 0) {
            throw new IllegalArgumentException("Invalid acceleration");
        }
        Vec3 change = desired.subtract(current);
        return change.lengthSqr() <= acceleration * acceleration
                ? desired : current.add(change.normalize().scale(acceleration));
    }

    public static Vec3 orbit(Vec3 position, Vec3 center, double radius, boolean clockwise) {
        if (!Double.isFinite(radius) || radius <= 0) {
            throw new IllegalArgumentException("Radius must be positive");
        }
        Vec3 radial = new Vec3(position.x - center.x, 0, position.z - center.z);
        double distance = radial.length();
        Vec3 normal = distance < 1.0e-6 ? new Vec3(1, 0, 0) : radial.scale(1 / distance);
        Vec3 tangent = new Vec3(-normal.z, 0, normal.x).scale(clockwise ? 1 : -1);
        return tangent.subtract(normal.scale(Math.clamp((distance - radius) / radius, -1, 1))).normalize();
    }

    /** Physics and collision remain the mob's responsibility. */
    public static void dash(Mob mob, Vec3 direction, double impulse) {
        if (!Double.isFinite(impulse) || impulse < 0 || impulse > 4
                || !Double.isFinite(direction.lengthSqr())) {
            throw new IllegalArgumentException("Invalid dash");
        }
        mob.setDeltaMovement(mob.getDeltaMovement().add(direction.normalize().scale(impulse)));
        mob.hasImpulse = true;
    }
}
