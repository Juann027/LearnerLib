package dev.chunkobservatory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import dev.chunkobservatory.api.ActivityMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

/**
 * Sparse decaying activity per chunk for one dimension. Owned by the server thread. Presence is
 * credited in 20-tick steps per player, so the tick cost is one map update per player every 20
 * ticks. The map holds at most {@link #CAPACITY} chunks; when full, the stalest eighth is evicted.
 */
final class ActivityField implements ActivityMap {
    static final int CAPACITY = 4096;
    static final long HALF_LIFE = 24_000;
    private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();
    private final java.util.function.LongSupplier clock;

    private static final class Cell {
        double presence;
        double edits;
        long tick;
        final int[] visitors = new int[4];
        int visitorCount;

        void decay(long now) {
            if (now > tick) {
                double factor = Math.pow(0.5, (now - tick) / (double) HALF_LIFE);
                presence *= factor;
                edits *= factor;
                tick = now;
            }
        }

        void visitor(int hash) {
            for (int i = 0; i < visitorCount; i++) {
                if (visitors[i] == hash) {
                    return;
                }
            }
            if (visitorCount < visitors.length) {
                visitors[visitorCount++] = hash;
            }
        }
    }

    ActivityField(java.util.function.LongSupplier clock) {
        this.clock = clock;
    }

    void presence(long chunk, int player, int ticks, long now) {
        var cell = cell(chunk, now);
        cell.presence += ticks;
        cell.visitor(player);
    }

    void edit(long chunk, int player, long now) {
        var cell = cell(chunk, now);
        cell.edits += 1;
        cell.visitor(player);
    }

    private Cell cell(long chunk, long now) {
        var cell = cells.get(chunk);
        if (cell == null) {
            if (cells.size() >= CAPACITY) {
                evict();
            }
            cell = new Cell();
            cell.tick = now;
            cells.put(chunk, cell);
        } else {
            cell.decay(now);
        }
        return cell;
    }

    /** Removes the stalest eighth of the map in one pass. */
    private void evict() {
        long[] ticks = new long[cells.size()];
        int i = 0;
        for (var cell : cells.values()) {
            ticks[i++] = cell.tick;
        }
        java.util.Arrays.sort(ticks);
        long cutoff = ticks[Math.max(0, ticks.length / 8 - 1)];
        cells.values().removeIf(cell -> cell.tick <= cutoff);
    }

    private Heat heat(long chunk, Cell cell, long now) {
        double factor = now > cell.tick ? Math.pow(0.5, (now - cell.tick) / (double) HALF_LIFE) : 1;
        return new Heat(chunk, cell.presence * factor, cell.edits * factor, cell.visitorCount, Math.max(0, now - cell.tick));
    }

    @Override public Heat heat(ChunkPos chunk) {
        var cell = cells.get(chunk.toLong());
        return cell == null ? null : heat(chunk.toLong(), cell, clock.getAsLong());
    }

    @Override public List<Heat> hotspots(ChunkPos center, int radius, int limit) {
        var result = within(center, radius, Double.MAX_VALUE, limit);
        result.sort(Comparator.comparingDouble(Heat::presence).thenComparingDouble(Heat::edits).reversed());
        return List.copyOf(result.subList(0, Math.min(limit, result.size())));
    }

    @Override public List<Heat> quiet(ChunkPos center, int radius, double threshold, int limit) {
        var result = within(center, radius, threshold, limit);
        result.sort(Comparator.comparingDouble(Heat::activity));
        return List.copyOf(result.subList(0, Math.min(limit, result.size())));
    }

    private ArrayList<Heat> within(ChunkPos center, int radius, double threshold, int limit) {
        if (radius < 0 || radius > 64 || limit < 1 || limit > 256) {
            throw new IllegalArgumentException("Radius must be 0-64 chunks and limit 1-256");
        }
        long now = clock.getAsLong();
        var result = new ArrayList<Heat>();
        long area = (2L * radius + 1) * (2L * radius + 1);
        if (area < cells.size()) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    long key = ChunkPos.asLong(center.x + dx, center.z + dz);
                    var cell = cells.get(key);
                    if (cell != null) {
                        add(result, key, cell, now, threshold);
                    }
                }
            }
        } else {
            for (var entry : cells.long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                if (Math.abs(ChunkPos.getX(key) - center.x) <= radius && Math.abs(ChunkPos.getZ(key) - center.z) <= radius) {
                    add(result, key, entry.getValue(), now, threshold);
                }
            }
        }
        return result;
    }

    private void add(List<Heat> result, long key, Cell cell, long now, double threshold) {
        var heat = heat(key, cell, now);
        if (threshold == Double.MAX_VALUE ? heat.presence() + heat.edits() > 0.5 : heat.activity() < threshold) {
            result.add(heat);
        }
    }

    @Override public int size() {
        return cells.size();
    }
}
