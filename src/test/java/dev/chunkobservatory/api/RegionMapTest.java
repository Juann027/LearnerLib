package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

/** Region connectivity over an in-memory loaded volume (chunks -1..2 on both axes). */
class RegionMapTest {
    static RegionMap built(TerrainModelTest.FakeVolume world, NavigationProfile profile) {
        var map = new RegionMap(profile, 60, 72, RegionMap.Settings.DEFAULT);
        for (int cx = -1; cx <= 2; cx++) {
            for (int cz = -1; cz <= 2; cz++) {
                map.build(world, ChunkPos.asLong(cx, cz), 0);
            }
        }
        return map;
    }

    /** A three-block wall along x = 20 with a single gap at z = 44..45. */
    static TerrainModelTest.FakeVolume walled() {
        var world = new TerrainModelTest.FakeVolume();
        for (int z = -16; z <= 47; z++) {
            if (z == 44 || z == 45) {
                continue;
            }
            for (int y = 64; y <= 66; y++) {
                world.set(20, y, z, Blocks.STONE.defaultBlockState());
            }
        }
        return world;
    }

    @Test void plansThroughTheOnlyGap() {
        var map = built(walled(), TerrainModelTest.PIG);
        var graph = map.graph();
        assertTrue(graph.nodes() >= 16, "every loaded chunk has walkable ground");
        var plan = graph.plan(new BlockPos(0, 64, 0), new BlockPos(40, 64, 0), Set.of(), 4_096);
        assertNotNull(plan);
        assertTrue(plan.waypoints().stream().anyMatch(cell -> cell.getZ() >= 32),
                "the route detours to the gap: " + plan.waypoints());
        assertEquals(new BlockPos(40, 64, 0), plan.waypoints().getLast());
    }

    @Test void blockedStretchesAndUnknownTerrainYieldNoRoute() {
        var map = built(walled(), TerrainModelTest.PIG);
        var from = new BlockPos(0, 64, 0);
        var to = new BlockPos(40, 64, 0);
        assertNull(map.graph().plan(from, new BlockPos(70, 64, 0), Set.of(), 4_096), "unloaded terrain is unknown");
        var plan = map.plan(from, to, 0, 4_096);
        assertNotNull(plan);
        // Block the stretch that crosses the wall; with one gap there is no other way.
        for (long stretch : plan.stretches()) {
            map.block(stretch, 100);
        }
        int attempts = 0;
        RegionMap.Plan again;
        while ((again = map.plan(from, to, 50, 4_096)) != null && attempts++ < 200) {
            for (long stretch : again.stretches()) {
                map.block(stretch, 100);
            }
        }
        assertNull(again, "every crossing of the wall is blocked");
        assertNotNull(map.plan(from, to, 100, 4_096), "blocks expire");
    }

    @Test void sameRegionIsDirect() {
        var map = built(walled(), TerrainModelTest.PIG);
        var plan = map.graph().plan(new BlockPos(1, 64, 1), new BlockPos(10, 64, 10), Set.of(), 16);
        assertNotNull(plan);
        assertEquals(1, plan.waypoints().size());
    }

    @Test void regionCountIsBounded() {
        var map = new RegionMap(TerrainModelTest.PIG, 60, 72, new RegionMap.Settings(4, 1, 1_200, 8));
        var world = new TerrainModelTest.FakeVolume();
        for (int cx = -1; cx <= 2; cx++) {
            for (int cz = -1; cz <= 2; cz++) {
                map.build(world, ChunkPos.asLong(cx, cz), 0);
            }
        }
        assertEquals(4, map.regions());
        assertEquals(16, map.builds());
    }

    @Test void corridorCoversTheSegment() {
        var keys = RegionMap.corridor(new BlockPos(0, 64, 0), new BlockPos(100, 64, 0), 1);
        assertTrue(keys.contains(ChunkPos.asLong(3, 0)));
        assertTrue(keys.contains(ChunkPos.asLong(3, 1)));
        assertTrue(keys.size() <= 9 * 3, "an axis-aligned band is at most the padded strip: " + keys.size());
        var diagonal = RegionMap.corridor(new BlockPos(0, 64, 0), new BlockPos(100, 64, 100), 1);
        assertTrue(diagonal.contains(ChunkPos.asLong(3, 3)));
        assertTrue(diagonal.size() < 9 * 9 / 2, "a diagonal band, not the whole rectangle: " + diagonal.size());
    }

    @Test void innerWalkBendsThroughTheGapInsideOneChunk() {
        var graph = built(walled(), TerrainModelTest.PIG).graph();
        var from = new BlockPos(17, 64, 34);
        var to = new BlockPos(23, 64, 34);
        var walk = graph.inner(from, to, 8);
        assertNotNull(walk);
        assertEquals(to, walk.getLast());
        assertTrue(walk.stream().anyMatch(p -> p.getZ() >= 40), "the walk goes round by the gap: " + walk);
        var previous = from;
        for (var point : walk) {
            assertTrue(Math.abs(point.getX() - previous.getX()) + Math.abs(point.getZ() - previous.getZ()) <= 16,
                    "legs stay short: " + walk);
            previous = point;
        }
        assertNull(graph.inner(from, new BlockPos(40, 64, 34), 8), "another chunk is not an inner walk");
    }
}
