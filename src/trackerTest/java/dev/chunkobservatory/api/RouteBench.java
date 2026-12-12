package dev.chunkobservatory.api;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;

/**
 * Microbenchmark of the route search alone, without a server: the 2.2.0 implementation against the
 * current one on identical pre-generated terrain and identical start and goal pairs. Terrain lookups
 * read a byte array, so the numbers isolate the search's own cost; they say nothing about world
 * sampling, which the server workload measures. Prints OBS_ROUTE lines.
 */
public final class RouteBench {
    private static final int SIZE = 128, HEIGHT = 12, FLOOR = 4;
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) {
        int rounds = Integer.parseInt(System.getenv().getOrDefault("OBS_ROUTE_ROUNDS", "15"));
        int searches = Integer.parseInt(System.getenv().getOrDefault("OBS_ROUTE_SEARCHES", "2000"));
        var solid = world(731042);
        ToIntFunction<BlockPos> terrain = pos -> walkable(solid, pos) ? 1 : 0;
        var random = new SplittableRandom(97);
        var starts = new BlockPos[searches];
        var goals = new BlockPos[searches];
        for (int i = 0; i < searches; i++) {
            starts[i] = free(solid, random);
            var goal = free(solid, random);
            // Goals within 24 blocks, like the server workload's wander radius plus detours.
            goals[i] = new BlockPos(Math.clamp(goal.getX() % 48 + starts[i].getX() - 24, 1, SIZE - 2), FLOOR,
                    Math.clamp(goal.getZ() % 48 + starts[i].getZ() - 24, 1, SIZE - 2));
            if (!walkable(solid, goals[i])) {
                goals[i] = starts[i].offset(1, 0, 0);
            }
        }
        System.out.printf(Locale.ROOT, "OBS_ROUTE_ENV java=%s cpus=%d searches=%d rounds=%d%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors(), searches, rounds);
        System.out.println("OBS_ROUTE impl,round,ns_per_search,bytes_per_search,polled_per_search,found");
        var legacy = new double[rounds][];
        var current = new double[rounds][];
        // Warmup both implementations, then alternate them so drift affects both equally.
        for (int i = 0; i < 5; i++) {
            measure(true, starts, goals, terrain);
            measure(false, starts, goals, terrain);
        }
        for (int round = 0; round < rounds; round++) {
            legacy[round] = measure(true, starts, goals, terrain);
            current[round] = measure(false, starts, goals, terrain);
            print("legacy", round, legacy[round]);
            print("current", round, current[round]);
        }
        if (legacy[0][2] != current[0][2] || legacy[0][3] != current[0][3]) {
            throw new AssertionError("Implementations explored differently");
        }
        double legacyNs = median(legacy, 0), currentNs = median(current, 0);
        double legacyBytes = median(legacy, 1), currentBytes = median(current, 1);
        System.out.printf(Locale.ROOT, "OBS_ROUTE_SUMMARY legacy_ns=%.0f current_ns=%.0f time_change=%.1f%% "
                        + "legacy_bytes=%.0f current_bytes=%.0f alloc_change=%.1f%%%n",
                legacyNs, currentNs, 100 * (currentNs - legacyNs) / legacyNs,
                legacyBytes, currentBytes, 100 * (currentBytes - legacyBytes) / legacyBytes);
    }

    private static double[] measure(boolean legacy, BlockPos[] starts, BlockPos[] goals, ToIntFunction<BlockPos> terrain) {
        long thread = Thread.currentThread().threadId();
        long bytes = THREADS.getThreadAllocatedBytes(thread);
        long polled = 0, found = 0;
        long start = System.nanoTime();
        for (int i = 0; i < starts.length; i++) {
            RouteSearch.Status status;
            if (legacy) {
                var search = new LegacyRouteSearch(RouteSearch.Mode.GROUND, starts[i], goals[i], terrain,
                        (from, to) -> true, 384, true, true);
                do status = search.advance(32); while (status == RouteSearch.Status.SEARCHING);
                polled += search.polled;
            } else {
                var search = new RouteSearch(RouteSearch.Mode.GROUND, starts[i], goals[i], terrain,
                        (from, to) -> true, 384, true, true);
                do status = search.advance(32); while (status == RouteSearch.Status.SEARCHING);
                polled += search.polled;
            }
            if (status == RouteSearch.Status.FOUND) found++;
        }
        long elapsed = System.nanoTime() - start;
        bytes = THREADS.getThreadAllocatedBytes(thread) - bytes;
        int n = starts.length;
        return new double[]{elapsed / (double) n, bytes / (double) n, polled / (double) n, found};
    }

    private static void print(String impl, int round, double[] values) {
        System.out.printf(Locale.ROOT, "OBS_ROUTE %s,%d,%.0f,%.0f,%.1f,%.0f%n", impl, round, values[0], values[1],
                values[2], values[3]);
    }

    private static double median(double[][] rows, int column) {
        var values = Arrays.stream(rows).mapToDouble(row -> row[column]).sorted().toArray();
        return values[values.length / 2];
    }

    /** Flat floor at y=3 with short two-high walls every eight blocks, like the server workload arena. */
    private static boolean[] world(long seed) {
        var solid = new boolean[SIZE * HEIGHT * SIZE];
        for (int x = 0; x < SIZE; x++) for (int z = 0; z < SIZE; z++) solid[index(x, FLOOR - 1, z)] = true;
        var random = new SplittableRandom(seed);
        for (int x = 4; x < SIZE - 4; x += 8) {
            for (int z = 4; z < SIZE - 4; z += 8) {
                boolean alongX = random.nextBoolean();
                int length = 3 + random.nextInt(3);
                for (int i = 0; i < length; i++) {
                    int wx = alongX ? x + i : x, wz = alongX ? z : z + i;
                    solid[index(wx, FLOOR, wz)] = solid[index(wx, FLOOR + 1, wz)] = true;
                }
            }
        }
        return solid;
    }

    private static boolean walkable(boolean[] solid, BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 1 || y + 1 >= HEIGHT) return false;
        return solid[index(x, y - 1, z)] && !solid[index(x, y, z)] && !solid[index(x, y + 1, z)];
    }

    private static BlockPos free(boolean[] solid, SplittableRandom random) {
        while (true) {
            var pos = new BlockPos(random.nextInt(1, SIZE - 1), FLOOR, random.nextInt(1, SIZE - 1));
            if (walkable(solid, pos)) return pos;
        }
    }

    private static int index(int x, int y, int z) {
        return (y * SIZE + z) * SIZE + x;
    }
}
