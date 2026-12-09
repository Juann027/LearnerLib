package dev.chunkobservatory.api;

import java.util.List;
import net.minecraft.core.BlockPos;

public final class WorldRouteTest {
    public static void run() {
        var start = BlockPos.ZERO;
        var goal = new BlockPos(1, 0, 1);
        for (int mask = 0; mask < 4; mask++) {
            int open = mask;
            var search = new RouteSearch(RouteSearch.Mode.GROUND, start, goal, pos -> {
                if (pos.equals(start) || pos.equals(goal)) return 1;
                if (pos.equals(start.east())) return open & 1;
                if (pos.equals(start.south())) return (open >> 1) & 1;
                return 0;
            }, (from, to) -> true, 32, true, true);
            var status = search.advance(32);
            if (mask == 0 && status != RouteSearch.Status.UNREACHABLE
                    || mask != 0 && status != RouteSearch.Status.FOUND
                    || mask == 3 && !search.path().equals(List.of(goal))
                    || (mask == 1 || mask == 2) && search.path().size() != 2) {
                throw new AssertionError("Unexpected corner traversal for mask " + mask);
            }
        }
    }
}
