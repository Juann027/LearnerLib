package dev.chunkobservatory;

import dev.chunkobservatory.api.Adaptation;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.SpatialMemory;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.common.util.INBTSerializable;

/**
 * Persistent agent memory. Format: {@code program}, {@code dimension}, {@code observations} (since
 * 2.0) and, since 2.2.0, the optional lists {@code places} and {@code adaptation}. Readers of older
 * versions ignore the new lists; the tag is still omitted when everything is empty.
 */
final class StoredMemory implements INBTSerializable<CompoundTag> {
    static final int PLACES = 64;
    private final Mob mob;
    private CompoundTag saved;
    private Evidence live;
    private SpatialMemory places;
    private Adaptation adaptation;
    private CompoundTag pending;
    private String id;
    private String dimension;

    StoredMemory(Mob mob) {
        this.mob = mob;
    }

    Evidence acquire(ResourceLocation key, long now) {
        String level = mob.level().dimension().location().toString();
        if (live != null && key.toString().equals(id) && level.equals(dimension)) {
            return live;
        }
        id = key.toString();
        dimension = level;
        boolean match = saved != null && id.equals(saved.getString("program")) && level.equals(saved.getString("dimension"));
        live = match ? Evidence.load(saved.getList("observations", Tag.TAG_COMPOUND), now) : new Evidence();
        pending = match ? saved : null;
        places = null;
        adaptation = null;
        saved = null;
        return live;
    }

    /** The persisted spatial memory of the acquired program, created on first use. */
    SpatialMemory places(long now) {
        if (places == null) {
            places = pending != null && pending.contains("places", Tag.TAG_LIST)
                    ? SpatialMemory.load(pending.getList("places", Tag.TAG_COMPOUND), now, PLACES)
                    : new SpatialMemory(PLACES);
        }
        return places;
    }

    /** The persisted adaptation of the acquired program, created on first use. */
    Adaptation adaptation() {
        if (adaptation == null) {
            adaptation = pending != null && pending.contains("adaptation", Tag.TAG_LIST)
                    ? Adaptation.load(pending.getList("adaptation", Tag.TAG_COMPOUND), Adaptation.Settings.DEFAULT)
                    : new Adaptation(Adaptation.Settings.DEFAULT);
        }
        return adaptation;
    }

    @Override public CompoundTag serializeNBT(HolderLookup.Provider provider) {
        if (live == null) {
            return saved;
        }
        long now = mob.level().getGameTime();
        var observations = live.save(now);
        var tag = new CompoundTag();
        if (places != null) {
            var list = places.save(now);
            if (!list.isEmpty()) {
                tag.put("places", list);
            }
        } else if (pending != null && pending.contains("places", Tag.TAG_LIST)) {
            tag.put("places", pending.getList("places", Tag.TAG_COMPOUND).copy());
        }
        if (adaptation != null) {
            var list = adaptation.save(now);
            if (!list.isEmpty()) {
                tag.put("adaptation", list);
            }
        } else if (pending != null && pending.contains("adaptation", Tag.TAG_LIST)) {
            tag.put("adaptation", pending.getList("adaptation", Tag.TAG_COMPOUND).copy());
        }
        if (observations.isEmpty() && tag.isEmpty()) {
            return null;
        }
        tag.putString("program", id);
        tag.putString("dimension", dimension);
        tag.put("observations", observations);
        return tag;
    }

    @Override public void deserializeNBT(HolderLookup.Provider provider, CompoundTag data) {
        saved = data;
    }
}
