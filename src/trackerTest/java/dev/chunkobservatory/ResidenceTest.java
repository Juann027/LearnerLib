package dev.chunkobservatory;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

final class ResidenceTest {
    private static final ResourceKey<Level> DIMENSION =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("test", "overworld"));

    static void run() {
        var profile = new RecentActivity.Profile();
        var mining = new RecentActivity.Profile();
        for (long start : new long[] {0, 1500, 3000}) {
            stay(profile, start, 801);
            stay(mining, start, 801);
            profile.leave();
            mining.leave();
        }
        profile.edit(DIMENSION, 0, 3800, new Activity(0, 4, 0));
        mining.edit(DIMENSION, 0, 3800, new Activity(0, 4, 32));
        require(RecentActivity.snapshot(profile, 3800).likelyResidence() != null);
        require(RecentActivity.snapshot(mining, 3800).likelyResidence() == null);

        var passing = new RecentActivity.Profile();
        stay(passing, 0, 40);
        passing.sleep(DIMENSION, 0, 39);
        require(RecentActivity.snapshot(passing, 39).likelyResidence() == null);

        var oneStay = new RecentActivity.Profile();
        stay(oneStay, 0, 4000);
        oneStay.edit(DIMENSION, 0, 3999, new Activity(0, 20, 0));
        require(RecentActivity.snapshot(oneStay, 3999).likelyResidence() == null);
        oneStay.sleep(DIMENSION, 0, 3999);
        require(RecentActivity.snapshot(oneStay, 3999).likelyResidence() != null);

        var restored = new RecentActivity.Profile();
        var saved = oneStay.serializeNBT(null);
        restored.deserializeNBT(null, saved);
        require(RecentActivity.snapshot(restored, 4000).likelyResidence() != null);
        require(RecentActivity.snapshot(restored, 80_000).likelyResidence() == null);

        var oldCell = saved.getList("cells", Tag.TAG_COMPOUND).getCompound(0);
        oldCell.remove("longVisits");
        oldCell.remove("lastLongVisit");
        oldCell.remove("lastSleep");
        restored.deserializeNBT(null, saved);
        var legacy = RecentActivity.snapshot(restored, 4000);
        require(legacy.likelyResidence() == null && legacy.cells().getFirst().ticks() == 4000);
        System.out.println("OK: residência por sono, retornos, mineração, expiração e compatibilidade.");
    }

    private static void stay(RecentActivity.Profile profile, long start, int ticks) {
        for (long tick = start; tick < start + ticks; tick++) {
            profile.observe(DIMENSION, 0, tick);
        }
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new AssertionError("A inferência de residência retornou um resultado inesperado");
        }
    }
}
