package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;

/**
 * Runs the optimized {@link RouteSearch} and the unmodified 2.2.0 {@link LegacyRouteSearch} on the same
 * random terrain and requires identical results: status after every slice, path, number of polled
 * entries and expanded nodes. The optimized search may skip terrain and edge queries whose answer
 * cannot change the result (a diagonal that does not improve its node), so its queries must be the
 * 2.2.0 sequence with some entries left out: never a query 2.2.0 did not make, never reordered.
 */
public final class RouteEquivalenceTest {
    public static final int CASES = 4000;

    public static void run() {
        var random = new SplittableRandom(20261212);
        int found = 0, unreachable = 0, limited = 0;
        long legacyQueries = 0, optimizedQueries = 0;
        for (int index = 0; index < CASES; index++) {
            var scenario = Scenario.random(random, index);
            var expected = scenario.runLegacy();
            var actual = scenario.runOptimized();
            legacyQueries += expected.queries().size();
            optimizedQueries += actual.queries().size();
            if (!expected.sameResult(actual) || !subsequence(actual.queries(), expected.queries())) {
                throw new AssertionError("RouteSearch diverged from 2.2.0 in case " + index + " " + scenario
                        + "\nexpected " + expected.summary() + "\nactual   " + actual.summary());
            }
            switch (expected.statuses().get(expected.statuses().size() - 1)) {
                case FOUND -> found++;
                case UNREACHABLE -> unreachable++;
                case LIMIT -> limited++;
                default -> throw new AssertionError("Search did not finish in case " + index);
            }
        }
        if (found == 0 || unreachable == 0 || limited == 0) {
            throw new AssertionError("Equivalence cases miss an outcome: " + found + "/" + unreachable + "/" + limited);
        }
        System.out.println("OK: RouteSearch equals 2.2.0 in " + CASES + " cases (found " + found
                + ", unreachable " + unreachable + ", limit " + limited + "); terrain and edge queries "
                + optimizedQueries + " of 2.2.0's " + legacyQueries);
    }

    /** Whether {@code part} is {@code whole} with zero or more entries removed. */
    static boolean subsequence(List<Long> part, List<Long> whole) {
        int at = 0;
        for (long query : part) {
            while (at < whole.size() && whole.get(at) != query) {
                at++;
            }
            if (at == whole.size()) {
                return false;
            }
            at++;
        }
        return true;
    }

    /** Everything observable about one search. */
    record Outcome(List<RouteSearch.Status> statuses, List<BlockPos> path, long polled, int expanded, List<Long> queries) {
        boolean sameResult(Outcome other) {
            return statuses.equals(other.statuses) && path.equals(other.path) && polled == other.polled
                    && expanded == other.expanded;
        }

        String summary() {
            return statuses.get(statuses.size() - 1) + " path=" + path.size() + " polled=" + polled
                    + " queries=" + queries.size();
        }
    }

    record Scenario(long seed, RouteSearch.Mode mode, BlockPos start, BlockPos goal, int limit, boolean exclusive,
                    boolean diagonals, int maxDrop, int density, int[] slices) {
        static Scenario random(SplittableRandom random, int index) {
            var mode = RouteSearch.Mode.values()[index % 3];
            var start = new BlockPos(random.nextInt(-40, 40), random.nextInt(-4, 70), random.nextInt(-40, 40));
            var goal = start.offset(random.nextInt(-24, 25), random.nextInt(-6, 7), random.nextInt(-24, 25));
            int limit = random.nextInt(4) == 0 ? random.nextInt(1, 40) : random.nextInt(40, 900);
            var slices = new int[64];
            for (int i = 0; i < slices.length; i++) {
                slices[i] = random.nextInt(1, 48);
            }
            int maxDrop = random.nextInt(3) == 0 ? 1 : random.nextInt(1, 7);
            return new Scenario(random.nextLong(), mode, start, goal, limit, random.nextBoolean(), random.nextBoolean(),
                    maxDrop, random.nextInt(0, 70), slices);
        }

        int cost(BlockPos pos) {
            if (pos.equals(start) || pos.equals(goal)) {
                return 1;
            }
            long h = mix(seed ^ pos.asLong());
            int roll = (int) Math.floorMod(h, 100);
            if (roll < density) {
                return 0;
            }
            return roll > 94 ? 1 + (int) ((h >>> 40) & 7) : 1;
        }

        boolean edge(BlockPos from, BlockPos to) {
            return Math.floorMod(mix(seed * 31 + from.asLong() * 17 + to.asLong()), 20) != 0;
        }

        Outcome runLegacy() {
            var queries = new ArrayList<Long>();
            ToIntFunction<BlockPos> terrain = pos -> { queries.add(pos.asLong()); return cost(pos); };
            BiPredicate<BlockPos, BlockPos> edges = (from, to) -> { queries.add(~to.asLong()); return edge(from, to); };
            var search = new LegacyRouteSearch(mode, start, goal, terrain, edges, limit, exclusive, diagonals, maxDrop);
            var statuses = new ArrayList<RouteSearch.Status>();
            for (int i = 0; statuses.isEmpty() || statuses.get(statuses.size() - 1) == RouteSearch.Status.SEARCHING; i++) {
                statuses.add(search.advance(slices[i % slices.length]));
            }
            return new Outcome(statuses, search.path(), search.polled, search.expanded(), queries);
        }

        Outcome runOptimized() {
            var queries = new ArrayList<Long>();
            ToIntFunction<BlockPos> terrain = pos -> { queries.add(pos.asLong()); return cost(pos); };
            BiPredicate<BlockPos, BlockPos> edges = (from, to) -> { queries.add(~to.asLong()); return edge(from, to); };
            var search = new RouteSearch(mode, start, goal, terrain, edges, limit, exclusive, diagonals, maxDrop);
            var statuses = new ArrayList<RouteSearch.Status>();
            for (int i = 0; statuses.isEmpty() || statuses.get(statuses.size() - 1) == RouteSearch.Status.SEARCHING; i++) {
                statuses.add(search.advance(slices[i % slices.length]));
            }
            return new Outcome(statuses, search.path(), search.polled, search.expanded(), queries);
        }

        @Override
        public String toString() {
            return "seed=" + seed + " mode=" + mode + " start=" + start.toShortString() + " goal=" + goal.toShortString()
                    + " limit=" + limit + " exclusive=" + exclusive + " diagonals=" + diagonals + " maxDrop=" + maxDrop + " density=" + density;
        }

        private static long mix(long z) {
            z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
            z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
            return z ^ (z >>> 33);
        }
    }
}
