package dev.chunkobservatory.api;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;
import java.util.function.BiPredicate;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;

/**
 * Incremental A* for block-sized cells. Positive numbers are traversal costs, zero means blocked.
 *
 * <p>Nodes live in parallel primitive arrays and the open set is a binary heap of node indices that
 * reproduces {@link java.util.PriorityQueue}'s sift order, so the search visits cells, queries terrain
 * and breaks ties exactly as the 2.1.7 implementation did while allocating no object per node.
 */
public final class RouteSearch {
    public enum Mode { GROUND, FLY, SWIM }
    public enum Status { SEARCHING, FOUND, UNREACHABLE, LIMIT }

    /** Immutable rectangular grid accepted by the library's background path worker. */
    public record Grid(BlockPos origin, int width, int height, int depth, byte[] costs) {
        public Grid {
            origin = origin.immutable();
            if (width < 1 || height < 1 || depth < 1 || width > 128 || height > 128 || depth > 128
                    || width * height * depth > 262_144 || costs.length != width * height * depth) {
                throw new IllegalArgumentException("Invalid snapshot size");
            }
            costs = costs.clone();
        }

        @Override public byte[] costs() {
            return costs.clone();
        }

        public int cost(BlockPos pos) {
            long x = (long) pos.getX() - origin.getX();
            long y = (long) pos.getY() - origin.getY();
            long z = (long) pos.getZ() - origin.getZ();
            if (x < 0 || x >= width || y < 0 || y >= height || z < 0 || z >= depth) {
                return 0;
            }
            return Byte.toUnsignedInt(costs[(int) ((y * depth + z) * width + x)]);
        }
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 0, 0, 1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 0, 0};
    private static final int NO_PARENT = -1;

    private final Mode mode;
    private final BlockPos goal;
    private final ToIntFunction<BlockPos> terrain;
    private final BiPredicate<BlockPos, BlockPos> edgeAllowed;
    private final int limit;
    private final boolean exclusiveGroundLayers;
    private final boolean diagonalGround;
    private final int maxDrop;
    /** Highest rise of one ground move for climbing profiles; 1 otherwise (since 2.3.0-dev). */
    private final int maxRise;
    private int expanded;
    // Node storage: position, accumulated cost, cost plus heuristic and parent index.
    private BlockPos[] positions = new BlockPos[64];
    private int[] costs = new int[64];
    private int[] estimates = new int[64];
    private int[] parents = new int[64];
    private int nodes;
    // Open set: a binary heap of node indices ordered like the original PriorityQueue comparator.
    private int[] heap = new int[64];
    private int open;
    private final Long2IntOpenHashMap best = new Long2IntOpenHashMap(64);
    private List<BlockPos> path = List.of();
    private Status status = Status.SEARCHING;
    /** Frontier entries removed so far; read by the movement diagnostics counters. */
    long polled;

    public RouteSearch(Mode mode, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> terrain, int limit) {
        this(mode, start, goal, terrain, (from, to) -> true, limit);
    }

    public RouteSearch(Mode mode, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> terrain,
                       BiPredicate<BlockPos, BlockPos> edgeAllowed, int limit) {
        this(mode, start, goal, terrain, edgeAllowed, limit, false, false);
    }

    RouteSearch(Mode mode, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> terrain,
                BiPredicate<BlockPos, BlockPos> edgeAllowed, int limit, boolean exclusiveGroundLayers, boolean diagonals) {
        this(mode, start, goal, terrain, edgeAllowed, limit, exclusiveGroundLayers, diagonals, 1);
    }

    /** {@code maxDrop} above one lets ground expansion look further down a column for a landing. */
    RouteSearch(Mode mode, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> terrain,
                BiPredicate<BlockPos, BlockPos> edgeAllowed, int limit, boolean exclusiveGroundLayers, boolean diagonals,
                int maxDrop) {
        this(mode, start, goal, terrain, edgeAllowed, limit, exclusiveGroundLayers, diagonals, maxDrop, 1);
    }

    /** {@code maxRise} above one lets ground expansion look up a wall for a climbing profile. */
    RouteSearch(Mode mode, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> terrain,
                BiPredicate<BlockPos, BlockPos> edgeAllowed, int limit, boolean exclusiveGroundLayers, boolean diagonals,
                int maxDrop, int maxRise) {
        this.maxDrop = Math.clamp(maxDrop, 1, 16);
        this.maxRise = Math.clamp(maxRise, 1, 16);
        this.mode = Objects.requireNonNull(mode);
        this.exclusiveGroundLayers = exclusiveGroundLayers;
        this.diagonalGround = diagonals && mode == Mode.GROUND;
        this.goal = goal.immutable();
        this.terrain = Objects.requireNonNull(terrain);
        this.edgeAllowed = Objects.requireNonNull(edgeAllowed);
        if (limit < 1 || limit > 16_384 || distance(start, goal) > 256) {
            throw new IllegalArgumentException("Invalid route bounds");
        }
        this.limit = limit;
        best.defaultReturnValue(Integer.MAX_VALUE);
        start = start.immutable();
        best.put(start.asLong(), 0);
        push(node(start, 0, heuristic(start), NO_PARENT));
    }

    public Status advance(int work) {
        if (work < 1) {
            throw new IllegalArgumentException("Work must be positive");
        }
        while (work-- > 0 && status == Status.SEARCHING) {
            int current = poll();
            polled++;
            if (current < 0) {
                finish(Status.UNREACHABLE);
                break;
            }
            var pos = positions[current];
            if (costs[current] != best.get(pos.asLong())) {
                continue;
            }
            if (pos.equals(goal)) {
                int length = 0;
                for (int node = current; parents[node] != NO_PARENT; node = parents[node]) {
                    length++;
                }
                var result = new BlockPos[length];
                for (int node = current; parents[node] != NO_PARENT; node = parents[node]) {
                    result[--length] = positions[node];
                }
                path = List.of(result);
                finish(Status.FOUND);
            } else {
                expand(current);
            }
        }
        return status;
    }

    private void expand(int current) {
        expanded++;
        var pos = positions[current];
        int count = mode == Mode.GROUND ? 4 : 6;
        for (int i = 0; i < count && status == Status.SEARCHING; i++) {
            var next = pos.offset(DX[i], DY[i], DZ[i]);
            // The world driver requires an empty volume over a solid floor. An admissible
            // level step leaves no valid landing one block above or below in that column.
            boolean levelEdge = offer(current, next);
            if (mode == Mode.GROUND && status == Status.SEARCHING && (!exclusiveGroundLayers || !levelEdge)) {
                boolean upperEdge = offer(current, next.above());
                // Climbing profiles: the first surface higher up the wall; the edge rule checks the face.
                for (int rise = 2; rise <= maxRise && !upperEdge && status == Status.SEARCHING; rise++) {
                    var above = next.above(rise);
                    upperEdge = offer(current, above);
                    if (!upperEdge && terrain.applyAsInt(above) > 0) {
                        break;
                    }
                }
                if (status == Status.SEARCHING && (!exclusiveGroundLayers || !upperEdge)) {
                    boolean landed = offer(current, next.below());
                    // Deeper landings: the edge rule verifies the whole fall column and the drop limit.
                    for (int depth = 2; depth <= maxDrop && !landed && status == Status.SEARCHING; depth++) {
                        var below = next.below(depth);
                        landed = offer(current, below);
                        if (!landed && terrain.applyAsInt(below) > 0) {
                            break;
                        }
                    }
                }
            }
        }
        if (diagonalGround) {
            for (int dx = -1; dx <= 1 && status == Status.SEARCHING; dx += 2) {
                for (int dz = -1; dz <= 1 && status == Status.SEARCHING; dz += 2) {
                    offer(current, pos.offset(dx, 0, dz));
                }
            }
        }
    }

    private boolean offer(int from, BlockPos next) {
        int edge = terrain.applyAsInt(next);
        if (edge <= 0) {
            return false;
        }
        var origin = positions[from];
        boolean diagonal = diagonalGround && next.getX() != origin.getX() && next.getZ() != origin.getZ();
        int step = diagonalGround ? (diagonal ? 14 : 10) : 1;
        int cost = costs[from] + Math.min(edge, 255) * step;
        int rise = next.getY() - origin.getY();
        if (rise > 1) {
            // Only climbing profiles rise more than one block in a move; climbing is slower than walking.
            cost += (rise - 1) * 2 * step;
        }
        long key = next.asLong();
        int known = best.get(key);
        // A diagonal that cannot improve the node changes nothing and its result is unused, so its
        // swept edge and corner checks are skipped. Cardinal results steer the layer choice in
        // expand() and are always evaluated.
        if (diagonal && cost >= known) {
            return false;
        }
        if (!edgeAllowed.test(origin, next)) {
            return false;
        }
        if (diagonal && (terrain.applyAsInt(new BlockPos(next.getX(), next.getY(), origin.getZ())) <= 0
                || terrain.applyAsInt(new BlockPos(origin.getX(), next.getY(), next.getZ())) <= 0)) {
            return false;
        }
        if (cost < known) {
            if (open >= limit || (best.size() >= limit && known == Integer.MAX_VALUE && !best.containsKey(key))) {
                finish(Status.LIMIT);
            } else {
                best.put(key, cost);
                push(node(next, cost, cost + heuristic(next), from));
            }
        }
        return true;
    }

    private int node(BlockPos pos, int cost, int estimate, int parent) {
        if (nodes == positions.length) {
            int size = nodes * 2;
            positions = Arrays.copyOf(positions, size);
            costs = Arrays.copyOf(costs, size);
            estimates = Arrays.copyOf(estimates, size);
            parents = Arrays.copyOf(parents, size);
        }
        positions[nodes] = pos;
        costs[nodes] = cost;
        estimates[nodes] = estimate;
        parents[nodes] = parent;
        return nodes++;
    }

    /** Orders like the original comparator: lower estimate first, then higher cost. */
    private int compare(int a, int b) {
        int order = Integer.compare(estimates[a], estimates[b]);
        return order != 0 ? order : Integer.compare(costs[b], costs[a]);
    }

    // push and poll follow java.util.PriorityQueue's siftUp and siftDown step by step.
    private void push(int node) {
        if (open == heap.length) {
            heap = Arrays.copyOf(heap, open * 2);
        }
        int k = open++;
        while (k > 0) {
            int parent = (k - 1) >>> 1;
            int e = heap[parent];
            if (compare(node, e) >= 0) {
                break;
            }
            heap[k] = e;
            k = parent;
        }
        heap[k] = node;
    }

    private int poll() {
        if (open == 0) {
            return -1;
        }
        int result = heap[0];
        int n = --open;
        int x = heap[n];
        if (n > 0) {
            int k = 0;
            int half = n >>> 1;
            while (k < half) {
                int child = (k << 1) + 1;
                int c = heap[child];
                int right = child + 1;
                if (right < n && compare(c, heap[right]) > 0) {
                    c = heap[child = right];
                }
                if (compare(x, c) <= 0) {
                    break;
                }
                heap[k] = c;
                k = child;
            }
            heap[k] = x;
        }
        return result;
    }

    private int heuristic(BlockPos pos) {
        if (mode == Mode.GROUND) {
            if (diagonalGround) {
                long x = Math.abs((long) pos.getX() - goal.getX());
                long z = Math.abs((long) pos.getZ() - goal.getZ());
                return (int) Math.min(1_000_000, Math.max(10 * Math.max(x, z) + 4 * Math.min(x, z), 10 * vertical(pos)));
            }
            long horizontal = Math.abs((long) pos.getX() - goal.getX()) + Math.abs((long) pos.getZ() - goal.getZ());
            return (int) Math.min(1_000_000, Math.max(horizontal, vertical(pos)));
        }
        return (int) Math.min(1_000_000, distance(pos, goal));
    }

    /** Vertical moves remaining; one ground move may descend up to {@code maxDrop} blocks. */
    private long vertical(BlockPos pos) {
        long dy = (long) pos.getY() - goal.getY();
        return dy > 0 ? (dy + maxDrop - 1) / maxDrop : -dy;
    }

    /** Nodes expanded so far, for diagnostics. */
    int expanded() {
        return expanded;
    }

    private static long distance(BlockPos a, BlockPos b) {
        return Math.abs((long) a.getX() - b.getX()) + Math.abs((long) a.getY() - b.getY())
                + Math.abs((long) a.getZ() - b.getZ());
    }

    private void finish(Status result) {
        status = result;
        open = 0;
        best.clear();
        positions = null;
        costs = estimates = parents = heap = null;
    }

    public List<BlockPos> path() {
        return path;
    }
}
