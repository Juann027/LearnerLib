package dev.chunkobservatory.api;

import java.util.List;

import net.minecraft.world.level.ChunkPos;

/**
 * Recent, decaying player activity per chunk of one dimension, aggregated over all players
 * (since 2.2.0). This is server telemetry for the consumer mod: it is not given to agents
 * automatically. A mod that wants a creature to act on it must decide what the creature may
 * plausibly sense (scent, noise, tracks) and copy that into the creature's {@link SpatialMemory}
 * with {@link SpatialMemory.Source#PROVIDED}.
 *
 * <p>Values are interpretations of telemetry, not facts: presence near a chunk is not proof of a
 * residence. Read on the server thread. The map is bounded and never loads chunks or touches disk.
 */
public interface ActivityMap {
    /**
     * Decayed presence ticks and block edits of a chunk, the number of distinct players seen there
     * (up to 4) and the age of the last observation.
     */
    record Heat(long chunk, double presence, double edits, int visitors, long age) {
        /** 0 to 1; about 0.63 after five minutes of recent presence. */
        public double activity() {
            return 1 - Math.exp(-presence / 6000.0);
        }

        /** 0 to 1; about 0.63 after 32 recent block placements or breaks. */
        public double construction() {
            return 1 - Math.exp(-edits / 32.0);
        }

        public ChunkPos pos() {
            return new ChunkPos(chunk);
        }
    }

    /** Heat of one chunk, or null when nothing recent is recorded. */
    Heat heat(ChunkPos chunk);

    /** The most active recorded chunks within {@code radius} chunks, strongest first. */
    List<Heat> hotspots(ChunkPos center, int radius, int limit);

    /**
     * Recorded chunks within the radius whose activity has decayed below {@code threshold}: places
     * that used to see players and are now quiet or abandoned.
     */
    List<Heat> quiet(ChunkPos center, int radius, double threshold, int limit);

    int size();
}
