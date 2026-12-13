package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** Clusters of an agent's own remembered places. */
class SpatialClustersTest {
    @Test void clustersGroupWeighAndSeparateOwnFromToldKnowledge() {
        var memory = new SpatialMemory(64);
        var kind = SpatialMemory.Kind.DANGER;
        for (int i = 0; i < 4; i++) {
            memory.remember(kind, Level.OVERWORLD, new BlockPos(i * 3, 64, 0), SpatialMemory.Source.PERCEIVED, 0.8, 0, 1_000);
        }
        memory.remember(kind, Level.OVERWORLD, new BlockPos(100, 64, 100), SpatialMemory.Source.SHARED, 0.9, 0, 1_000);
        memory.remember(kind, Level.NETHER, new BlockPos(0, 64, 0), SpatialMemory.Source.PERCEIVED, 0.9, 0, 1_000);
        memory.remember(SpatialMemory.Kind.SAFE, Level.OVERWORLD, new BlockPos(0, 64, 0), SpatialMemory.Source.PERCEIVED,
                0.9, 0, 1_000);

        var all = memory.clusters(kind, Level.OVERWORLD, 16, 10, 8, false);
        assertEquals(2, all.size());
        assertEquals(4, all.get(0).places(), "the four nearby entries form the strongest cluster");
        assertTrue(all.get(0).center().getX() >= 3 && all.get(0).center().getX() <= 6, all.get(0).center().toString());
        assertEquals(SpatialMemory.Source.PERCEIVED, all.get(0).source());

        var own = memory.clusters(kind, Level.OVERWORLD, 16, 10, 8, true);
        assertEquals(1, own.size(), "what others told the agent is left out");
        assertEquals(1, memory.clusters(kind, Level.OVERWORLD, 16, 10, 1, false).size(), "limit");
        assertEquals(0, memory.clusters(kind, Level.OVERWORLD, 16, 1_000, 8, false).size(), "expired entries vanish");
        assertThrows(IllegalArgumentException.class, () -> memory.clusters(kind, Level.OVERWORLD, 0, 0, 8, false));
    }
}
