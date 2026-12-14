package dev.chunkobservatory.api;

import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Collision-geometry terrain evaluation for the movement driver. A node is a block cell; a ground
 * node stores the height of the collision surface the body rests on inside that cell. Every query
 * reads only loaded terrain through {@link Volume}; unknown terrain is never treated as safe.
 * Instances are confined to the owning server thread (or a test thread) and are not shared.
 */
final class TerrainModel {
    static final double EPSILON = 1.0e-4;
    /** Vanilla walk nodes accept rises up to 1.125 blocks when a jump is available. */
    static final double VANILLA_JUMP = 1.125;
    private static final int UNKNOWN = 0;
    private static final int BLOCKED = 1;

    /** Loaded-only block access. {@link #available} must be checked before {@link #state}. */
    interface Volume {
        boolean available(int x, int z);
        BlockState state(BlockPos.MutableBlockPos pos);
        BlockGetter getter();
        int minY();
        int maxY();
    }

    final Volume volume;
    final RouteSearch.Mode mode;
    final double halfWidth;
    /** 0.5 when the body spans an even number of columns: nodes then center on a cell corner. */
    final double offset;
    final double height;
    final double step;
    final double jump;
    final int maxDrop;
    /** Highest climb in blocks, 0 when the profile cannot climb (since 2.3.0-dev). */
    final int climb;
    /** Deepest descent accepted along a grippable face, at least {@link #maxDrop}. */
    final int descent;
    private final Predicate<BlockState> grip;
    final boolean doors;
    final Predicate<BlockPos> doorPermission;
    final Mob mob;
    private final CollisionContext context;
    private final Long2IntOpenHashMap nodes = new Long2IntOpenHashMap();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final Box box = new Box();
    private boolean caching = true;
    // Per-revalidation memo (since 2.2.0): while the node cache is off, a route step evaluates the
    // same few cells several times (waypoint floor, usability, edge, segment). A small memo,
    // reset at every revalidation, removes the repeats without keeping world data across ticks.
    // 64 direct-mapped slots, each stamped with the revalidation it belongs to, so starting a new
    // revalidation forgets everything by bumping the stamp. A slot clash only costs a re-evaluation.
    private static final int MEMO = 64;
    private final long[] memoKeys = new long[MEMO];
    private final int[] memoValues = new int[MEMO];
    private final int[] memoStamps = new int[MEMO];
    private int memoStamp;
    private boolean memoActive;
    private int lastCost;
    /** The last two node-cache answers; {@link Long#MIN_VALUE} is no packed block position in range. */
    private long recentKey = Long.MIN_VALUE, olderKey = Long.MIN_VALUE;
    private int recentValue, olderValue;
    long queries;
    // Server-thread diagnostics read by the benchmark harness: node lookups while planning and while
    // revalidating a route, and how many of each had to evaluate the terrain. Only grow.
    static long planLookups, planEvaluations, revalidationLookups, revalidationEvaluations;

    TerrainModel(Volume volume, RouteSearch.Mode mode, NavigationProfile profile, Mob mob) {
        this.volume = volume;
        this.mode = mode;
        this.halfWidth = profile.width() / 2.0;
        this.offset = ((int) Math.ceil(profile.width() - EPSILON)) % 2 == 0 ? 0.5 : 0;
        this.height = profile.height();
        this.step = profile.stepHeight();
        this.jump = profile.canJump() ? Math.max(profile.stepHeight(), profile.jumpHeight()) : profile.stepHeight();
        this.maxDrop = profile.safeDrop();
        var climbing = mode == RouteSearch.Mode.GROUND ? profile.climbing() : null;
        this.climb = climbing == null ? 0 : climbing.height();
        this.descent = climbing == null ? maxDrop : profile.descentLimit();
        this.grip = climbing == null ? null : climbing.grip();
        this.doorPermission = profile.doorPermission();
        this.doors = doorPermission != null && mode == RouteSearch.Mode.GROUND;
        this.mob = mob;
        this.context = mob == null ? CollisionContext.empty() : CollisionContext.of(mob);
    }

    void caching(boolean enabled) {
        caching = enabled;
        memoActive = false;
        forgetRecent();
    }

    /** Disables the node cache and starts an empty memo that lives until the next call to this or {@link #caching}. */
    void revalidating() {
        caching = false;
        memoActive = true;
        if (++memoStamp == 0) {
            java.util.Arrays.fill(memoStamps, 0);
            memoStamp = 1;
        }
    }

    /** Ends the revalidation memo; the node-cache setting is unchanged. */
    void endRevalidation() {
        memoActive = false;
    }

    private int lookup(long key, int x, int y, int z) {
        if (caching) {
            planLookups++;
            // A route search asks for the same two nodes back to back (the candidate's cost, then
            // the edge's floors at both ends), so the last two answers are kept in front of the map.
            if (key == recentKey) {
                return recentValue;
            }
            if (key == olderKey) {
                return olderValue;
            }
            int known = nodes.get(key);
            if (known == UNKNOWN) {
                planEvaluations++;
                known = evaluate(x, y, z);
                nodes.put(key, known);
            }
            olderKey = recentKey;
            olderValue = recentValue;
            recentKey = key;
            recentValue = known;
            return known;
        }
        revalidationLookups++;
        if (!memoActive) {
            revalidationEvaluations++;
            return evaluate(x, y, z);
        }
        int slot = (int) it.unimi.dsi.fastutil.HashCommon.mix(key) & (MEMO - 1);
        if (memoStamps[slot] == memoStamp && memoKeys[slot] == key) {
            return memoValues[slot];
        }
        revalidationEvaluations++;
        int result = evaluate(x, y, z);
        memoKeys[slot] = key;
        memoValues[slot] = result;
        memoStamps[slot] = memoStamp;
        return result;
    }

    void clear() {
        // A typical search leaves about 65 nodes, but a search that runs into its expansion limit
        // can leave thousands, and clear() alone keeps that table for the agent's whole life.
        // Shrinking after such a search bounds what each idle agent holds (since 2.2.0).
        if (nodes.size() > NODES_KEPT) {
            nodes.clear();
            nodes.trim(NODES_KEPT / 4);
        } else {
            nodes.clear();
        }
        forgetRecent();
    }

    private static final int NODES_KEPT = 1024;

    private void forgetRecent() {
        recentKey = Long.MIN_VALUE;
        olderKey = Long.MIN_VALUE;
    }

    int cachedNodes() {
        return nodes.size();
    }

    /**
     * Traversal cost of a node (0 = not usable). For ground nodes the body must rest on a collision
     * surface inside the cell; flying and swimming nodes require the body volume to be open.
     */
    int cost(int x, int y, int z) {
        int result = lookup(BlockPos.asLong(x, y, z), x, y, z);
        return result == BLOCKED ? 0 : (result - 2) & 0xFF;
    }

    /** Absolute height of the feet at a usable node, or NaN. Ground nodes include partial floors. */
    double floor(int x, int y, int z) {
        int known = lookup(BlockPos.asLong(x, y, z), x, y, z);
        if (known == BLOCKED) {
            return Double.NaN;
        }
        return y + ((known - 2) >>> 8) / 4096.0;
    }

    double floor(BlockPos pos) {
        return floor(pos.getX(), pos.getY(), pos.getZ());
    }

    private int evaluate(int x, int y, int z) {
        queries++;
        if (y < volume.minY() + (mode == RouteSearch.Mode.GROUND ? 1 : 0) || y + height > volume.maxY()) {
            return BLOCKED;
        }
        double cx = x + 0.5 + offset;
        double cz = z + 0.5 + offset;
        double feet = y;
        int cost = 1;
        if (mode == RouteSearch.Mode.GROUND) {
            feet = support(cx, y, cz);
            if (Double.isNaN(feet) || feet >= y + 1 - EPSILON) {
                return BLOCKED;
            }
            cost = lastCost;
        }
        int hazard = bodyClear(cx - halfWidth, feet + EPSILON, cz - halfWidth, cx + halfWidth, feet + height,
                cz + halfWidth, true);
        if (hazard <= 0) {
            return BLOCKED;
        }
        cost = Math.min(255, cost + hazard - 1);
        int fraction = (int) Math.round((feet - y) * 4096.0);
        return 2 + ((Math.clamp(fraction, 0, 4095) << 8) | Math.clamp(cost, 1, 255));
    }

    /**
     * Highest collision surface under the footprint within the cell's vertical range, or NaN when
     * the footprint has no support, touches unloaded terrain or rests on a forbidden floor.
     */
    private double support(double cx, int y, double cz) {
        int minX = floorInt(cx - halfWidth + EPSILON);
        int maxX = floorInt(cx + halfWidth - EPSILON);
        int minZ = floorInt(cz - halfWidth + EPSILON);
        int maxZ = floorInt(cz + halfWidth - EPSILON);
        double best = Double.NaN;
        int cost = 1;
        boolean centerSupported = false;
        int centerMinX = floorInt(cx - 0.25), centerMaxX = floorInt(cx + 0.25 - EPSILON);
        int centerMinZ = floorInt(cz - 0.25), centerMaxZ = floorInt(cz + 0.25 - EPSILON);
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                if (!volume.available(bx, bz)) {
                    return Double.NaN;
                }
                double x0 = Math.max(cx - halfWidth, bx) - bx;
                double x1 = Math.min(cx + halfWidth, bx + 1) - bx;
                double z0 = Math.max(cz - halfWidth, bz) - bz;
                double z1 = Math.min(cz + halfWidth, bz + 1) - bz;
                double column = Double.NaN;
                var below = state(bx, y - 1, bz);
                double belowTop = top(below, x0, x1, z0, z1);
                if (belowTop >= 1 - EPSILON) {
                    column = y - 1 + belowTop;
                    int floorCost = floorCost(below);
                    if (floorCost <= 0) {
                        return Double.NaN;
                    }
                    cost = Math.max(cost, floorCost);
                }
                var here = state(bx, y, bz);
                double hereTop = top(here, x0, x1, z0, z1);
                if (!Double.isNaN(hereTop) && (Double.isNaN(column) || y + hereTop > column)) {
                    column = y + hereTop;
                    int floorCost = floorCost(here);
                    if (floorCost <= 0) {
                        return Double.NaN;
                    }
                    cost = Math.max(cost, floorCost);
                }
                if (!Double.isNaN(column)) {
                    best = Double.isNaN(best) ? column : Math.max(best, column);
                    if (bx >= centerMinX && bx <= centerMaxX && bz >= centerMinZ && bz <= centerMaxZ) {
                        centerSupported = true;
                    }
                }
            }
        }
        // Wide bodies may overhang, but the column under the center must carry them.
        if (!centerSupported) {
            return Double.NaN;
        }
        lastCost = cost;
        return best;
    }

    /**
     * Checks that a box intersects no collision geometry and no forbidden content. Returns 0 when
     * blocked, otherwise a cost of at least 1 for hazards that the profile tolerates.
     */
    int bodyClear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, boolean hazards) {
        if (minY < volume.minY() || maxY > volume.maxY()) {
            return 0;
        }
        int x0 = floorInt(minX + EPSILON), x1 = floorInt(maxX - EPSILON);
        int y0 = floorInt(minY), y1 = floorInt(maxY - EPSILON);
        int z0 = floorInt(minZ + EPSILON), z1 = floorInt(maxZ - EPSILON);
        int cost = 1;
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (!volume.available(bx, bz)) {
                    return 0;
                }
                for (int by = y0; by <= y1; by++) {
                    var state = state(bx, by, bz);
                    var fluid = state.getFluidState();
                    if (mode == RouteSearch.Mode.SWIM ? !water(fluid) : !fluid.isEmpty()) {
                        return 0;
                    }
                    if (state.isAir()) {
                        continue;
                    }
                    if (!(doors && openable(state))
                            && intersects(state, bx, by, bz, minX, minY, minZ, maxX, maxY, maxZ)) {
                        return 0;
                    }
                    if (hazards) {
                        cursor.set(bx, by, bz);
                        int hazard = bodyCost(state);
                        if (hazard <= 0) {
                            return 0;
                        }
                        cost = Math.max(cost, hazard);
                    }
                }
            }
        }
        return cost;
    }

    /**
     * Whether a body can move from one node to an adjacent node: the vertical change must be within
     * the profile and the box swept at the higher surface must be free.
     */
    boolean edge(BlockPos from, BlockPos to) {
        double a = floor(from);
        double b = floor(to);
        if (Double.isNaN(a) || Double.isNaN(b)) {
            return false;
        }
        if (mode != RouteSearch.Mode.GROUND) {
            return sweep(from, to, Math.max(a, b)) && verticalClear(from, a, b) && verticalClear(to, b, a);
        }
        double rise = b - a;
        if (rise > jump + EPSILON) {
            // A climber goes up the face of the higher column, which must be grippable all the way up.
            if (rise > climb + EPSILON || !face(to, a, b)) {
                return false;
            }
        } else if (-rise > maxDrop + EPSILON) {
            // Deeper than a safe fall only along a grippable face, for profiles that allow it.
            if (-rise > descent + EPSILON || !face(from, b, a)) {
                return false;
            }
        }
        double top = Math.max(a, b);
        if (!sweep(from, to, top)) {
            return false;
        }
        // The source column needs headroom to climb; the target column needs a clear fall.
        return verticalClear(from, a, top) && verticalClear(to, b, top);
    }

    /**
     * Whether every block layer between {@code low} and {@code high} has a grippable block with a
     * collision shape under the body's footprint at {@code wall}, so a climber keeps contact all the way.
     */
    private boolean face(BlockPos wall, double low, double high) {
        if (grip == null) {
            return false;
        }
        double cx = wall.getX() + 0.5 + offset;
        double cz = wall.getZ() + 0.5 + offset;
        int x0 = floorInt(cx - halfWidth + EPSILON), x1 = floorInt(cx + halfWidth - EPSILON);
        int z0 = floorInt(cz - halfWidth + EPSILON), z1 = floorInt(cz + halfWidth - EPSILON);
        int y1 = floorInt(high - EPSILON);
        for (int by = floorInt(low + EPSILON); by <= y1; by++) {
            boolean held = false;
            for (int bx = x0; bx <= x1 && !held; bx++) {
                for (int bz = z0; bz <= z1 && !held; bz++) {
                    if (!volume.available(bx, bz)) {
                        return false;
                    }
                    var state = state(bx, by, bz);
                    held = !state.isAir() && grip.test(state) && !shape(state, bx, by, bz).isEmpty();
                }
            }
            if (!held) {
                return false;
            }
        }
        return true;
    }

    private boolean verticalClear(BlockPos node, double floor, double top) {
        if (top - floor < EPSILON) {
            return true;
        }
        double cx = node.getX() + 0.5 + offset;
        double cz = node.getZ() + 0.5 + offset;
        return bodyClear(cx - halfWidth, floor + EPSILON, cz - halfWidth, cx + halfWidth, top + height,
                cz + halfWidth, true) > 0;
    }

    private boolean sweep(BlockPos from, BlockPos to, double feet) {
        double minX = Math.min(from.getX(), to.getX()) + 0.5 + offset - halfWidth;
        double maxX = Math.max(from.getX(), to.getX()) + 0.5 + offset + halfWidth;
        double minZ = Math.min(from.getZ(), to.getZ()) + 0.5 + offset - halfWidth;
        double maxZ = Math.max(from.getZ(), to.getZ()) + 0.5 + offset + halfWidth;
        return bodyClear(minX, feet + EPSILON, minZ, maxX, feet + height, maxZ, true) > 0;
    }

    /** Whether the body fits at an exact feet position (used for the final approach). */
    boolean fits(double cx, double feet, double cz) {
        return bodyClear(cx - halfWidth, feet + EPSILON, cz - halfWidth, cx + halfWidth, feet + height,
                cz + halfWidth, true) > 0;
    }

    /** Swept straight segment of the current body to a same-surface target, with support underneath. */
    boolean segment(double x, double z, BlockPos end, double feet) {
        double ex = end.getX() + 0.5 + offset;
        double ez = end.getZ() + 0.5 + offset;
        double dx = ex - x, dz = ez - z;
        double minX = Math.min(x, ex) - halfWidth, maxX = Math.max(x, ex) + halfWidth;
        double minZ = Math.min(z, ez) - halfWidth, maxZ = Math.max(z, ez) + halfWidth;
        int y = end.getY();
        for (int bx = floorInt(minX + EPSILON); bx <= floorInt(maxX - EPSILON); bx++) {
            for (int bz = floorInt(minZ + EPSILON); bz <= floorInt(maxZ - EPSILON); bz++) {
                // Skip cells outside the band swept by the body along the segment.
                double cross = Math.abs(dx * (bz + 0.5 - z) - dz * (bx + 0.5 - x));
                if (cross > (halfWidth + 0.5) * (Math.abs(dx) + Math.abs(dz))) {
                    continue;
                }
                double surface = floor(bx, y, bz);
                if (Double.isNaN(surface) || Math.abs(surface - feet) > 0.01) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Closed openable doors on the swept box between two nodes, for drivers that may open them. */
    void doorsOn(BlockPos from, BlockPos to, java.util.function.Consumer<BlockPos> found) {
        if (!doors) {
            return;
        }
        double feet = Math.max(floor(from), floor(to));
        if (Double.isNaN(feet)) {
            return;
        }
        int x0 = floorInt(Math.min(from.getX(), to.getX()) + 0.5 + offset - halfWidth + EPSILON);
        int x1 = floorInt(Math.max(from.getX(), to.getX()) + 0.5 + offset + halfWidth - EPSILON);
        int z0 = floorInt(Math.min(from.getZ(), to.getZ()) + 0.5 + offset - halfWidth + EPSILON);
        int z1 = floorInt(Math.max(from.getZ(), to.getZ()) + 0.5 + offset + halfWidth - EPSILON);
        int y0 = floorInt(feet + EPSILON), y1 = floorInt(feet + height - EPSILON);
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                if (!volume.available(bx, bz)) {
                    continue;
                }
                for (int by = y0; by <= y1; by++) {
                    var state = state(bx, by, bz);
                    if (openable(state) && !state.getValue(DoorBlock.OPEN)) {
                        found.accept(new BlockPos(bx, by, bz));
                    }
                }
            }
        }
    }

    /** Doors a mob can open by hand: wooden doors and modded doors whose block set allows it. */
    static boolean openable(BlockState state) {
        return state.getBlock() instanceof DoorBlock door && (state.is(BlockTags.WOODEN_DOORS) || door.type().canOpenByHand());
    }

    private static boolean water(net.minecraft.world.level.material.FluidState fluid) {
        return fluid.is(FluidTags.WATER) || fluid.getType().isSame(Fluids.WATER);
    }

    private BlockState state(int x, int y, int z) {
        return volume.state(cursor.set(x, y, z));
    }

    private VoxelShape shape(BlockState state, int x, int y, int z) {
        return state.getCollisionShape(volume.getter(), cursor.set(x, y, z), context);
    }

    /** Highest top of the shape's boxes that overlap the column rectangle, or NaN when none overlap. */
    private double top(BlockState state, double x0, double x1, double z0, double z1) {
        if (state.isAir()) {
            return Double.NaN;
        }
        int bx = cursor.getX(), by = cursor.getY(), bz = cursor.getZ();
        if (doors && openable(state)) {
            return Double.NaN;
        }
        if (state.isCollisionShapeFullBlock(volume.getter(), cursor)) {
            return 1.0;
        }
        var shape = shape(state, bx, by, bz);
        if (shape.isEmpty()) {
            return Double.NaN;
        }
        box.reset(x0, x1, z0, z1);
        shape.forAllBoxes(box);
        return box.top;
    }

    private boolean intersects(BlockState state, int bx, int by, int bz, double minX, double minY, double minZ,
                               double maxX, double maxY, double maxZ) {
        cursor.set(bx, by, bz);
        if (state.isCollisionShapeFullBlock(volume.getter(), cursor)) {
            return true;
        }
        var shape = shape(state, bx, by, bz);
        if (shape.isEmpty()) {
            return false;
        }
        box.reset(minX - bx, maxX - bx, minZ - bz, maxZ - bz);
        box.minY = minY - by;
        box.maxY = maxY - by;
        box.hit = false;
        shape.forAllBoxes(box);
        return box.hit;
    }

    /** Cost of resting on a block, 0 when forbidden. */
    private int floorCost(BlockState state) {
        if (state.is(Blocks.MAGMA_BLOCK) || state.getBlock() instanceof CampfireBlock || state.is(Blocks.POWDER_SNOW)) {
            return mob == null ? 0 : malusCost(PathType.DAMAGE_FIRE, true);
        }
        if (state.is(Blocks.HONEY_BLOCK)) {
            return malusCost(PathType.STICKY_HONEY, false);
        }
        return bodyCost(state);
    }

    /** Cost of a block occupying the body volume or supporting it, 0 when forbidden. */
    private int bodyCost(BlockState state) {
        if (mob != null) {
            var custom = state.getBlockPathType(volume.getter(), cursor, mob);
            if (custom != null) {
                return malusCost(custom, isDamaging(custom));
            }
        }
        if (state.getBlock() instanceof BaseFireBlock || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.LAVA)) {
            return 0;
        }
        if (state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.POINTED_DRIPSTONE)) {
            return mob == null ? 0 : malusCost(PathType.DAMAGE_OTHER, true);
        }
        return 1;
    }

    private static boolean isDamaging(PathType type) {
        return switch (type) {
            case DAMAGE_FIRE, DAMAGE_OTHER, DAMAGE_CAUTIOUS, LAVA, DANGER_FIRE, DANGER_OTHER, POWDER_SNOW -> true;
            default -> false;
        };
    }

    /** Hazards are forbidden by default; a mob may tolerate them through its own pathfinding malus. */
    private int malusCost(PathType type, boolean hazard) {
        if (mob == null) {
            return hazard ? 0 : 1;
        }
        float malus = mob.getPathfindingMalus(type);
        if (malus < 0 || (hazard && type != PathType.DAMAGE_CAUTIOUS)) {
            return 0;
        }
        return 1 + Math.min(32, Math.round(malus));
    }

    static int floorInt(double value) {
        return (int) Math.floor(value);
    }

    /** Reusable shape visitor; avoids allocating box lists while scanning collision shapes. */
    private static final class Box implements net.minecraft.world.phys.shapes.Shapes.DoubleLineConsumer {
        double x0, x1, z0, z1;
        double minY = Double.NaN, maxY = Double.NaN;
        double top;
        boolean hit;

        void reset(double x0, double x1, double z0, double z1) {
            this.x0 = x0;
            this.x1 = x1;
            this.z0 = z0;
            this.z1 = z1;
            this.minY = Double.NaN;
            this.maxY = Double.NaN;
            this.top = Double.NaN;
        }

        @Override public void consume(double ax, double ay, double az, double bx, double by, double bz) {
            if (bx <= x0 + EPSILON || ax >= x1 - EPSILON || bz <= z0 + EPSILON || az >= z1 - EPSILON) {
                return;
            }
            if (Double.isNaN(minY)) {
                top = Double.isNaN(top) ? by : Math.max(top, by);
            } else if (by > minY + EPSILON && ay < maxY - EPSILON) {
                hit = true;
            }
        }
    }
}
