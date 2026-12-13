package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Spatial memory, adaptation, evidence estimates and squads: bounds, decay, determinism, persistence. */
class CognitionMemoryTest {
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(2, 2);

    @Test void memoryMergesReinforcesAndDecays() {
        var memory = new SpatialMemory(8);
        var first = memory.remember(SpatialMemory.Kind.DANGER, Level.OVERWORLD, new BlockPos(0, 64, 0),
                SpatialMemory.Source.PERCEIVED, 0.5, 100, 1000);
        var second = memory.remember(SpatialMemory.Kind.DANGER, Level.OVERWORLD, new BlockPos(1, 64, 0),
                SpatialMemory.Source.SHARED, 0.5, 200, 1000);
        assertEquals(1, memory.size(), "nearby entries of the same kind merge");
        assertEquals(1, second.reinforcements());
        assertTrue(second.confidence(200) > first.confidence(200), "repeated evidence raises confidence");
        assertEquals(SpatialMemory.Source.PERCEIVED, second.source(), "direct perception is kept as source");
        assertEquals(0, memory.recall(SpatialMemory.Kind.DANGER, Level.NETHER, 200).size(), "dimensions are isolated");
        assertTrue(memory.expire(200 + 1001));
        assertEquals(0, memory.size(), "entries expire after their lifetime");
    }

    @Test void memoryIsBoundedAndEvictsWeakest() {
        var memory = new SpatialMemory(4);
        for (int i = 0; i < 20; i++) {
            memory.remember(SpatialMemory.Kind.VISITED, Level.OVERWORLD, new BlockPos(i * 10, 64, 0),
                    SpatialMemory.Source.PERCEIVED, 0.1 + i * 0.04, 0, 1000);
        }
        assertEquals(4, memory.size());
        var kept = memory.recall(SpatialMemory.Kind.VISITED, Level.OVERWORLD, 0);
        assertEquals(190, kept.get(0).pos().getX(), "strongest entries survive");
        assertThrows(IllegalArgumentException.class, () -> new SpatialMemory(0));
        assertThrows(IllegalArgumentException.class, () -> new SpatialMemory(SpatialMemory.MAX_CAPACITY + 1));
    }

    @Test void lastKnownTargetFollowsSubject() {
        var memory = new SpatialMemory(8);
        memory.remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, Level.OVERWORLD, new BlockPos(0, 64, 0), A,
                SpatialMemory.Source.PERCEIVED, 0.9, 0, 600);
        memory.remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, Level.OVERWORLD, new BlockPos(30, 64, 0), A,
                SpatialMemory.Source.PERCEIVED, 0.9, 10, 600);
        memory.remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, Level.OVERWORLD, new BlockPos(-5, 64, 0), B,
                SpatialMemory.Source.PERCEIVED, 0.9, 10, 600);
        assertEquals(2, memory.size(), "one last known position per subject");
        assertEquals(new BlockPos(30, 64, 0), memory.lastKnown(A, Level.OVERWORLD, 20).pos());
        memory.forget(A);
        assertNull(memory.lastKnown(A, Level.OVERWORLD, 20));
    }

    @Test void penaltiesAreBounded() {
        var memory = new SpatialMemory(32);
        for (int i = 0; i < 10; i++) {
            memory.remember(SpatialMemory.Kind.DANGER, Level.OVERWORLD, new BlockPos(i * 3, 64, 0),
                    SpatialMemory.Source.PERCEIVED, 1, 0, 1000);
            memory.remember(SpatialMemory.Kind.NAVIGATION_FAILURE, Level.OVERWORLD, new BlockPos(i * 3, 64, 1),
                    SpatialMemory.Source.LEARNED, 1, 0, 1000);
        }
        int penalty = memory.penalty(Level.OVERWORLD, new BlockPos(3, 64, 0), 0);
        assertTrue(penalty > 0 && penalty <= 64, "penalty " + penalty);
        assertEquals(0, memory.penalty(Level.OVERWORLD, new BlockPos(100, 64, 100), 0));
        assertEquals(0, memory.penalty(Level.NETHER, new BlockPos(3, 64, 0), 0));
        var function = memory.penalties(Level.OVERWORLD, () -> 2000);
        assertEquals(0, function.applyAsInt(new BlockPos(3, 64, 0)), "penalty decays with the clock");
    }

    @Test void memoryPersistsAndDropsExpired() {
        var memory = new SpatialMemory(16);
        memory.remember(SpatialMemory.Kind.SAFE, Level.OVERWORLD, new BlockPos(5, 70, 5), SpatialMemory.Source.LEARNED,
                0.6, 100, 500);
        memory.remember(SpatialMemory.Kind.RESOURCE, Level.NETHER, new BlockPos(1, 40, 1), A, SpatialMemory.Source.PROVIDED,
                0.8, 100, 5000);
        var tag = memory.save(150);
        var restored = SpatialMemory.load(tag, 150, 16);
        assertEquals(memory.snapshot(150), restored.snapshot(150));
        var later = SpatialMemory.load(tag, 700, 16);
        assertEquals(1, later.size(), "expired places are not loaded");
        assertEquals(1, SpatialMemory.load(tag, 150, 1).size(), "capacity applies on load");
    }

    @Test void adaptationIsBoundedDecaysAndPersists() {
        var settings = Adaptation.Settings.DEFAULT;
        var adaptation = new Adaptation(settings);
        for (int i = 0; i < 100; i++) {
            adaptation.record("flank", false, 0);
            adaptation.record("charge", true, 0);
        }
        assertEquals(-1, adaptation.bias("flank", 0), 0.03);
        assertEquals(1, adaptation.bias("charge", 0), 0.03);
        assertEquals(1 - settings.maxPenalty(), adaptation.adjust("flank", 1, 0), 0.02, "penalty is bounded");
        assertEquals(1 + settings.maxBonus(), adaptation.adjust("charge", 1, 0), 0.02, "bonus is bounded");
        assertTrue(adaptation.adjust("flank", -1, 0) < -1, "a penalty also lowers negative scores");
        assertEquals(0, adaptation.bias("unknown", 0));
        double decayed = adaptation.bias("flank", settings.halfLife() * 20L);
        assertTrue(Math.abs(decayed) < 0.01, "statistics decay towards neutral: " + decayed);
        var restored = Adaptation.load(adaptation.save(0), settings);
        assertEquals(adaptation.bias("flank", 0), restored.bias("flank", 0), 1e-9);
        var bounded = new Adaptation(new Adaptation.Settings(100, 1, 0.2, 0.2, 4));
        for (int i = 0; i < 50; i++) {
            bounded.record("k" + i, true, i);
        }
        assertEquals(4, bounded.size());
        assertThrows(IllegalArgumentException.class, () -> adaptation.reward("x", 2, 0));
    }

    @Test void adaptationIsDeterministic() {
        var a = new Adaptation(Adaptation.Settings.DEFAULT);
        var b = new Adaptation(Adaptation.Settings.DEFAULT);
        for (int i = 0; i < 40; i++) {
            boolean success = (i * 7919) % 3 == 0;
            a.record("route", success, i * 13L);
            b.record("route", success, i * 13L);
        }
        assertEquals(a.explain("route", 600), b.explain("route", 600));
    }

    @Test void estimatesSeparateObservationPredictionAndInference() {
        var evidence = new Evidence();
        evidence.remember(new Evidence.Observation(A, Evidence.Sense.VISION, new Vec3(0, 64, 0), new Vec3(0.5, 0, 0), 100,
                600, 1));
        assertEquals(Evidence.Knowledge.OBSERVED, evidence.estimate(A, 100).knowledge());
        var predicted = evidence.estimate(A, 110);
        assertEquals(Evidence.Knowledge.PREDICTED, predicted.knowledge());
        assertEquals(5, predicted.position().x, 1e-9, "prediction extrapolates velocity");
        assertEquals(0, predicted.observed().x, 1e-9, "the observed position is kept separately");
        evidence.remember(new Evidence.Observation(B, Evidence.Sense.HEARING, new Vec3(3, 64, 3), Vec3.ZERO, 105, 200, 0.5));
        assertEquals(Evidence.Knowledge.INFERRED, evidence.estimate(B, 110).knowledge());
        evidence.remember(new Evidence.Observation(B, Evidence.Sense.SHARED, new Vec3(4, 64, 4), Vec3.ZERO, 108, 200, 0.4));
        var fused = evidence.estimate(B, 110);
        assertEquals(Evidence.Knowledge.SHARED, fused.knowledge());
        assertEquals(2, fused.senses());
        assertTrue(fused.confidence() > 0.4, "independent evidence combines");
        assertNull(evidence.estimate(new UUID(9, 9), 110), "no omniscience: unknown subjects have no estimate");
        assertEquals(List.of(B, A), evidence.subjects(110));
    }

    @Test void squadSharingRespectsRangePolicyAndBounds() {
        var squad = new Squad(new Squad.Settings(16, 3, Squad.Sharing.FULL));
        var near = new Vec3[] {new Vec3(0, 64, 0)};
        var a = squad.join(A, () -> near[0]);
        var b = squad.join(B, () -> new Vec3(10, 64, 0));
        var far = squad.join(new UUID(3, 3), () -> new Vec3(100, 64, 0));
        assertNull(squad.join(new UUID(4, 4), () -> Vec3.ZERO), "squads are bounded");
        var target = new UUID(7, 7);
        a.share(new Evidence.Estimate(target, new Vec3(5, 64, 5), new Vec3(5, 64, 5), Evidence.Knowledge.OBSERVED, 1, 50, 1),
                50, 200);
        assertEquals(1, b.received(60).size(), "members in range receive sightings");
        assertEquals(Evidence.Sense.SHARED, b.received(60).get(0).sense());
        assertEquals(0.8, b.received(50).get(0).certainty(), 1e-9);
        assertEquals(0, far.received(60).size(), "members out of range do not");
        assertEquals(0, a.received(60).size(), "reporters do not receive their own sightings");
        assertEquals(0, b.received(251).size(), "sightings expire");
        for (int i = 0; i < 40; i++) {
            a.share(new Evidence.Estimate(new UUID(10, i), Vec3.ZERO, Vec3.ZERO, Evidence.Knowledge.OBSERVED, 1, 300, 1),
                    300, 200);
        }
        assertEquals(Squad.SIGHTINGS, b.received(300).size(), "sighting board is bounded");
        var quiet = new Squad(new Squad.Settings(16, 3, Squad.Sharing.NONE));
        var qa = quiet.join(A, () -> Vec3.ZERO);
        var qb = quiet.join(B, () -> Vec3.ZERO);
        qa.share(new Evidence.Estimate(target, Vec3.ZERO, Vec3.ZERO, Evidence.Knowledge.OBSERVED, 1, 0, 1), 0, 100);
        assertEquals(0, qb.received(1).size(), "sharing can be disabled");
    }

    @Test void squadReservationsRolesAndRoutes() {
        var squad = new Squad(Squad.Settings.DEFAULT);
        var a = squad.join(A, () -> Vec3.ZERO);
        var b = squad.join(B, () -> Vec3.ZERO);
        var spot = new BlockPos(10, 64, 10);
        assertTrue(a.reserve(spot, 1, 0, 100));
        assertFalse(b.reserve(spot.east(), 1, 0, 100), "overlapping reservations conflict");
        assertTrue(b.reservedByOther(spot, 0, 0));
        assertTrue(b.reserve(spot.east(10), 1, 0, 100));
        assertTrue(b.reserve(spot, 1, 100, 100), "reservations expire");
        assertTrue(a.claim("flanker", 1, 0, 100));
        assertFalse(b.claim("flanker", 1, 0, 100), "role slots are bounded");
        a.leave();
        assertTrue(b.claim("flanker", 1, 1, 100), "leaving releases claims");
        assertFalse(a.active());
        var path = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0));
        b.offer(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), path, 0);
        var c = squad.join(new UUID(5, 5), () -> Vec3.ZERO);
        assertEquals(path, c.find(new BlockPos(1, 64, 1), new BlockPos(1, 64, 0), 10), "nearby starts reuse routes");
        assertNull(c.find(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), 300), "shared routes expire");
        assertEquals(1, squad.traffic().routesReused());
    }

    @Test void squadRouteSharingModes() {
        var squad = new Squad(Squad.Settings.DEFAULT);
        assertEquals(Squad.RouteSharing.EXACT_SHARED, squad.routeSharing(), "exact sharing stays the default");
        var a = squad.join(A, () -> Vec3.ZERO);
        var b = squad.join(B, () -> Vec3.ZERO);
        var nodes = new java.util.ArrayList<BlockPos>();
        for (int x = 1; x <= 20; x++) nodes.add(new BlockPos(x, 64, 0));
        a.offer(new BlockPos(0, 64, 0), new BlockPos(20, 64, 0), nodes, 0);
        var start = new BlockPos(5, 64, 2);
        var nearGoal = new BlockPos(20, 64, 4);
        assertNull(b.find(start, nearGoal, 1), "exact sharing needs the same goal and start");
        squad.routeSharing(Squad.RouteSharing.TRUNK_SHARED);
        var trunk = b.find(start, nearGoal, 1);
        assertNotNull(trunk, "a trunk passing next to the start and ending near the goal is reused");
        assertEquals(new BlockPos(7, 64, 0), trunk.getFirst(), "the trunk is joined at the nearest node farthest along");
        assertEquals(new BlockPos(20, 64, 0), trunk.getLast(), "the trunk ends at the node nearest the goal");
        assertEquals(1, squad.trunksReused());
        assertNull(b.find(new BlockPos(5, 64, 6), nearGoal, 1), "a route farther than three blocks is not joined");
        assertNull(b.find(new BlockPos(18, 64, 1), new BlockPos(30, 64, 0), 1), "a route ending far from the goal is not used");
        assertNull(b.find(new BlockPos(18, 64, 1), new BlockPos(20, 64, 2), 1), "a trunk that barely helps is not used");
        assertNull(b.find(new BlockPos(5, 65, 2), nearGoal, 1), "the join must be on the start's level");
        assertNotNull(b.find(new BlockPos(9, 64, 1), nearGoal, 1), "a second member may join the same route");
        assertNull(b.find(new BlockPos(11, 64, 1), nearGoal, 1), "a third member does not join the same line");
        squad.routeSharing(Squad.RouteSharing.INDEPENDENT);
        assertNull(b.find(new BlockPos(0, 64, 1), new BlockPos(20, 64, 0), 1), "independent members share nothing");
    }
}
