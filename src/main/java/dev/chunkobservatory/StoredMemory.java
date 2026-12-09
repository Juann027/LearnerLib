package dev.chunkobservatory;

import dev.chunkobservatory.api.Evidence;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.common.util.INBTSerializable;

final class StoredMemory implements INBTSerializable<CompoundTag> {
    private final Mob mob;
    private CompoundTag saved;
    private Evidence live;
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
        live = saved != null && id.equals(saved.getString("program")) && level.equals(saved.getString("dimension"))
                ? Evidence.load(saved.getList("observations", Tag.TAG_COMPOUND), now) : new Evidence();
        saved = null;
        return live;
    }

    @Override public CompoundTag serializeNBT(HolderLookup.Provider provider) {
        if (live == null) {
            return saved;
        }
        var observations = live.save(mob.level().getGameTime());
        if (observations.isEmpty()) {
            return null;
        }
        var tag = new CompoundTag();
        tag.putString("program", id);
        tag.putString("dimension", dimension);
        tag.put("observations", observations);
        return tag;
    }

    @Override public void deserializeNBT(HolderLookup.Provider provider, CompoundTag data) {
        saved = data;
    }
}
