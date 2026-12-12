package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.ToIntFunction;
import java.util.function.BiPredicate;

import net.minecraft.core.BlockPos;

/** Incremental A* for block-sized cells. Positive numbers are traversal costs, zero means blocked. */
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
    private record Node(BlockPos pos, int cost, int estimate, Node parent) {}

    private final Mode mode;
    private final BlockPos goal;
    private final ToIntFunction<BlockPos> terrain;
    private final BiPredicate<BlockPos, BlockPos> edgeAllowed;
    private final int limit;
    private final boolean exclusiveGroundLayers;
    private final boolean diagonalGround;
    private final int maxDrop;
    private int expanded;
    private final PriorityQueue<Node> frontier = new PriorityQueue<>(
            Comparator.comparingInt(Node::estimate).thenComparing(Comparator.comparingInt(Node::cost).reversed()));
    private final HashMap<BlockPos, Integer> best = new HashMap<>();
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
        this.maxDrop = Math.clamp(maxDrop, 1, 16);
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
        start = start.immutable();
        best.put(start, 0);
        frontier.add(new Node(start, 0, heuristic(start), null));
    }

    public Status advance(int work) {
        if (work < 1) {
            throw new IllegalArgumentException("Work must be positive");
        }
        while (work-- > 0 && status == Status.SEARCHING) {
            var current = frontier.poll();
            polled++;
            if (current == null) {
                finish(Status.UNREACHABLE);
                break;
            }
            if (current.cost() != best.get(current.pos())) {
                continue;
            }
            if (current.pos().equals(goal)) {
                var result = new ArrayList<BlockPos>();
                for (var node = current; node.parent() != null; node = node.parent()) {
                    result.add(node.pos());
                }
                Collections.reverse(result);
                path = List.copyOf(result);
                finish(Status.FOUND);
            } else {
                expand(current);
            }
        }
        return status;
    }

    private void expand(Node current) {
        expanded++;
        var pos = current.pos();
        int count = mode == Mode.GROUND ? 4 : 6;
        for (int i = 0; i < count && status == Status.SEARCHING; i++) {
            var next = pos.offset(DX[i], DY[i], DZ[i]);
            // The world driver requires an empty volume over a solid floor. An admissible
            // level step leaves no valid landing one block above or below in that column.
            boolean levelEdge = offer(current, next);
            if (mode == Mode.GROUND && status == Status.SEARCHING && (!exclusiveGroundLayers || !levelEdge)) {
                boolean upperEdge = offer(current, next.above());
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

    private boolean offer(Node from, BlockPos next) {
        int edge = terrain.applyAsInt(next);
        if (edge <= 0 || !edgeAllowed.test(from.pos(), next)) {
            return false;
        }
        int step = 1;
        if (diagonalGround) {
            boolean diagonal = next.getX() != from.pos().getX() && next.getZ() != from.pos().getZ();
            if (diagonal && (terrain.applyAsInt(new BlockPos(next.getX(), next.getY(), from.pos().getZ())) <= 0
                    || terrain.applyAsInt(new BlockPos(from.pos().getX(), next.getY(), next.getZ())) <= 0)) {
                return false;
            }
            step = diagonal ? 14 : 10;
        }
        int cost = from.cost() + Math.min(edge, 255) * step;
        if (cost < best.getOrDefault(next, Integer.MAX_VALUE)) {
            if (frontier.size() >= limit || (best.size() >= limit && !best.containsKey(next))) {
                finish(Status.LIMIT);
            } else {
                best.put(next, cost);
                frontier.add(new Node(next, cost, cost + heuristic(next), from));
            }
        }
        return true;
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
        frontier.clear();
        best.clear();
    }

    public List<BlockPos> path() {
        return path;
    }
}
