package dev.chunkobservatory;

import java.util.function.Supplier;

import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

final class ObservatoryData {
    private ObservatoryData() {}

    static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, "chunkobservatory");
    static final Supplier<AttachmentType<StoredMemory>> MEMORY = ATTACHMENTS.register("memory",
            () -> AttachmentType.serializable(holder -> new StoredMemory((Mob) holder)).build());
    static final Supplier<AttachmentType<RecentActivity.Profile>> PROFILE = ATTACHMENTS.register("profile",
            () -> AttachmentType.serializable(RecentActivity.Profile::new).copyOnDeath().build());
}
