package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/**
 * Sparse, bounded memory of places for one agent (since 2.2.0). Each entry is a single position
 * with a kind, dimension, source, certainty, age and lifetime; confidence decays linearly to zero
 * over the lifetime and expired entries are dropped. Nearby entries of the same kind merge and
 * reinforce instead of accumulating, so memory stays proportional to what the agent actually
 * experienced. No entity references are retained: subjects are UUIDs.
 *
 * <p>Instances are confined to the owning server thread. The memory never reads the world; it only
 * records what callers report, so a creature cannot "know" places it was never told about.
 */
public final class SpatialMemory {
    /** What a remembered place means to the agent. */
    public enum Kind {
        VISITED, LAST_KNOWN_TARGET, FREQUENT_ROUTE, DANGER, NAVIGATION_FAILURE, SAFE, RESOURCE, SHELTER, FOOD,
        PLAYER_ACTIVITY, ENCOUNTER, SEARCHED, CUSTOM
    }

    /**
     * How the agent obtained the entry. PERCEIVED comes from its own senses, INFERRED from reasoning
     * over perceptions, PREDICTED from extrapolation, SHARED from a group member, LEARNED from
     * outcomes of its own actions, PROVIDED from data the consumer mod explicitly granted.
     */
    public enum Source { PERCEIVED, INFERRED, PREDICTED, SHARED, LEARNED, PROVIDED }

    public record Place(Kind kind, ResourceKey<Level> dimension, BlockPos pos, UUID subject, Source source,
                        double certainty, long tick, int lifetime, int reinforcements) {
        public Place {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(source);
            pos = pos.immutable();
            if (!Double.isFinite(certainty) || certainty <= 0 || certainty > 1 || lifetime < 1 || lifetime > MAX_LIFETIME
                    || reinforcements < 0) {
                throw new IllegalArgumentException("Invalid remembered place");
            }
        }

        /** Linear decay from the certainty at {@code tick} to zero at the end of the lifetime. */
        public double confidence(long now) {
            long age = now - tick;
            return age < 0 || age >= lifetime ? 0 : certainty * (1 - age / (double) lifetime);
        }

        public long age(long now) {
            return Math.max(0, now - tick);
        }
    }

    /** One in-game week at 20 TPS. */
    public static final int MAX_LIFETIME = 168_000;
    public static final int MAX_CAPACITY = 256;
    private final int capacity;
    private final ArrayList<Place> places = new ArrayList<>();

    public SpatialMemory(int capacity) {
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("Memory capacity must be between 1 and " + MAX_CAPACITY);
        }
        this.capacity = capacity;
    }

    public int capacity() {
        return capacity;
    }

    public int size() {
        return places.size();
    }

    public Place remember(Kind kind, ResourceKey<Level> dimension, BlockPos pos, Source source, double certainty,
                          long now, int lifetime) {
        return remember(kind, dimension, pos, null, source, certainty, now, lifetime);
    }

    /**
     * Records a place. An entry of the same kind, dimension and subject within the merge radius
     * (two blocks; any distance for LAST_KNOWN_TARGET with a subject) is replaced by a reinforced one:
     * certainties combine as independent evidence, the newest position and tick win and the longer
     * lifetime is kept. When full, the entry with the lowest current confidence is evicted.
     */
    public Place remember(Kind kind, ResourceKey<Level> dimension, BlockPos pos, UUID subject, Source source,
                          double certainty, long now, int lifetime) {
        var fresh = new Place(kind, dimension, pos, subject, source, certainty, now, lifetime, 0);
        for (int i = 0; i < places.size(); i++) {
            var old = places.get(i);
            if (old.kind() != kind || !old.dimension().equals(dimension) || !Objects.equals(old.subject(), subject)) {
                continue;
            }
            boolean sameTarget = kind == Kind.LAST_KNOWN_TARGET && subject != null;
            if (sameTarget || old.pos().distManhattan(pos) <= 2) {
                if (old.tick() > now) {
                    return old;
                }
                double previous = old.confidence(now);
                double combined = Math.min(1, 1 - (1 - previous) * (1 - certainty));
                var merged = new Place(kind, dimension, pos, subject, strongerSource(old.source(), source),
                        Math.max(certainty, combined), now, Math.max(lifetime, remainingLifetime(old, now)),
                        Math.min(1_000_000, old.reinforcements() + 1));
                places.set(i, merged);
                return merged;
            }
        }
        if (places.size() >= capacity) {
            int weakest = 0;
            double lowest = Double.MAX_VALUE;
            for (int i = 0; i < places.size(); i++) {
                double value = places.get(i).confidence(now);
                if (value < lowest) {
                    lowest = value;
                    weakest = i;
                }
            }
            places.remove(weakest);
        }
        places.add(fresh);
        return fresh;
    }

    private static int remainingLifetime(Place place, long now) {
        return (int) Math.clamp(place.lifetime() - place.age(now), 1, MAX_LIFETIME);
    }

    /** Direct perception outranks inference, which outranks prediction and second-hand data. */
    private static Source strongerSource(Source a, Source b) {
        return a.ordinal() <= b.ordinal() ? a : b;
    }

    /** Live entries of a kind in a dimension, strongest first. */
    public List<Place> recall(Kind kind, ResourceKey<Level> dimension, long now) {
        var result = new ArrayList<Place>();
        for (var place : places) {
            if (place.kind() == kind && place.dimension().equals(dimension) && place.confidence(now) > 0) {
                result.add(place);
            }
        }
        result.sort(Comparator.comparingDouble((Place place) -> place.confidence(now)).reversed());
        return result;
    }

    /**
     * A group of remembered places of one kind in one cell of a coarse grid (since 2.3.0-dev): its
     * confidence-weighted center, the summed confidence, how many entries it holds and the most direct
     * source among them. Agents can read their own hotspots, danger zones, territory (VISITED) or
     * interest areas from it.
     */
    public record Cluster(Kind kind, BlockPos center, double weight, int places, Source source) {}

    /**
     * Groups the live places of a kind into cells of {@code cell} blocks, strongest first, at most
     * {@code limit} (since 2.3.0-dev). With {@code ownOnly}, SHARED and PROVIDED entries are left out, so
     * the result is what this agent perceived, inferred or learned itself rather than what it was told.
     * Bounded by the memory's capacity; nothing outside the memory is read.
     */
    public List<Cluster> clusters(Kind kind, ResourceKey<Level> dimension, int cell, long now, int limit, boolean ownOnly) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(dimension);
        if (cell < 1 || cell > 256 || limit < 1 || limit > MAX_CAPACITY) {
            throw new IllegalArgumentException("Invalid cluster query");
        }
        var cells = new java.util.LinkedHashMap<Long, double[]>();
        var sources = new java.util.HashMap<Long, Source>();
        for (var place : places) {
            double confidence = place.confidence(now);
            if (place.kind() != kind || !place.dimension().equals(dimension) || confidence <= 0
                    || (ownOnly && (place.source() == Source.SHARED || place.source() == Source.PROVIDED))) {
                continue;
            }
            var pos = place.pos();
            long key = BlockPos.asLong(Math.floorDiv(pos.getX(), cell), Math.floorDiv(pos.getY(), cell),
                    Math.floorDiv(pos.getZ(), cell));
            var sum = cells.computeIfAbsent(key, ignored -> new double[5]);
            sum[0] += pos.getX() * confidence;
            sum[1] += pos.getY() * confidence;
            sum[2] += pos.getZ() * confidence;
            sum[3] += confidence;
            sum[4]++;
            sources.merge(key, place.source(), SpatialMemory::strongerSource);
        }
        var result = new ArrayList<Cluster>();
        for (var entry : cells.entrySet()) {
            var sum = entry.getValue();
            var center = BlockPos.containing(sum[0] / sum[3], sum[1] / sum[3], sum[2] / sum[3]);
            result.add(new Cluster(kind, center, sum[3], (int) sum[4], sources.get(entry.getKey())));
        }
        result.sort(Comparator.comparingDouble(Cluster::weight).reversed());
        return result.size() > limit ? List.copyOf(result.subList(0, limit)) : List.copyOf(result);
    }

    /** The live entry of a kind nearest to a position with at least the given confidence, or null. */
    public Place nearest(Kind kind, ResourceKey<Level> dimension, BlockPos from, long now, double minConfidence) {
        Place best = null;
        long bestDistance = Long.MAX_VALUE;
        for (var place : places) {
            if (place.kind() == kind && place.dimension().equals(dimension) && place.confidence(now) >= minConfidence
                    && place.confidence(now) > 0) {
                long distance = (long) place.pos().distSqr(from);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = place;
                }
            }
        }
        return best;
    }

    /** The last known position of a subject, or null. */
    public Place lastKnown(UUID subject, ResourceKey<Level> dimension, long now) {
        for (var place : places) {
            if (place.kind() == Kind.LAST_KNOWN_TARGET && subject.equals(place.subject())
                    && place.dimension().equals(dimension) && place.confidence(now) > 0) {
                return place;
            }
        }
        return null;
    }

    /**
     * Strongest confidence of a kind around a position, scaled down linearly with distance, from 0
     * at {@code radius} to the full confidence at the position.
     */
    public double near(Kind kind, ResourceKey<Level> dimension, BlockPos pos, double radius, long now) {
        if (!(radius > 0)) {
            throw new IllegalArgumentException("Radius must be positive");
        }
        double best = 0;
        for (var place : places) {
            if (place.kind() != kind || !place.dimension().equals(dimension)) {
                continue;
            }
            double distance = Math.sqrt(place.pos().distSqr(pos));
            if (distance < radius) {
                best = Math.max(best, place.confidence(now) * (1 - distance / radius));
            }
        }
        return best;
    }

    /**
     * Navigation cost from remembered danger and failed routes around a cell, 0 to 64. Use with
     * {@link Movement.Driver#penalty}; it reads only this memory.
     */
    public int penalty(ResourceKey<Level> dimension, BlockPos pos, long now) {
        double danger = near(Kind.DANGER, dimension, pos, 4, now);
        double failure = near(Kind.NAVIGATION_FAILURE, dimension, pos, 2, now);
        return (int) Math.round(Math.min(64, danger * 48 + failure * 24));
    }

    /** A penalty function bound to a dimension and a clock, for {@link Movement.Driver#penalty}. */
    public ToIntFunction<BlockPos> penalties(ResourceKey<Level> dimension, LongSupplier clock) {
        Objects.requireNonNull(dimension);
        Objects.requireNonNull(clock);
        return pos -> places.isEmpty() ? 0 : penalty(dimension, pos, clock.getAsLong());
    }

    public void forget(Kind kind) {
        places.removeIf(place -> place.kind() == kind);
    }

    public void forget(UUID subject) {
        places.removeIf(place -> subject.equals(place.subject()));
    }

    /** Drops expired entries. Returns whether anything was removed. */
    public boolean expire(long now) {
        return places.removeIf(place -> place.confidence(now) <= 0);
    }

    /** Live entries as an immutable snapshot. */
    public List<Place> snapshot(long now) {
        return places.stream().filter(place -> place.confidence(now) > 0).toList();
    }

    public ListTag save(long now) {
        var list = new ListTag();
        for (var place : places) {
            if (place.confidence(now) <= 0) {
                continue;
            }
            var tag = new CompoundTag();
            tag.putString("kind", place.kind().name());
            tag.putString("dimension", place.dimension().location().toString());
            tag.putLong("pos", place.pos().asLong());
            if (place.subject() != null) {
                tag.putUUID("subject", place.subject());
            }
            tag.putString("source", place.source().name());
            tag.putDouble("certainty", place.certainty());
            tag.putLong("tick", place.tick());
            tag.putInt("ttl", place.lifetime());
            tag.putInt("reinforced", place.reinforcements());
            list.add(tag);
        }
        return list;
    }

    /** Restores saved places, skipping malformed or expired entries. */
    public static SpatialMemory load(ListTag list, long now, int capacity) {
        var memory = new SpatialMemory(capacity);
        for (int i = 0; i < list.size() && memory.places.size() < capacity; i++) {
            var tag = list.getCompound(i);
            var dimension = ResourceLocation.tryParse(tag.getString("dimension"));
            if (dimension == null || !tag.contains("pos", Tag.TAG_LONG) || !tag.contains("tick", Tag.TAG_LONG)) {
                continue;
            }
            try {
                var place = new Place(Kind.valueOf(tag.getString("kind")), ResourceKey.create(Registries.DIMENSION, dimension),
                        BlockPos.of(tag.getLong("pos")), tag.hasUUID("subject") ? tag.getUUID("subject") : null,
                        Source.valueOf(tag.getString("source")), tag.getDouble("certainty"), tag.getLong("tick"),
                        tag.getInt("ttl"), Math.max(0, tag.getInt("reinforced")));
                if (place.confidence(now) > 0) {
                    memory.places.add(place);
                }
            } catch (IllegalArgumentException invalid) {
                // Skip one malformed entry and keep the rest.
            }
        }
        return memory;
    }
}
