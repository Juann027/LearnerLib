package dev.chunkobservatory.api;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Coarse connectivity of loaded terrain for one body, for long-range planning (since 2.3.0-dev, prototype).
 *
 * <p>Each loaded chunk inside a vertical band becomes a region. Building a region flood-fills its
 * standable cells with the same collision rules as {@link Movement.Driver} ({@code TerrainModel}),
 * splits them into connected components and records the exits to neighbouring regions and the one-way
 * drops between its own components. A {@link Graph} assembled from built regions is immutable, so a
 * plan over it may run on any thread; building reads the world and must run on the server thread.
 *
 * <p>Limits: only loaded chunks are read and none is ever loaded or generated; cells outside the band
 * are ignored; at most {@link Settings#maxRegions} regions are kept (least recently used are dropped)
 * and at most 64 components and 256 exits per region. A plan is guidance: the driver still plans each
 * stretch locally and exactly, and a stretch that fails can be {@link #block blocked} for a while so
 * the next plan avoids it. Block changes are seen when a region is rebuilt after {@link Settings#ttl}
 * or after {@link #invalidate}.
 */
public final class RegionMap {
    /**
     * @param maxRegions regions kept, 1 to 1024
     * @param buildsPerCall regions built at most per {@link #prepare} call, 1 to 16
     * @param ttl ticks after which a region is rebuilt when used again, 20 to 72 000
     * @param maxBlocked failed stretches remembered, 0 to 1024
     * @param budgetMicros server-thread time this map may spend building regions per tick, across every
     *                     {@link #prepare} call of that tick, 100 to 50 000 microseconds. One region build is
     *                     not divisible: the first build of a tick always runs, a further one only when the
     *                     time spent plus the average build time fits the budget.
     */
    public record Settings(int maxRegions, int buildsPerCall, int ttl, int maxBlocked, int budgetMicros) {
        public static final Settings DEFAULT = new Settings(128, 1, 1_200, 256, 2_000);

        public Settings {
            if (maxRegions < 1 || maxRegions > 1_024 || buildsPerCall < 1 || buildsPerCall > 16 || ttl < 20
                    || ttl > 72_000 || maxBlocked < 0 || maxBlocked > 1_024 || budgetMicros < 100
                    || budgetMicros > 50_000) {
                throw new IllegalArgumentException("Invalid region map settings");
            }
        }

        /** Settings with the default per-tick budget of 2 ms. */
        public Settings(int maxRegions, int buildsPerCall, int ttl, int maxBlocked) {
            this(maxRegions, buildsPerCall, ttl, maxBlocked, 2_000);
        }
    }

    /** Outcome of {@link #prepare}. */
    public enum Readiness { READY, BUILDING, TOO_LARGE }

    /** A planned route: the cells to pass through in order, ending at the goal, and the stretches it uses. */
    public record Plan(List<BlockPos> waypoints, List<Long> stretches, int expanded) {
        public Plan {
            waypoints = List.copyOf(waypoints);
            stretches = List.copyOf(stretches);
        }
    }

    static final int MAX_COMPONENTS = 64;
    static final int MAX_EXITS = 256;
    private static final int[] DX = {1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 1, -1};

    private final NavigationProfile profile;
    private final int minY;
    private final int height;
    private final Settings settings;
    private final LinkedHashMap<Long, Region> regions = new LinkedHashMap<>(16, 0.75f, true);
    private final LinkedHashMap<Long, Long> blocked = new LinkedHashMap<>();
    private Graph graph;
    private long builds;
    private long buildNanos;
    private java.lang.ref.WeakReference<ServerLevel> level;
    private int rebinds;
    private long tick = Long.MIN_VALUE;
    private long tickNanos;
    private long deferred;

    /** A map for one body over the band of feet heights {@code minY..maxY} (at most 48 blocks). */
    public RegionMap(NavigationProfile profile, int minY, int maxY, Settings settings) {
        this.profile = Objects.requireNonNull(profile);
        this.settings = Objects.requireNonNull(settings);
        if (maxY < minY || maxY - minY > 47) {
            throw new IllegalArgumentException("The band must span 1 to 48 blocks");
        }
        this.minY = minY;
        this.height = maxY - minY + 1;
    }

    public NavigationProfile profile() {
        return profile;
    }

    public int regions() {
        return regions.size();
    }

    /** Regions built so far and the server-thread time they took, for budgeting. */
    public long builds() {
        return builds;
    }

    public long buildNanos() {
        return buildNanos;
    }

    /** Times the map was moved to another level, which forgets every region it had. */
    public int rebinds() {
        return rebinds;
    }

    /** {@link #prepare} calls that stopped building because the tick's time budget was spent. */
    public long deferred() {
        return deferred;
    }

    /**
     * An estimate of the memory the kept regions use, in bytes: one byte per cell of the band, the exits
     * and the component centroids (since 2.3.0-dev). About 13 KB per region for a 48-block band.
     */
    public long memoryEstimate() {
        long bytes = 0;
        for (var region : regions.values()) {
            bytes += 64 + region.cells.length + region.exits.size() * 72L + region.centroids.length * 8L;
        }
        return bytes;
    }

    /** Forgets every region; they are rebuilt when needed. */
    public void invalidate() {
        regions.clear();
        graph = null;
    }

    /** Forgets one chunk's region, for example after the consumer saw blocks change there. */
    public void invalidate(ChunkPos chunk) {
        if (regions.remove(chunk.toLong()) != null) {
            graph = null;
        }
    }

    /** Marks a stretch (as returned in {@link Plan#stretches}) unusable until {@code until}. */
    public void block(long stretch, long until) {
        if (settings.maxBlocked() == 0) {
            return;
        }
        blocked.remove(stretch);
        blocked.put(stretch, until);
        while (blocked.size() > settings.maxBlocked()) {
            blocked.pollFirstEntry();
        }
    }

    /**
     * Builds, within the per-call and per-tick budgets, the missing or stale regions of the corridor of
     * loaded chunks around the segment from {@code from} to {@code to} ({@code margin} chunks on each
     * side). READY when the corridor is built; TOO_LARGE when it has more chunks than
     * {@link Settings#maxRegions}, decided before the corridor is listed. Unloaded chunks of the corridor
     * are skipped and stay unknown, and kept regions whose chunk was unloaded are dropped once per tick.
     *
     * <p>A map belongs to one level and one body: called with another level, it forgets every region
     * before building (see {@link #rebinds}). Use one map per level for agents in several dimensions.
     */
    public Readiness prepare(ServerLevel level, BlockPos from, BlockPos to, int margin, long now) {
        Objects.requireNonNull(level);
        var corridor = corridor(from, to, Math.clamp(margin, 0, 4), settings.maxRegions());
        if (corridor == null) {
            return Readiness.TOO_LARGE;
        }
        var bound = this.level == null ? null : this.level.get();
        if (bound != level) {
            if (!regions.isEmpty() || bound != null) {
                rebinds++;
            }
            invalidate();
            this.level = new java.lang.ref.WeakReference<>(level);
        }
        var volume = new Movement.LevelVolume(level);
        if (now != tick) {
            tick = now;
            tickNanos = 0;
            if (regions.values().removeIf(r -> !volume.available(ChunkPos.getX(r.key) << 4, ChunkPos.getZ(r.key) << 4))) {
                graph = null;
            }
        }
        long budget = settings.budgetMicros() * 1_000L;
        int built = 0;
        for (long key : corridor) {
            var region = regions.get(key);
            boolean loaded = volume.available(ChunkPos.getX(key) << 4, ChunkPos.getZ(key) << 4);
            if (!loaded) {
                if (regions.remove(key) != null) {
                    graph = null;
                }
                continue;
            }
            if (region != null && now - region.builtAt < settings.ttl()) {
                continue;
            }
            if (built >= settings.buildsPerCall()) {
                return Readiness.BUILDING;
            }
            long average = builds == 0 ? 0 : buildNanos / builds;
            if (tickNanos > 0 && tickNanos + average > budget) {
                deferred++;
                return Readiness.BUILDING;
            }
            long before = buildNanos;
            build(volume, key, now);
            tickNanos += buildNanos - before;
            built++;
        }
        return built > 0 && built >= settings.buildsPerCall() ? Readiness.BUILDING : Readiness.READY;
    }

    static List<Long> corridor(BlockPos from, BlockPos to, int margin) {
        return corridor(from, to, margin, Integer.MAX_VALUE);
    }

    /**
     * The chunks within {@code margin + 0.75} chunks of the segment, or null when there are more than
     * {@code limit}. The count is bounded before listing: a band of half-width {@code margin + 0.75} holds
     * at least {@code 2 * margin + 1} chunks for each chunk along its longer axis. Only a narrow window
     * around the segment is visited per column, never the whole rectangle between the end points.
     */
    static List<Long> corridor(BlockPos from, BlockPos to, int margin, int limit) {
        int ax = from.getX() >> 4, az = from.getZ() >> 4, bx = to.getX() >> 4, bz = to.getZ() >> 4;
        boolean swap = Math.abs(bz - az) > Math.abs(bx - ax);
        int au = swap ? az : ax, av = swap ? ax : az, bu = swap ? bz : bx, bv = swap ? bx : bz;
        if ((Math.abs((long) bu - au) + 1) * (2L * margin + 1) > limit) {
            return null;
        }
        double du = bu - au, dv = bv - av, length2 = du * du + dv * dv, radius = margin + 0.75;
        double slope = du == 0 ? 0 : dv / du;
        int window = (int) Math.ceil(radius * Math.sqrt(1 + slope * slope)) + 1;
        var keys = new ArrayList<Long>();
        for (int u = Math.min(au, bu) - margin; u <= Math.max(au, bu) + margin; u++) {
            double along = du == 0 ? 0 : Math.clamp((u - au) / du, 0, 1);
            double center = av + along * dv;
            for (int v = (int) Math.floor(center) - window; v <= (int) Math.ceil(center) + window; v++) {
                double t = length2 == 0 ? 0 : Math.clamp(((u - au) * du + (v - av) * dv) / length2, 0, 1);
                double eu = au + t * du - u, ev = av + t * dv - v;
                if (eu * eu + ev * ev <= radius * radius) {
                    if (keys.size() >= limit) {
                        return null;
                    }
                    keys.add(swap ? ChunkPos.asLong(v, u) : ChunkPos.asLong(u, v));
                }
            }
        }
        return keys;
    }

    /** Builds one chunk's region from a volume; package-private for tests. */
    void build(TerrainModel.Volume volume, long key, long now) {
        long started = System.nanoTime();
        var model = new TerrainModel(volume, RouteSearch.Mode.GROUND, profile, null);
        var region = new Region(key, now, minY, height);
        int x0 = ChunkPos.getX(key) << 4, z0 = ChunkPos.getZ(key) << 4;
        var queue = new ArrayDeque<Integer>();
        double[] sums = new double[MAX_COMPONENTS * 4];
        int components = 0;
        // Climbing profiles link cells up to their climb height and down to their descent limit; every
        // other profile keeps a one-block rise and its safe drop.
        int rise = model.climb > 0 ? Math.max(1, model.climb) : 1;
        int drop = Math.max(1, model.climb > 0 ? model.descent : model.maxDrop);
        var a = new BlockPos.MutableBlockPos();
        var b = new BlockPos.MutableBlockPos();
        for (int start = 0; start < region.cells.length; start++) {
            if (region.cells[start] != Region.UNKNOWN) {
                continue;
            }
            int sx = start & 15, sz = (start >> 4) & 15, sy = (start >> 8) + minY;
            if (model.cost(x0 + sx, sy, z0 + sz) <= 0) {
                region.cells[start] = Region.NONE;
                continue;
            }
            if (components >= MAX_COMPONENTS) {
                region.cells[start] = Region.NONE;
                continue;
            }
            byte id = (byte) components++;
            region.cells[start] = id;
            queue.add(start);
            while (!queue.isEmpty()) {
                int cell = queue.poll();
                int cx = cell & 15, cz = (cell >> 4) & 15, cy = (cell >> 8) + minY;
                sums[id * 4] += x0 + cx + 0.5;
                sums[id * 4 + 1] += cy;
                sums[id * 4 + 2] += z0 + cz + 0.5;
                sums[id * 4 + 3]++;
                a.set(x0 + cx, cy, z0 + cz);
                for (int d = 0; d < 4; d++) {
                    int nx = cx + DX[d], nz = cz + DZ[d];
                    boolean inside = nx >= 0 && nx < 16 && nz >= 0 && nz < 16;
                    for (int dy = rise; dy >= -drop; dy--) {
                        int ny = cy + dy;
                        if (ny < minY || ny >= minY + height || model.cost(x0 + nx, ny, z0 + nz) <= 0) {
                            continue;
                        }
                        b.set(x0 + nx, ny, z0 + nz);
                        boolean forward = model.edge(a, b);
                        if (!inside) {
                            if (forward) {
                                region.exit(a.immutable(), b.immutable());
                            }
                            continue;
                        }
                        int next = Region.index(nx, ny - minY, nz);
                        if (forward && model.edge(b, a)) {
                            if (region.cells[next] == Region.UNKNOWN || region.cells[next] == Region.NONE) {
                                region.cells[next] = id;
                                queue.add(next);
                            }
                        } else if (forward) {
                            region.exit(a.immutable(), b.immutable());
                        }
                    }
                }
            }
        }
        region.rise = rise;
        region.drop = drop;
        region.centroids = new double[components * 3];
        for (int i = 0; i < components; i++) {
            double n = Math.max(1, sums[i * 4 + 3]);
            region.centroids[i * 3] = sums[i * 4] / n;
            region.centroids[i * 3 + 1] = sums[i * 4 + 1] / n;
            region.centroids[i * 3 + 2] = sums[i * 4 + 2] / n;
        }
        regions.put(key, region);
        while (regions.size() > settings.maxRegions()) {
            regions.pollFirstEntry();
        }
        graph = null;
        builds++;
        buildNanos += System.nanoTime() - started;
    }

    /** The immutable graph of the regions built so far, assembled on first use after a change. */
    public Graph graph() {
        if (graph == null) {
            graph = new Graph(List.copyOf(regions.values()));
        }
        return graph;
    }

    /** Plans with the current graph and the stretches blocked at {@code now}; null when no route is known. */
    public Plan plan(BlockPos from, BlockPos to, long now, int limit) {
        blocked.values().removeIf(until -> until <= now);
        return graph().plan(from, to, Map.copyOf(blocked).keySet(), limit);
    }

    /** Encodes a stretch between two cells. */
    public static long stretch(BlockPos from, BlockPos to) {
        return from.asLong() * 0x9E3779B97F4A7C15L ^ to.asLong();
    }

    static final class Region {
        static final byte UNKNOWN = -2;
        static final byte NONE = -1;
        final long key;
        final long builtAt;
        final int minY;
        final byte[] cells;
        final ArrayList<BlockPos[]> exits = new ArrayList<>();
        int rise = 1;
        int drop = 1;
        double[] centroids = new double[0];

        Region(long key, long builtAt, int minY, int height) {
            this.key = key;
            this.builtAt = builtAt;
            this.minY = minY;
            this.cells = new byte[16 * 16 * height];
            Arrays.fill(cells, UNKNOWN);
        }

        static int index(int lx, int ly, int lz) {
            return (ly << 8) | (lz << 4) | lx;
        }

        void exit(BlockPos from, BlockPos to) {
            if (exits.size() < MAX_EXITS) {
                exits.add(new BlockPos[] {from, to});
            } else if (((from.getX() ^ from.getZ() ^ to.getY()) & 1) == 0) {
                exits.set(Math.floorMod(from.hashCode() ^ to.hashCode(), MAX_EXITS), new BlockPos[] {from, to});
            }
        }

        int component(BlockPos pos) {
            int ly = pos.getY() - minY;
            if (ly < 0 || ly * 256 >= cells.length) {
                return -1;
            }
            byte value = cells[index(pos.getX() & 15, ly, pos.getZ() & 15)];
            return value < 0 ? -1 : value;
        }
    }

    /** An immutable component graph; safe to read from any thread. */
    public static final class Graph {
        private final Map<Long, Integer> base = new HashMap<>();
        private final Map<Long, Region> byKey = new HashMap<>();
        private final List<Region> regions;
        private final int nodes;
        private final double[] centers;
        private final int[][] targets;
        private final double[][] costs;
        private final BlockPos[][][] cells;

        Graph(List<Region> regions) {
            this.regions = regions;
            int count = 0;
            for (var region : regions) {
                base.put(region.key, count);
                byKey.put(region.key, region);
                count += region.centroids.length / 3;
            }
            nodes = count;
            centers = new double[count * 3];
            targets = new int[count][];
            costs = new double[count][];
            cells = new BlockPos[count][][];
            var best = new HashMap<Long, Object[]>();
            for (var region : regions) {
                int first = base.get(region.key);
                System.arraycopy(region.centroids, 0, centers, first * 3, region.centroids.length);
            }
            for (var region : regions) {
                for (var exit : region.exits) {
                    int from = node(exit[0]);
                    int to = node(exit[1]);
                    if (from < 0 || to < 0 || from == to) {
                        continue;
                    }
                    double cost = distance(from, exit[0]) + 1 + distance(to, exit[1]);
                    long pair = (long) from * nodes + to;
                    var known = best.get(pair);
                    if (known == null || (double) known[0] > cost) {
                        best.put(pair, new Object[] {cost, exit});
                    }
                }
            }
            var lists = new HashMap<Integer, List<Object[]>>();
            for (var entry : best.entrySet()) {
                int from = (int) (entry.getKey() / nodes);
                int to = (int) (entry.getKey() % nodes);
                lists.computeIfAbsent(from, ignored -> new ArrayList<>())
                        .add(new Object[] {to, entry.getValue()[0], entry.getValue()[1]});
            }
            for (int i = 0; i < count; i++) {
                var list = lists.getOrDefault(i, List.of());
                targets[i] = new int[list.size()];
                costs[i] = new double[list.size()];
                cells[i] = new BlockPos[list.size()][];
                for (int j = 0; j < list.size(); j++) {
                    targets[i][j] = (int) list.get(j)[0];
                    costs[i][j] = (double) list.get(j)[1];
                    cells[i][j] = (BlockPos[]) list.get(j)[2];
                }
            }
        }

        public int nodes() {
            return nodes;
        }

        public int edges() {
            int total = 0;
            for (int[] list : targets) {
                total += list.length;
            }
            return total;
        }

        private double distance(int node, BlockPos pos) {
            double dx = centers[node * 3] - (pos.getX() + 0.5);
            double dy = centers[node * 3 + 1] - pos.getY();
            double dz = centers[node * 3 + 2] - (pos.getZ() + 0.5);
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        /** The component holding a position, trying one block above and below; -1 when unknown. */
        int node(BlockPos pos) {
            long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
            var first = base.get(key);
            if (first == null) {
                return -1;
            }
            var region = byKey.get(key);
            for (int dy : new int[] {0, -1, 1}) {
                int component = region.component(pos.above(dy));
                if (component >= 0) {
                    return first + component;
                }
            }
            return -1;
        }

        /**
         * A walk inside one region from {@code from} to {@code to} over the cells of their shared
         * component (since 2.3.0-dev): breadth-first over the region's own cell grid, then reduced to
         * the turns and one point every {@code spacing} cells, ending with {@code to}. Gives the local
         * driver short legs where the walk inside a chunk bends around walls. Null when the two lie in
         * different regions or components.
         */
        public List<BlockPos> inner(BlockPos from, BlockPos to, int spacing) {
            long key = ChunkPos.asLong(from.getX() >> 4, from.getZ() >> 4);
            if (key != ChunkPos.asLong(to.getX() >> 4, to.getZ() >> 4) || spacing < 1) {
                return null;
            }
            var region = byKey.get(key);
            if (region == null) {
                return null;
            }
            int start = cell(region, from), end = cell(region, to);
            if (start < 0 || end < 0 || region.cells[start] != region.cells[end]) {
                return null;
            }
            byte component = region.cells[start];
            int height = region.cells.length >> 8;
            int[] parent = new int[region.cells.length];
            Arrays.fill(parent, -1);
            int[] queue = new int[region.cells.length];
            int head = 0, tail = 0;
            queue[tail++] = start;
            parent[start] = start;
            while (head < tail && parent[end] < 0) {
                int current = queue[head++];
                int cx = current & 15, cz = (current >> 4) & 15, cy = current >> 8;
                for (int d = 0; d < 4; d++) {
                    int nx = cx + DX[d], nz = cz + DZ[d];
                    if (nx < 0 || nx > 15 || nz < 0 || nz > 15) {
                        continue;
                    }
                    for (int dy = region.rise; dy >= -region.drop; dy--) {
                        int ny = cy + dy;
                        if (ny < 0 || ny >= height) {
                            continue;
                        }
                        int next = Region.index(nx, ny, nz);
                        if (region.cells[next] == component && parent[next] < 0) {
                            parent[next] = current;
                            queue[tail++] = next;
                        }
                    }
                }
            }
            if (parent[end] < 0) {
                return null;
            }
            var reversed = new ArrayList<Integer>();
            for (int at = end; at != start; at = parent[at]) {
                reversed.add(at);
            }
            java.util.Collections.reverse(reversed);
            int x0 = ChunkPos.getX(key) << 4, z0 = ChunkPos.getZ(key) << 4;
            var points = new ArrayList<BlockPos>();
            int previous = start, since = 0;
            for (int i = 0; i < reversed.size() - 1; i++) {
                int here = reversed.get(i), next = reversed.get(i + 1);
                since++;
                boolean turns = ((here & 15) - (previous & 15)) != ((next & 15) - (here & 15))
                        || (((here >> 4) & 15) - ((previous >> 4) & 15)) != (((next >> 4) & 15) - ((here >> 4) & 15));
                if (turns || since >= spacing) {
                    points.add(new BlockPos(x0 + (here & 15), region.minY + (here >> 8), z0 + ((here >> 4) & 15)));
                    since = 0;
                }
                previous = here;
            }
            points.add(to.immutable());
            return points;
        }

        private static int cell(Region region, BlockPos pos) {
            for (int dy : new int[] {0, -1, 1}) {
                int ly = pos.getY() + dy - region.minY;
                if (ly >= 0 && ly * 256 < region.cells.length) {
                    int index = Region.index(pos.getX() & 15, ly, pos.getZ() & 15);
                    if (region.cells[index] >= 0) {
                        return index;
                    }
                }
            }
            return -1;
        }

        /**
         * A* over components from the component of {@code from} to that of {@code to}, skipping blocked
         * stretches, expanding at most {@code limit} components. Null when either end is unknown or no
         * known route exists. Pure and allocation-bounded by the graph size.
         */
        public Plan plan(BlockPos from, BlockPos to, java.util.Set<Long> blockedStretches, int limit) {
            int start = node(from);
            int goal = node(to);
            if (start < 0 || goal < 0) {
                return null;
            }
            if (start == goal) {
                return new Plan(List.of(to.immutable()), List.of(), 0);
            }
            double[] g = new double[nodes];
            Arrays.fill(g, Double.POSITIVE_INFINITY);
            int[] parent = new int[nodes];
            int[] via = new int[nodes];
            Arrays.fill(parent, -1);
            g[start] = 0;
            var open = new PriorityQueue<double[]>((p, q) -> Double.compare(p[0], q[0]));
            open.add(new double[] {heuristic(start, to), start});
            int expanded = 0;
            while (!open.isEmpty() && expanded < limit) {
                var top = open.poll();
                int current = (int) top[1];
                if (top[0] - heuristic(current, to) > g[current] + 1e-9) {
                    continue;
                }
                expanded++;
                if (current == goal) {
                    break;
                }
                for (int j = 0; j < targets[current].length; j++) {
                    var cell = cells[current][j];
                    if (blockedStretches.contains(stretch(cell[0], cell[1]))) {
                        continue;
                    }
                    int next = targets[current][j];
                    double cost = g[current] + costs[current][j];
                    if (cost < g[next]) {
                        g[next] = cost;
                        parent[next] = current;
                        via[next] = j;
                        open.add(new double[] {cost + heuristic(next, to), next});
                    }
                }
            }
            if (parent[goal] < 0) {
                return null;
            }
            var waypoints = new ArrayList<BlockPos>();
            var stretches = new ArrayList<Long>();
            for (int node = goal; node != start; node = parent[node]) {
                var cell = cells[parent[node]][via[node]];
                waypoints.add(cell[1]);
                waypoints.add(cell[0]);
                stretches.add(stretch(cell[0], cell[1]));
            }
            java.util.Collections.reverse(waypoints);
            java.util.Collections.reverse(stretches);
            waypoints.add(to.immutable());
            return new Plan(waypoints, stretches, expanded);
        }

        private double heuristic(int node, BlockPos to) {
            return distance(node, to);
        }
    }
}
