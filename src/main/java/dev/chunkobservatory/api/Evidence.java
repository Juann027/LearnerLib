package dev.chunkobservatory.api;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.Vec3;

/** A bounded, dimension-local record of observations. Times use the entity level's game clock. */
public final class Evidence {
    public enum Sense { VISION, HEARING, VIBRATION, TRAIL, LIGHT, STRUCTURE, SHARED }
    public record Observation(UUID subject, Sense sense, Vec3 position, Vec3 velocity, long tick,
                              int lifetime, double certainty) {
        public Observation {
            Objects.requireNonNull(subject);
            Objects.requireNonNull(sense);
            if (!finite(position) || !finite(velocity) || !Double.isFinite(certainty) || certainty <= 0
                    || certainty > 1 || lifetime < 1 || lifetime > 72_000) {
                throw new IllegalArgumentException("Invalid observation");
            }
        }

        public double confidence(long now) {
            long age = now - tick;
            return age < 0 || age >= lifetime ? 0 : certainty * (1 - age / (double) lifetime);
        }

        public Vec3 predict(long now) {
            return position.add(velocity.scale(Math.clamp(now - tick, 0, 20)));
        }

        private static boolean finite(Vec3 vector) {
            return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
        }
    }

    /**
     * How an estimate relates to what the agent perceived (since 2.2.0). OBSERVED is a sighting in
     * the current tick; PREDICTED extrapolates an older sighting along its velocity; INFERRED comes
     * from sounds, vibrations or trails; SHARED comes only from group communication.
     */
    public enum Knowledge { OBSERVED, PREDICTED, INFERRED, SHARED }

    /**
     * The agent's best belief about a subject (since 2.2.0), fused from all its live observations.
     * The position comes from the most recent observation (extrapolated for up to 20 ticks when it
     * carries a velocity); confidence combines the senses as independent evidence.
     */
    public record Estimate(UUID subject, Vec3 position, Vec3 observed, Knowledge knowledge, double confidence,
                           long tick, int senses) {}

    private static final int CAPACITY = 32;
    private record Key(UUID subject, Sense sense) {}
    private final LinkedHashMap<Key, Observation> entries = new LinkedHashMap<>();

    public void remember(Observation observation) {
        var key = new Key(observation.subject(), observation.sense());
        var previous = entries.get(key);
        if (previous != null && previous.tick() > observation.tick()) {
            return;
        }
        entries.remove(key);
        entries.put(key, observation);
        if (entries.size() > CAPACITY) {
            entries.pollFirstEntry();
        }
    }

    public Observation last(UUID subject, long now) {
        Observation best = null;
        for (var item : entries.values()) {
            if (item.subject().equals(subject) && item.confidence(now) > 0
                    && (best == null || item.tick() >= best.tick())) {
                best = item;
            }
        }
        return best;
    }

    /** Fused estimate for a subject, or null when nothing about it is live (since 2.2.0). */
    public Estimate estimate(UUID subject, long now) {
        Observation newest = null;
        double doubt = 1;
        int senses = 0;
        for (var item : entries.values()) {
            double confidence = item.subject().equals(subject) ? item.confidence(now) : 0;
            if (confidence <= 0) {
                continue;
            }
            senses++;
            doubt *= 1 - confidence;
            if (newest == null || item.tick() > newest.tick()
                    || (item.tick() == newest.tick() && item.certainty() > newest.certainty())) {
                newest = item;
            }
        }
        if (newest == null) {
            return null;
        }
        Knowledge knowledge = switch (newest.sense()) {
            case VISION -> newest.tick() >= now ? Knowledge.OBSERVED : Knowledge.PREDICTED;
            case SHARED -> Knowledge.SHARED;
            default -> Knowledge.INFERRED;
        };
        Vec3 position = knowledge == Knowledge.PREDICTED ? newest.predict(now) : newest.position();
        return new Estimate(subject, position, newest.position(), knowledge, Math.min(1, 1 - doubt), newest.tick(), senses);
    }

    /**
     * Negative evidence (since 2.3.0-dev): the agent looked at {@code place} and did not perceive the
     * subject there. Every live observation of the subject whose believed position (extrapolated as in
     * {@link #estimate}) lies within {@code radius} loses certainty by {@code factor}; one that drops
     * below 0.05 is forgotten. Observations elsewhere are untouched, so a contradicted lead fades while
     * an independent one keeps its weight. Returns how many observations were weakened or dropped.
     */
    public int refute(UUID subject, Vec3 place, double radius, double factor, long now) {
        Objects.requireNonNull(subject);
        if (!Double.isFinite(radius) || radius < 0 || !Double.isFinite(factor) || factor < 0 || factor >= 1) {
            throw new IllegalArgumentException("Invalid refutation");
        }
        int changed = 0;
        double limit = radius * radius;
        var it = entries.entrySet().iterator();
        var weakened = new java.util.ArrayList<Observation>();
        while (it.hasNext()) {
            var item = it.next().getValue();
            if (!item.subject().equals(subject) || item.confidence(now) <= 0 || item.tick() >= now
                    || item.predict(now).distanceToSqr(place) > limit) {
                continue;
            }
            changed++;
            it.remove();
            double certainty = item.certainty() * factor;
            if (certainty >= 0.05) {
                weakened.add(new Observation(item.subject(), item.sense(), item.position(), item.velocity(),
                        item.tick(), item.lifetime(), certainty));
            }
        }
        for (var item : weakened) {
            entries.put(new Key(item.subject(), item.sense()), item);
        }
        return changed;
    }

    /** Distinct subjects with live observations, most recent first (since 2.2.0). */
    public List<UUID> subjects(long now) {
        var seen = new java.util.LinkedHashSet<UUID>();
        var items = new java.util.ArrayList<>(entries.values());
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).confidence(now) > 0) {
                seen.add(items.get(i).subject());
            }
        }
        return List.copyOf(seen);
    }

    /** Removes everything known about a subject (since 2.2.0). */
    public void forget(UUID subject) {
        entries.keySet().removeIf(key -> key.subject().equals(subject));
    }

    public List<Observation> snapshot(long now) {
        return entries.values().stream().filter(item -> item.confidence(now) > 0).toList();
    }

    public boolean expire(long now) {
        boolean changed = false;
        Iterator<Observation> it = entries.values().iterator();
        while (it.hasNext()) {
            if (it.next().confidence(now) <= 0) {
                it.remove();
                changed = true;
            }
        }
        return changed;
    }

    public ListTag save(long now) {
        var list = new ListTag();
        for (var item : entries.values()) {
            if (item.confidence(now) <= 0) {
                continue;
            }
            var tag = new CompoundTag();
            tag.putUUID("subject", item.subject());
            tag.putString("sense", item.sense().name());
            writeVector(tag, "p", item.position());
            writeVector(tag, "v", item.velocity());
            tag.putLong("tick", item.tick());
            tag.putInt("ttl", item.lifetime());
            tag.putDouble("certainty", item.certainty());
            list.add(tag);
        }
        return list;
    }

    public static Evidence load(ListTag list, long now) {
        var evidence = new Evidence();
        for (int i = 0; i < Math.min(CAPACITY, list.size()); i++) {
            var tag = list.getCompound(i);
            if (!tag.hasUUID("subject") || !tag.contains("tick", Tag.TAG_LONG)) {
                continue;
            }
            try {
                var item = new Observation(tag.getUUID("subject"), Sense.valueOf(tag.getString("sense")),
                        readVector(tag, "p"), readVector(tag, "v"), tag.getLong("tick"), tag.getInt("ttl"),
                        tag.getDouble("certainty"));
                if (item.confidence(now) > 0) {
                    evidence.remember(item);
                }
            } catch (IllegalArgumentException invalid) {
                // Ignore a malformed observation and restore the remaining entries.
            }
        }
        return evidence;
    }

    private static void writeVector(CompoundTag tag, String key, Vec3 value) {
        tag.putDouble(key + "X", value.x);
        tag.putDouble(key + "Y", value.y);
        tag.putDouble(key + "Z", value.z);
    }

    private static Vec3 readVector(CompoundTag tag, String key) {
        return new Vec3(tag.getDouble(key + "X"), tag.getDouble(key + "Y"), tag.getDouble(key + "Z"));
    }
}
