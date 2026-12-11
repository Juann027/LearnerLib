package dev.chunkobservatory;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

/** Developer-level activity field: decay, bounds and query ordering. */
class ActivityFieldTest {
    @Test void presenceDecaysWithHalfLife() {
        long[] now = {0};
        var field = new ActivityField(() -> now[0]);
        field.presence(ChunkPos.asLong(0, 0), 1, 1000, 0);
        assertEquals(1000, field.heat(new ChunkPos(0, 0)).presence(), 1e-9);
        now[0] = ActivityField.HALF_LIFE;
        assertEquals(500, field.heat(new ChunkPos(0, 0)).presence(), 1e-6);
        assertNull(field.heat(new ChunkPos(5, 5)), "unseen chunks have no heat");
    }

    @Test void fieldIsBounded() {
        var field = new ActivityField(() -> 10_000);
        for (int i = 0; i < ActivityField.CAPACITY * 3; i++) {
            field.presence(ChunkPos.asLong(i, 0), 1, 20, i);
        }
        assertTrue(field.size() <= ActivityField.CAPACITY);
        assertNotNull(field.heat(new ChunkPos(ActivityField.CAPACITY * 3 - 1, 0)), "newest cells survive eviction");
    }

    @Test void hotspotsAndQuietAreasAreOrderedAndLimited() {
        var field = new ActivityField(() -> 0);
        field.presence(ChunkPos.asLong(0, 0), 1, 6000, 0);
        field.presence(ChunkPos.asLong(1, 0), 2, 600, 0);
        field.presence(ChunkPos.asLong(1, 0), 3, 600, 0);
        for (int i = 0; i < 40; i++) {
            field.edit(ChunkPos.asLong(2, 0), 1, 0);
        }
        field.presence(ChunkPos.asLong(30, 0), 1, 6000, 0);
        var hot = field.hotspots(new ChunkPos(0, 0), 4, 2);
        assertEquals(2, hot.size());
        assertEquals(new ChunkPos(0, 0), hot.get(0).pos());
        assertEquals(2, field.heat(new ChunkPos(1, 0)).visitors());
        assertTrue(field.heat(new ChunkPos(2, 0)).construction() > 0.7);
        var quiet = field.quiet(new ChunkPos(0, 0), 4, 0.2, 8);
        assertTrue(quiet.stream().noneMatch(heat -> heat.pos().equals(new ChunkPos(0, 0))));
        assertThrows(IllegalArgumentException.class, () -> field.hotspots(new ChunkPos(0, 0), 65, 1));
    }
}
