package dev.chunkobservatory;

import java.nio.file.Path;
import java.util.UUID;

public final class RegionCompatibility {
    public static void main(String[] args) {
        var chunk = new RegionStore.Chunk("example:test", -1L);
        var player = new UUID(54, 21);
        var store = new RegionStore(Path.of(args[0]));
        try (var tracker = new ActivityTracker(store, (message, cause) -> { throw new AssertionError(message, cause); })) {
            var expected = new Activity(0, Integer.parseInt(args[1]), 0);
            if (!expected.equals(tracker.query(chunk, player).join())) {
                throw new AssertionError("Unexpected saved activity");
            }
            int delta = Integer.parseInt(args[2]);
            if (delta > 0) {
                tracker.add(player, chunk, new Activity(0, delta, 0));
            }
        }
    }
}
