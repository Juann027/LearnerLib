package dev.chunkobservatory.api;

import java.util.List;
import java.util.Objects;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.Vec3;

/** Movement helpers for opt-in agents. Call from the owning server thread. */
public final class Movement {
    private Movement() {}

    public enum State { IDLE, PLANNING, MOVING, ARRIVED, BLOCKED }

    /** Longest gap, in ticks, over which {@link Driver#steer} reuses a validated waypoint target. */
    public static final int STEER_TICKS = 4;

    /**
     * Cumulative navigation counters of every {@link Driver} on the server thread, for diagnostics and
     * benchmarks. Values only grow; subtract two snapshots to measure an interval.
     *
     * @param searches route searches started, including the cardinal retry after a node limit
     * @param slices calls that advanced a search
     * @param polled frontier entries removed by those searches
     * @param samples terrain samples requested by searches
     * @param sampleHits samples answered from the per-search cache
     * @param found searches that produced a route
     * @param failed searches that ended unreachable or at the node limit
     * @param steered ticks in which a deferred driver kept its validated heading
     */
    public record Counters(long searches, long slices, long polled, long samples, long sampleHits, long found,
                           long failed, long steered) {}

    private static long searches, slices, polled, sampleCalls, sampleHits, found, failed, steered;

    /** Reads the counters. Call from the server thread that runs the drivers. */
    public static Counters counters() {
        return new Counters(searches, slices, polled, sampleCalls, sampleHits, found, failed, steered);
    }

    /** Revalidates each waypoint before use. Specialized mobs should supply their own MoveControl. */
    public static final class Driver {
        private final Mob mob;
        private static final byte STAIR_ALONG_X = 3;
        private static final byte STAIR_ALONG_Z = 4;
        private final Long2ByteOpenHashMap samples = new Long2ByteOpenHashMap();
        private final Long2ByteOpenHashMap sampledColumns = new Long2ByteOpenHashMap();
        private int bodyRadius = -1;
        private int bodyHeight;
        private BlockPos goal;
        private BlockPos plannedGoal;
        private RouteSearch.Mode mode;
        private RouteSearch search;
        private boolean cardinalRetry;
        private Path swimPath;
        private List<BlockPos> path = List.of();
        private int index;
        private int age;
        private boolean shortcut;
        private int waypointTimeout = 12;
        private long nextPlan;
        private long nextLookahead;
        // Last waypoint target validated by follow() and the tick it was validated, for steer().
        private Vec3 steerTarget;
        private long steeredAt;
        private double speed;
        private State state = State.IDLE;

        public Driver(Mob mob) {
            this.mob = Objects.requireNonNull(mob);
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
                state = State.PLANNING;
            }
            this.goal = goal.immutable();
            return state;
        }

        /** During active routes the runtime schedules this separately from decision cadence. Each work unit is at most one search pop. */
        public State advance(ServerLevel level, int work) {
            if (goal == null || state == State.ARRIVED) {
                return state;
            }
            if (mob.level() != level) {
                throw new IllegalArgumentException("Movement must advance in the mob's level");
            }
            float width = mob.getBbWidth();
            int radius = width <= 0.98F ? 0 : width <= 2.98F ? 1 : 2;
            int height = Math.max(1, (int) Math.ceil(mob.getBbHeight()));
            if (radius != bodyRadius || height != bodyHeight) {
                resetPlan();
                bodyRadius = radius;
                bodyHeight = height;
            }
            if (bodyRadius > 1 || bodyHeight > 4) {
                state = State.BLOCKED;
                return state;
            }
            long now = level.getGameTime();
            if (plannedGoal != null && !goal.closerThan(plannedGoal, 4) && now >= nextPlan) {
                resetPlan();
            }
            if (index < path.size()) {
                advancePath(level);
                if (index < path.size() || state != State.PLANNING) {
                    return state;
                }
            }
            if (search == null) {
                if (now < nextPlan) {
                    return state;
                }
                nextPlan = now + 20;
                if (!goal.closerThan(mob.blockPosition(), 56) || cell(level, goal) <= 0) {
                    state = State.BLOCKED;
                    return state;
                }
                plannedGoal = goal;
                search = beginSearch(level);
                state = State.PLANNING;
            }
            int slice = Math.clamp(work, 1, 32);
            long before = search.polled;
            var result = search.advance(slice);
            slices++;
            polled += search.polled - before;
            if (result == RouteSearch.Status.LIMIT && mode == RouteSearch.Mode.GROUND && !cardinalRetry) {
                failed++;
                cardinalRetry = true;
                clearSamples();
                search = beginSearch(level);
                return state;
            }
            if (result != RouteSearch.Status.SEARCHING) {
                cardinalRetry = false;
                path = search.path();
                search = null;
                clearSamples();
                if (result == RouteSearch.Status.FOUND) {
                    found++;
                    if (path.isEmpty() && mob.position().distanceToSqr(waypoint(level, plannedGoal)) >= 0.40) {
                        path = List.of(plannedGoal);
                    }
                    state = path.isEmpty() ? arrivalState() : State.MOVING;
                    if (!path.isEmpty()) {
                        advancePath(level);
                    }
                } else {
                    failed++;
                    state = State.BLOCKED;
                }
            }
            return state;
        }

        private RouteSearch beginSearch(ServerLevel level) {
            searches++;
            var start = mob.blockPosition();
            if (mode == RouteSearch.Mode.GROUND && bodyRadius == 0) {
                // RouteSearch does not query terrain at the starting node.
                sample(level, start);
            }
            return new RouteSearch(mode, start, plannedGoal, pos -> sample(level, pos),
                    (from, to) -> edgeClear(level, from, to, true), 384, true, !cardinalRetry);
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
                var nodes = new java.util.ArrayList<Node>(path.size());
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
            if (mob.position().distanceToSqr(waypoint(level, plannedGoal)) < 0.40) {
                State arrived = arrivalState();
                resetPlan();
                state = arrived;
                return;
            }
            if (navigation.getPath() != swimPath || navigation.isDone()
                    || cell(level, swimPath.getNextNodePos()) == 0) {
                resetPlan();
                state = State.BLOCKED;
                return;
            }
            navigation.setSpeedModifier(speed);
            state = State.MOVING;
        }

        private void follow(ServerLevel level) {
            BlockPos next = path.get(index);
            Vec3 target = waypoint(level, next);
            if (mob.position().distanceToSqr(target) < 0.40) {
                index++;
                age = 0;
                if (index == path.size()) {
                    state = arrivalState();
                    halt();
                    return;
                }
                next = path.get(index);
                target = waypoint(level, next);
            }
            if (age == 0 && mode == RouteSearch.Mode.GROUND) {
                shortcut = false;
                waypointTimeout = 12;
                int end = index;
                while (end + 1 < path.size() && end - index < 3
                        && path.get(end + 1).getY() == next.getY()) {
                    end++;
                }
                for (int i = end; i > index; i--) {
                    if (walkableSegment(level, path.get(i))) {
                        index = i;
                        next = path.get(i);
                        target = waypoint(level, next);
                        waypointTimeout += (int) Math.ceil(mob.position().distanceTo(target) * 6);
                        shortcut = true;
                        break;
                    }
                }
            }
            boolean clear = shortcut ? walkableSegment(level, next)
                    : cell(level, next) > 0 && edgeClear(level, mob.blockPosition(), next, false);
            if (clear && shortcut && level.getGameTime() >= nextLookahead) {
                nextLookahead = level.getGameTime() + 2;
                // Revalidate the cells immediately after a shortcut as well as its current segment.
                int ahead = Math.min(index + 4, path.size() - 1);
                for (int i = index + 1; i <= ahead; i++) {
                    var upcoming = path.get(i);
                    if (!upcoming.closerThan(mob.blockPosition(), 8)) {
                        break;
                    }
                    if (cell(level, upcoming) == 0) {
                        clear = false;
                        break;
                    }
                }
            }
            if (!clear || ++age > waypointTimeout) {
                resetPlan();
                // Start replanning in the current slice when terrain invalidates an active route.
                // A timed-out waypoint keeps the one-tick pause.
                nextPlan = level.getGameTime() + (clear ? 1 : 0);
                state = State.PLANNING;
                return;
            }
            mob.getMoveControl().setWantedPosition(target.x, target.y, target.z, speed);
            steerTarget = target;
            steeredAt = level.getGameTime();
        }

        /**
         * Keeps a moving mob heading for the waypoint that the last {@link #advance} validated, for ticks
         * in which the scheduler's budget deferred this driver. Vanilla move controls stop after one tick
         * without a new target, so a deferred mob would otherwise halt and restart. Reads no terrain and
         * changes no plan: waypoints, arrival and obstacles are still checked only in {@code advance},
         * and a target older than {@link #STEER_TICKS} ticks is not reused.
         *
         * @return whether the mob was steered
         */
        public boolean steer(long gameTime) {
            if (state != State.MOVING || steerTarget == null || gameTime == steeredAt
                    || gameTime - steeredAt > STEER_TICKS) {
                return false;
            }
            mob.getMoveControl().setWantedPosition(steerTarget.x, steerTarget.y, steerTarget.z, speed);
            steered++;
            return true;
        }

        /** Check the swept horizontal footprint, including the floor under every crossed column. */
        private boolean walkableSegment(ServerLevel level, BlockPos end) {
            if (mob.blockPosition().getY() != end.getY() || !mob.onGround()
                    || end.getY() <= level.getMinBuildHeight() || end.getY() + bodyHeight > level.getMaxBuildHeight()) {
                return false;
            }
            double x = mob.getX(), z = mob.getZ();
            double dx = end.getX() + 0.5 - x, dz = end.getZ() + 0.5 - z;
            if (Math.abs(dx) > 5 || Math.abs(dz) > 5) {
                return false;
            }
            double radius = mob.getBbWidth() / 2.0;
            int minX = (int) Math.floor(Math.min(x, x + dx) - radius);
            int maxX = (int) Math.floor(Math.max(x, x + dx) + radius);
            int minZ = (int) Math.floor(Math.min(z, z + dz) - radius);
            int maxZ = (int) Math.floor(Math.max(z, z + dz) + radius);
            for (int cx = minX; cx <= maxX; cx++) {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    // The bounding box already tests the X and Z axes. The normal to
                    // the segment is the remaining separating axis for the swept box.
                    double cross = Math.abs(dx * (cz + 0.5 - z) - dz * (cx + 0.5 - x));
                    if (cross > (radius + 0.5) * (Math.abs(dx) + Math.abs(dz))) {
                        continue;
                    }
                    var column = new BlockPos(cx, end.getY(), cz);
                    if (!level.getWorldBorder().isWithinBounds(column)
                            || level.getChunkSource().getChunkNow(cx >> 4, cz >> 4) == null
                            || !passableColumn(level, column, true, false)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private State arrivalState() {
            return goal.equals(plannedGoal) ? State.ARRIVED : State.PLANNING;
        }

        public void stop() {
            goal = null;
            resetPlan();
            state = State.IDLE;
        }

        public State state() {
            return state;
        }

        private void resetPlan() {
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
            steerTarget = null;
            clearSamples();
        }

        private void halt() {
            steerTarget = null;
            mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
        }

        private boolean edgeClear(ServerLevel level, BlockPos from, BlockPos to, boolean planning) {
            if (mode == RouteSearch.Mode.GROUND && bodyRadius == 0
                    && (!alongStair(level, from, to, planning) || !alongStair(level, to, from, planning))) {
                return false;
            }
            if (!planning && mode == RouteSearch.Mode.GROUND && from.getX() != to.getX() && from.getZ() != to.getZ()) {
                var sideX = new BlockPos(to.getX(), from.getY(), from.getZ());
                var sideZ = new BlockPos(from.getX(), from.getY(), to.getZ());
                if (from.getY() != to.getY()) {
                    return false;
                }
                return cell(level, sideX) > 0 && cell(level, sideZ) > 0;
            }
            if (mode != RouteSearch.Mode.GROUND || from.getY() == to.getY()) {
                return true;
            }
            if (from.getY() < to.getY()) {
                return columnClearance(level, from.atY(to.getY()));
            }
            return columnClearance(level, to.atY(from.getY()));
        }

        private boolean alongStair(ServerLevel level, BlockPos node, BlockPos neighbor, boolean planning) {
            byte support = planning ? samples.get(node.asLong()) : supportType(level, node);
            return switch (support) {
                case STAIR_ALONG_X -> node.getZ() == neighbor.getZ();
                case STAIR_ALONG_Z -> node.getX() == neighbor.getX();
                default -> true;
            };
        }

        private byte supportType(ServerLevel level, BlockPos node) {
            var floor = node.below();
            if (level.hasChunkAt(floor)) {
                var support = level.getBlockState(floor);
                if (isStraightStair(support)) {
                    return support.getValue(StairBlock.FACING).getAxis() == Direction.Axis.X
                            ? STAIR_ALONG_X : STAIR_ALONG_Z;
                }
            }
            return 2;
        }

        private int sample(ServerLevel level, BlockPos pos) {
            long packed = pos.asLong();
            byte cached = samples.get(packed);
            sampleCalls++;
            if (cached != 0) {
                sampleHits++;
                return cached == 1 ? 0 : 1;
            }
            boolean ground = mode == RouteSearch.Mode.GROUND;
            if (!volumeClear(level, pos, ground, bodyRadius > 0)) {
                samples.put(packed, (byte) 1);
                return 0;
            }
            samples.put(packed, ground && bodyRadius == 0 ? supportType(level, pos) : (byte) 2);
            return 1;
        }

        private boolean columnClearance(ServerLevel level, BlockPos pos) {
            return volumeClear(level, pos, false, false);
        }

        private int cell(ServerLevel level, BlockPos pos) {
            return volumeClear(level, pos, mode == RouteSearch.Mode.GROUND, false) ? 1 : 0;
        }

        private boolean volumeClear(ServerLevel level, BlockPos pos, boolean needsFloor, boolean cacheColumns) {
            if (pos.getY() < level.getMinBuildHeight() + (needsFloor ? 1 : 0)
                    || pos.getY() + bodyHeight > level.getMaxBuildHeight()) {
                return false;
            }
            for (int dz = -bodyRadius; dz <= bodyRadius; dz++) {
                for (int dx = -bodyRadius; dx <= bodyRadius; dx++) {
                    var column = pos.offset(dx, 0, dz);
                    if (!columnPasses(level, column, needsFloor, cacheColumns)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private boolean columnPasses(ServerLevel level, BlockPos column, boolean needsFloor, boolean cache) {
            long key = column.asLong();
            if (cache) {
                byte known = sampledColumns.get(key);
                if (known != 0) {
                    return known == 2;
                }
            }
            boolean passable = level.getWorldBorder().isWithinBounds(column)
                    && level.getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4) != null
                    && passableColumn(level, column, needsFloor, true);
            if (cache) {
                sampledColumns.put(key, (byte) (passable ? 2 : 1));
            }
            return passable;
        }

        private void clearSamples() {
            samples.clear();
            sampledColumns.clear();
        }

        private static boolean hasLowerSlab(BlockState block) {
            return block.getBlock() instanceof SlabBlock && block.getValue(SlabBlock.TYPE) == SlabType.BOTTOM
                    && block.getFluidState().isEmpty();
        }

        private static boolean isStraightStair(BlockState block) {
            return block.getBlock() instanceof StairBlock && block.getValue(StairBlock.HALF) == Half.BOTTOM
                    && block.getValue(StairBlock.SHAPE) == StairsShape.STRAIGHT && block.getFluidState().isEmpty();
        }

        private Vec3 waypoint(ServerLevel level, BlockPos pos) {
            var center = Vec3.atBottomCenterOf(pos);
            if (mode == RouteSearch.Mode.GROUND && bodyRadius == 0 && level.hasChunkAt(pos)
                    && hasLowerSlab(level.getBlockState(pos))) {
                return center.add(0, 0.5, 0);
            }
            return center;
        }

        private boolean passableColumn(ServerLevel level, BlockPos pos, boolean needsFloor, boolean allowPartialFloor) {
            var base = level.getBlockState(pos);
            boolean slabFloor = allowPartialFloor && needsFloor && bodyRadius == 0 && hasLowerSlab(base);
            int top = slabFloor ? (int) Math.ceil(mob.getBbHeight() + 0.5) : bodyHeight;
            if (pos.getY() + top > level.getMaxBuildHeight()) {
                return false;
            }
            for (int dy = slabFloor ? 1 : 0; dy < top; dy++) {
                var check = pos.above(dy);
                var block = dy == 0 ? base : level.getBlockState(check);
                var fluid = block.getFluidState();
                if (!block.getCollisionShape(level, check).isEmpty() || block.is(Blocks.POWDER_SNOW)
                        || block.is(Blocks.FIRE) || block.is(Blocks.SOUL_FIRE)
                        || (mode == RouteSearch.Mode.SWIM ? !fluid.is(FluidTags.WATER) : !fluid.isEmpty())) {
                    return false;
                }
            }
            if (!needsFloor || slabFloor) {
                return true;
            }
            var floor = pos.below();
            var support = level.getBlockState(floor);
            if (allowPartialFloor && bodyRadius == 0 && isStraightStair(support)) {
                return true;
            }
            return support.isFaceSturdy(level, floor, Direction.UP) && !support.is(Blocks.MAGMA_BLOCK)
                    && !support.is(Blocks.CAMPFIRE) && !support.is(Blocks.SOUL_CAMPFIRE);
        }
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
