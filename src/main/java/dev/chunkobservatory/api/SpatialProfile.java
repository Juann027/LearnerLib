package dev.chunkobservatory.api;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;

/** Recent server telemetry. Use this explicitly for directors or administrative integrations. */
public record SpatialProfile(List<Cell> cells, List<Visit> route) {
    public static final SpatialProfile EMPTY = new SpatialProfile(List.of(), List.of());

    public SpatialProfile {
        cells = List.copyOf(cells);
        route = List.copyOf(route);
    }

    public record Cell(ResourceKey<Level> dimension, long chunk, long ticks, int arrivals,
                       long placed, long broken, long age, double residenceConfidence) {}
    public record Visit(ResourceKey<Level> dimension, long chunk, long tick) {}

    /** Connected, recently occupied chunks containing the most likely residence. */
    public List<Cell> territory(long minimumTicks) {
        if (minimumTicks < 1) {
            throw new IllegalArgumentException("Minimum presence must be positive");
        }
        var seed = likelyResidence();
        if (seed == null || seed.ticks() < minimumTicks) {
            return List.of();
        }
        var candidates = new HashMap<Long, Cell>();
        for (var cell : cells) {
            if (cell.dimension().equals(seed.dimension()) && cell.ticks() >= minimumTicks) {
                candidates.put(cell.chunk(), cell);
            }
        }
        var result = new ArrayList<Cell>();
        var queue = new ArrayDeque<Cell>();
        queue.add(seed);
        candidates.remove(seed.chunk());
        while (!queue.isEmpty()) {
            var cell = queue.removeFirst();
            result.add(cell);
            int x = ChunkPos.getX(cell.chunk());
            int z = ChunkPos.getZ(cell.chunk());
            visit(candidates, queue, ChunkPos.asLong(x + 1, z));
            visit(candidates, queue, ChunkPos.asLong(x - 1, z));
            visit(candidates, queue, ChunkPos.asLong(x, z + 1));
            visit(candidates, queue, ChunkPos.asLong(x, z - 1));
        }
        return List.copyOf(result);
    }

    private static void visit(HashMap<Long, Cell> candidates, ArrayDeque<Cell> queue, long chunk) {
        var cell = candidates.remove(chunk);
        if (cell != null) {
            queue.addLast(cell);
        }
    }

    public Cell likelyResidence() {
        Cell best = null;
        for (var cell : cells) {
            if (cell.residenceConfidence() >= 0.5
                    && (best == null || cell.residenceConfidence() > best.residenceConfidence())) {
                best = cell;
            }
        }
        return best;
    }
}
