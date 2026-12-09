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
