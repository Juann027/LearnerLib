package dev.chunkobservatory.example;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.entity.monster.Zombie;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Manual play test of {@link AdaptiveExamples#intruder} against a real player (development only).
 * Enabled by {@code -Dexamplemod.playtest=true} (see {@code examples/playtest.gradle}); the automatic
 * arenas then stay off. Zombies summoned with the tag {@code examplemod_intruder} lose their vanilla
 * goals and run the intruder program, so what you see is the library's behaviour alone (it does not
 * attack: attacking is left to the consuming mod).
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class IntruderPlaytest {
    static final boolean ENABLED = Boolean.getBoolean("examplemod.playtest");
    static final String TAG = "examplemod_intruder";
    private static final List<Zombie> PENDING = new ArrayList<>();

    private IntruderPlaytest() {}

    @SubscribeEvent
    public static void join(EntityJoinLevelEvent event) {
        if (ENABLED && !event.getLevel().isClientSide() && event.getEntity() instanceof Zombie zombie
                && zombie.getTags().contains(TAG)) {
            PENDING.add(zombie);
        }
    }

    @SubscribeEvent
    public static void post(ServerTickEvent.Post event) {
        if (!ENABLED || PENDING.isEmpty()) {
            return;
        }
        for (var zombie : List.copyOf(PENDING)) {
            if (zombie.isAlive() && zombie.level().getEntity(zombie.getId()) == zombie) {
                zombie.goalSelector.removeAllGoals(goal -> true);
                zombie.targetSelector.removeAllGoals(goal -> true);
                zombie.setPersistenceRequired();
                AdaptiveExamples.intruder(zombie);
                System.out.println("OBS_PLAYTEST intruder attached " + zombie.getUUID());
            }
        }
        PENDING.clear();
    }
}
