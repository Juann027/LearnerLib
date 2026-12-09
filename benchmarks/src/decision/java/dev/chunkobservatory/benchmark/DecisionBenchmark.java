package dev.chunkobservatory.benchmark;

import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Predicate;

import dev.chunkobservatory.api.Cognition;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.tslat.smartbrainlib.api.core.behaviour.ExtendedBehaviour;
import net.tslat.smartbrainlib.api.core.behaviour.FirstApplicableBehaviour;
import net.tslat.smartbrainlib.api.core.behaviour.custom.misc.CustomBehaviour;

@EventBusSubscriber(modid = "chunkobservatory")
public final class DecisionBenchmark {
    private static final int SAMPLES = 65_536;
    private static final int WARMUP = 8;
    private static final int ROUNDS = 12;
    private static final int[] stimuli = new int[SAMPLES];
    private static final int[] expected = new int[SAMPLES];
    private static int stimulus;
    private static int selected;

    private static Cognition.Action<Pig> choice(Predicate<Pig> test, int action) {
        return Cognition.when(test, pig -> {
            selected = action;
            return Cognition.Status.SUCCESS;
        });
    }

    private static ExtendedBehaviour<Pig> behaviour(Predicate<Pig> test, int action) {
        return new CustomBehaviour<Pig>(pig -> selected = action).startCondition(test);
    }

    @SubscribeEvent
    public static void run(ServerStartedEvent event) {
        var server = event.getServer();
        var level = server.overworld();
        var pig = EntityType.PIG.create(level);
        var random = new Random(731042L);
        for (int i = 0; i < SAMPLES; i++) {
            int flags = random.nextInt(8);
            stimuli[i] = flags;
            expected[i] = (flags & 1) != 0 ? 1 : (flags & 2) != 0 ? 2 : (flags & 4) != 0 ? 3 : 4;
        }
        Predicate<Pig> danger = entity -> (stimulus & 1) != 0;
        Predicate<Pig> ownerFar = entity -> (stimulus & 2) != 0;
        Predicate<Pig> clue = entity -> (stimulus & 4) != 0;
        Predicate<Pig> patrol = entity -> true;
        var observatory = Cognition.selector(List.of(choice(danger, 1), choice(ownerFar, 2),
                choice(clue, 3), choice(patrol, 4)));
        var smartBrain = new FirstApplicableBehaviour<Pig>(behaviour(danger, 1), behaviour(ownerFar, 2),
                behaviour(clue, 3), behaviour(patrol, 4));
        System.out.println("OBS_DECISION round,engine,decisions,correct,ns_per_decision");
        for (int round = 0; round < WARMUP + ROUNDS; round++) {
            for (int order = 0; order < 2; order++) {
                boolean smart = (round + order) % 2 == 0;
                int correct = 0;
                long start = System.nanoTime();
                for (int i = 0; i < SAMPLES; i++) {
                    stimulus = stimuli[i];
                    selected = 0;
                    if (smart) {
                        long tick = 1L + (long) round * SAMPLES + i;
                        smartBrain.tryStart(level, pig, tick);
                        smartBrain.doStop(level, pig, tick);
                    } else {
                        observatory.tick(pig);
                        observatory.stop(pig);
                    }
                    if (selected == expected[i]) correct++;
                }
                long elapsed = System.nanoTime() - start;
                if (correct != SAMPLES) throw new AssertionError("Incorrect decisions: " + (SAMPLES - correct));
                if (round >= WARMUP) {
                    System.out.printf(Locale.ROOT, "OBS_DECISION %d,%s,%d,%d,%.2f%n", round - WARMUP + 1,
                            smart ? "SMARTBRAINLIB" : "OBSERVATORY", SAMPLES, correct, (double) elapsed / SAMPLES);
                }
            }
        }
        server.halt(false);
    }
}
