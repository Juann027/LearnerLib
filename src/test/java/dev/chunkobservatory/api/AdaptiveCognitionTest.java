package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import net.minecraft.world.phys.Vec3;

/** Deliberation (commitment, hysteresis, interrupts, abandonment, explanation) and negative evidence. */
class AdaptiveCognitionTest {
    /** A test context: a clock, per-option scores and per-option scripted results. */
    static final class World {
        long now;
        final Map<String, Double> scores = new HashMap<>();
        final Map<String, Cognition.Status> results = new HashMap<>();
        final Map<String, Integer> stops = new HashMap<>();
    }

    static Deliberation.Option<World> option(String name, boolean urgent) {
        Cognition.Action<World> action = new Cognition.Action<>() {
            @Override public Cognition.Status tick(World world) {
                return world.results.getOrDefault(name, Cognition.Status.RUNNING);
            }

            @Override public void stop(World world) {
                world.stops.merge(name, 1, Integer::sum);
            }
        };
        return new Deliberation.Option<>(name, world -> world.scores.getOrDefault(name, Double.NaN), action, urgent);
    }

    static Deliberation<World> deliberation(Deliberation.Settings settings) {
        return new Deliberation<>(List.of(option("chase", false), option("investigate", false), option("flee", true)),
                settings, world -> world.now);
    }

    @Test void commitmentAndHysteresisPreventOscillation() {
        var world = new World();
        var mind = deliberation(new Deliberation.Settings(0.1, 20, 3, 600, 8));
        world.scores.put("chase", 0.5);
        world.scores.put("investigate", 0.4);
        mind.tick(world);
        assertEquals("chase", mind.active());
        world.now = 5;
        world.scores.put("investigate", 0.9);
        mind.tick(world);
        assertEquals("chase", mind.active(), "a fresh choice is kept during its commitment");
        assertEquals(Deliberation.Reason.COMMITTED, mind.reason());
        world.now = 30;
        world.scores.put("investigate", 0.55);
        mind.tick(world);
        assertEquals("chase", mind.active(), "a challenger within the hysteresis does not switch");
        assertEquals(Deliberation.Reason.KEPT, mind.reason());
        world.scores.put("investigate", 0.7);
        mind.tick(world);
        assertEquals("investigate", mind.active());
        assertEquals(1, world.stops.get("chase"));
        assertEquals(2, mind.explain(world.now).switches());
    }

    @Test void urgentOptionsInterruptCommitment() {
        var world = new World();
        var mind = deliberation(Deliberation.Settings.DEFAULT);
        world.scores.put("chase", 0.5);
        mind.tick(world);
        world.now = 2;
        world.scores.put("flee", 0.6);
        mind.tick(world);
        assertEquals("flee", mind.active());
        assertEquals(Deliberation.Reason.INTERRUPT, mind.reason());
        var last = mind.explain(world.now).decisions().getLast();
        assertEquals("flee", last.chosen());
        assertEquals("chase", last.previous());
    }

    @Test void repeatedFailuresAbandonAnOptionForACooldown() {
        var world = new World();
        var mind = deliberation(new Deliberation.Settings(0.1, 0, 2, 100, 8));
        world.scores.put("chase", 0.8);
        world.scores.put("investigate", 0.3);
        world.results.put("chase", Cognition.Status.FAILURE);
        assertEquals(Cognition.Status.FAILURE, mind.tick(world));
        assertEquals(Deliberation.Reason.FAILED, mind.reason());
        world.now = 1;
        mind.tick(world);
        assertEquals(Deliberation.Reason.ABANDONED, mind.reason());
        world.now = 2;
        mind.tick(world);
        assertEquals("investigate", mind.active(), "the failing strategy is set aside");
        var explanation = mind.explain(world.now);
        assertEquals(101L, explanation.abandoned().get("chase"));
        assertTrue(Double.isNaN(explanation.scores().get("chase")));
        assertTrue(mind.describe(world.now).contains("chase abandoned until 101"), mind.describe(world.now));
        world.now = 101;
        world.results.remove("chase");
        mind.tick(world);
        assertEquals("chase", mind.active(), "it returns once the cooldown ends");
    }

    @Test void noFiniteScoreFails() {
        var world = new World();
        var mind = deliberation(Deliberation.Settings.DEFAULT);
        assertEquals(Cognition.Status.FAILURE, mind.tick(world));
        assertNull(mind.active());
        assertEquals(Deliberation.Reason.NONE, mind.reason());
    }

    @Test void traceIsBounded() {
        var world = new World();
        var mind = deliberation(new Deliberation.Settings(0, 0, 3, 0, 2));
        for (int i = 0; i < 10; i++) {
            world.now = i;
            world.scores.put("chase", i % 2 == 0 ? 1.0 : 0.0);
            world.scores.put("investigate", i % 2 == 0 ? 0.0 : 1.0);
            mind.tick(world);
        }
        assertEquals(2, mind.explain(world.now).decisions().size());
    }

    @Test void negativeEvidenceWeakensOnlyTheContradictedLead() {
        var evidence = new Evidence();
        var subject = UUID.randomUUID();
        evidence.remember(new Evidence.Observation(subject, Evidence.Sense.VISION, new Vec3(10, 64, 0), Vec3.ZERO, 100,
                600, 0.9));
        evidence.remember(new Evidence.Observation(subject, Evidence.Sense.HEARING, new Vec3(-20, 64, 0), Vec3.ZERO, 90,
                600, 0.6));
        double before = evidence.estimate(subject, 110).confidence();
        assertEquals(0, evidence.refute(subject, new Vec3(10, 64, 0), 3, 0.5, 100), "a current sighting cannot be refuted");
        assertEquals(1, evidence.refute(subject, new Vec3(11, 64, 0), 3, 0.5, 110));
        var after = evidence.estimate(subject, 110);
        assertNotNull(after);
        assertTrue(after.confidence() < before);
        assertEquals(2, after.senses(), "the distant hearing lead is untouched");
        for (int i = 0; i < 6; i++) {
            evidence.refute(subject, new Vec3(10, 64, 0), 3, 0.5, 110);
        }
        var remaining = evidence.estimate(subject, 110);
        assertEquals(1, remaining.senses(), "a lead refuted again and again is forgotten");
        assertEquals(Evidence.Knowledge.INFERRED, remaining.knowledge());
    }
}
