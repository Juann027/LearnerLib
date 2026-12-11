package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Derived spatial interpretations of the player profile and tactical geometry. */
class SpatialIntelligenceTest {
    private static long chunk(int x, int z) {
        return ChunkPos.asLong(x, z);
    }

    private static SpatialProfile.Cell cell(int x, long ticks, long placed, long broken, long age) {
        return new SpatialProfile.Cell(Level.OVERWORLD, chunk(x, 0), ticks, 1, placed, broken, age, 0);
    }

    @Test void hotspotsWeighPresenceByFreshness() {
        var profile = new SpatialProfile(List.of(cell(0, 6000, 0, 0, 70_000), cell(1, 1200, 0, 0, 0),
                cell(2, 100, 0, 0, 10)), List.of());
        var hotspots = profile.hotspots(3);
        assertEquals(chunk(1, 0), hotspots.get(0).cell().chunk(), "recent presence outranks stale presence");
        assertEquals(1, hotspots.get(0).score(), 1e-9);
        assertTrue(hotspots.get(1).score() < 1);
        assertThrows(IllegalArgumentException.class, () -> profile.hotspots(0));
    }

    @Test void corridorsCountAdjacentTransitions() {
        var visits = new java.util.ArrayList<SpatialProfile.Visit>();
        for (int i = 0; i < 4; i++) {
            visits.add(new SpatialProfile.Visit(Level.OVERWORLD, chunk(0, 0), i * 10));
            visits.add(new SpatialProfile.Visit(Level.OVERWORLD, chunk(1, 0), i * 10 + 5));
        }
        visits.add(new SpatialProfile.Visit(Level.OVERWORLD, chunk(50, 50), 100));
        var corridors = new SpatialProfile(List.of(), visits).corridors(2, 4);
        assertEquals(1, corridors.size(), "teleports are not corridors");
        assertEquals(7, corridors.get(0).traversals());
        assertEquals(1, corridors.get(0).score(), 1e-9);
    }

    @Test void constructionAndAbandonment() {
        var profile = new SpatialProfile(List.of(cell(0, 100, 64, 4, 0), cell(1, 100, 3, 30, 0),
                cell(2, 5000, 0, 0, 80_000), cell(3, 5000, 0, 0, 10)), List.of());
        var built = profile.construction(8, 4);
        assertEquals(1, built.size(), "mining is not construction");
        assertEquals(chunk(0, 0), built.get(0).cell().chunk());
        var abandoned = profile.abandoned(1000, 24_000, 4);
        assertEquals(1, abandoned.size());
        assertEquals(chunk(2, 0), abandoned.get(0).cell().chunk());
        assertEquals(1, abandoned.get(0).score(), 1e-9);
    }

    @Test void tacticalGeometryIsDeterministicAndBounded() {
        var center = new Vec3(10, 64, 10);
        var a = Tactics.searchPoints(center, 8, 12, 42);
        assertEquals(a, Tactics.searchPoints(center, 8, 12, 42));
        assertNotEquals(a, Tactics.searchPoints(center, 8, 12, 43));
        for (var point : a) {
            assertTrue(point.distanceTo(center) <= 8 + 1e-9);
        }
        var away = Tactics.away(new Vec3(0, 64, 0), new Vec3(-3, 64, 0), 5);
        assertEquals(5, away.x, 1e-9);
        var flank = Tactics.flankPoint(Vec3.ZERO, new Vec3(10, 0, 0), 4, 90);
        assertEquals(0, flank.x, 1e-9);
        assertEquals(4, flank.z, 1e-9);
        assertNull(Tactics.band(new Vec3(5, 0, 0), Vec3.ZERO, 4, 6));
        assertEquals(5, Tactics.band(new Vec3(1, 0, 0), Vec3.ZERO, 4, 6).x, 1e-9);
        assertEquals(5, Tactics.band(new Vec3(20, 0, 0), Vec3.ZERO, 4, 6).x, 1e-9);
        assertThrows(IllegalArgumentException.class, () -> Tactics.searchPoints(center, 8, 33, 0));
    }
}
