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

    /**
     * A chunk boundary crossed repeatedly in the recent route (since 2.2.0). {@code score} is the
     * share of recent transitions that used this boundary in either direction.
     */
    public record Corridor(ResourceKey<Level> dimension, long from, long to, int traversals, double score) {}

    /** A scored interpretation of a recent cell (since 2.2.0). Scores are in [0, 1]. */
    public record Area(Cell cell, double score) {}

    /**
     * Most occupied recent cells (since 2.2.0): presence weighted by freshness, so a chunk visited
     * for hours yesterday can rank below one visited for minutes now. Score 1 is the top cell.
     */
    public List<Area> hotspots(int limit) {
        checkLimit(limit);
        double best = 0;
        for (var cell : cells) {
            best = Math.max(best, weight(cell));
        }
        if (best <= 0) {
            return List.of();
        }
        var result = new ArrayList<Area>();
        for (var cell : cells) {
            double weight = weight(cell);
            if (weight > 0) {
                result.add(new Area(cell, weight / best));
            }
        }
        return top(result, limit);
    }

    private static double weight(Cell cell) {
        return cell.ticks() * Math.max(0, 1 - cell.age() / 72_000.0);
    }

    /**
     * Chunk boundaries crossed at least {@code minimum} times in the recent route (since 2.2.0):
     * probable travel corridors. Transitions between non-adjacent chunks (teleports) are ignored.
     */
    public List<Corridor> corridors(int minimum, int limit) {
        checkLimit(limit);
        if (minimum < 1) {
            throw new IllegalArgumentException("Minimum traversals must be positive");
        }
        var counts = new java.util.LinkedHashMap<List<Object>, int[]>();
        int transitions = 0;
        for (int i = 1; i < route.size(); i++) {
            var a = route.get(i - 1);
            var b = route.get(i);
            if (!a.dimension().equals(b.dimension())) {
                continue;
            }
            int dx = Math.abs(ChunkPos.getX(a.chunk()) - ChunkPos.getX(b.chunk()));
            int dz = Math.abs(ChunkPos.getZ(a.chunk()) - ChunkPos.getZ(b.chunk()));
            if (dx + dz != 1) {
                continue;
            }
            transitions++;
            long low = Math.min(a.chunk(), b.chunk());
            long high = Math.max(a.chunk(), b.chunk());
            counts.computeIfAbsent(List.of(a.dimension(), low, high), key -> new int[1])[0]++;
        }
        var result = new ArrayList<Corridor>();
        for (var entry : counts.entrySet()) {
            int count = entry.getValue()[0];
            if (count >= minimum) {
                @SuppressWarnings("unchecked")
                var dimension = (ResourceKey<Level>) entry.getKey().get(0);
                result.add(new Corridor(dimension, (Long) entry.getKey().get(1), (Long) entry.getKey().get(2), count,
                        count / (double) transitions));
            }
        }
        result.sort(java.util.Comparator.comparingInt(Corridor::traversals).reversed());
        return List.copyOf(result.subList(0, Math.min(limit, result.size())));
    }

    /**
     * Cells with substantial construction (since 2.2.0): at least {@code minimumPlaced} placements and
     * more placements than breaks. Score grows with the placement share and the count.
     */
    public List<Area> construction(int minimumPlaced, int limit) {
        checkLimit(limit);
        var result = new ArrayList<Area>();
        for (var cell : cells) {
            if (cell.placed() >= Math.max(1, minimumPlaced) && cell.placed() > cell.broken()) {
                double share = cell.placed() / (double) (cell.placed() + cell.broken());
                result.add(new Area(cell, share * (1 - Math.exp(-cell.placed() / 32.0))));
            }
        }
        return top(result, limit);
    }

    /**
     * Cells with a meaningful history that have not been visited for at least {@code minimumAge}
     * ticks (since 2.2.0): candidates for low-activity or abandoned areas. Score grows with age.
     */
    public List<Area> abandoned(long minimumTicks, long minimumAge, int limit) {
        checkLimit(limit);
        var result = new ArrayList<Area>();
        for (var cell : cells) {
            if (cell.ticks() >= minimumTicks && cell.age() >= minimumAge) {
                result.add(new Area(cell, Math.min(1, cell.age() / 72_000.0)));
            }
        }
        return top(result, limit);
    }

    /**
     * Territory cells around the likely residence with a score per cell (since 2.2.0): the residence
     * confidence scaled by the cell's share of the territory's presence. Empty when there is no
     * residence hypothesis.
     */
    public List<Area> territoryCandidates(long minimumTicks) {
        var cells = territory(minimumTicks);
        var seed = likelyResidence();
        if (cells.isEmpty() || seed == null) {
            return List.of();
        }
        long total = cells.stream().mapToLong(Cell::ticks).sum();
        var result = new ArrayList<Area>();
        for (var cell : cells) {
            result.add(new Area(cell, seed.residenceConfidence() * Math.min(1, 4.0 * cell.ticks() / Math.max(1, total))));
        }
        return top(result, cells.size());
    }

    private static List<Area> top(ArrayList<Area> areas, int limit) {
        areas.sort(java.util.Comparator.comparingDouble(Area::score).reversed());
        return List.copyOf(areas.subList(0, Math.min(limit, areas.size())));
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > 256) {
            throw new IllegalArgumentException("Limit must be 1-256");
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
