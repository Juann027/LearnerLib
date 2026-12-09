package dev.chunkobservatory.api;

import java.util.Objects;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.neoforged.fml.ModList;
import software.bernie.geckolib.animatable.GeoEntity;

/** Optional server-side dispatch for GeckoLib 4 triggerable entity animations. */
public final class GeckoAnimation {
    private GeckoAnimation() {}

    /**
     * Dispatches a trigger to a GeoEntity. A true return indicates dispatch. The consuming mod
     * registers the controller and animation names and owns the client model and assets.
     */
    public static boolean trigger(Mob mob, String controller, String animation) {
        Objects.requireNonNull(mob);
        if (Objects.requireNonNull(controller).isBlank() || Objects.requireNonNull(animation).isBlank()) {
            throw new IllegalArgumentException("Controller and animation must be named");
        }
        if (!(mob.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) {
            throw new IllegalStateException("Animation must be triggered from the owning server thread");
        }
        if (!ModList.get().isLoaded("geckolib")) {
            return false;
        }
        return Bridge.trigger(mob, controller, animation);
    }

    // Kept in a separate class so the main entry point also works with GeckoLib absent.
    private static final class Bridge {
        static boolean trigger(Mob mob, String controller, String animation) {
            if (mob instanceof GeoEntity entity) {
                entity.triggerAnim(controller, animation);
                return true;
            }
            return false;
        }
    }
}
