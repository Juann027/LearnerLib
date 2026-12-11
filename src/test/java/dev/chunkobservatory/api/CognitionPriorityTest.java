package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class CognitionPriorityTest {
    private static final class Probe implements Cognition.Action<int[]> {
        final String name;
        final List<String> log;
        Cognition.Status result = Cognition.Status.RUNNING;

        Probe(String name, List<String> log) {
            this.name = name;
            this.log = log;
        }

        @Override public Cognition.Status tick(int[] context) {
            log.add("tick " + name);
            return result;
        }

        @Override public void stop(int[] context) {
            log.add("stop " + name);
        }
    }

    @Test
    void higherBranchInterruptsAndStopsLowerFirst() {
        var log = new ArrayList<String>();
        var urgent = new Probe("urgent", log);
        var routine = new Probe("routine", log);
        var action = Cognition.priority(List.of(
                Cognition.branch(context -> context[0] > 0, urgent),
                Cognition.branch(context -> true, routine)));
        int[] context = {0};
        assertEquals(Cognition.Status.RUNNING, action.tick(context));
        assertEquals(Cognition.Status.RUNNING, action.tick(context));
        context[0] = 1;
        assertEquals(Cognition.Status.RUNNING, action.tick(context));
        context[0] = 0;
        action.tick(context);
        // The plain selector would keep ticking "routine"; priority re-evaluates and stops the old branch before the new one ticks.
        assertEquals(List.of("tick routine", "tick routine", "stop routine", "tick urgent", "stop urgent", "tick routine"), log);
    }

    @Test
    void failureFallsThroughInSameTickAndNoEligibleBranchFails() {
        var log = new ArrayList<String>();
        var first = new Probe("first", log);
        var second = new Probe("second", log);
        first.result = Cognition.Status.FAILURE;
        var action = Cognition.priority(List.of(
                Cognition.branch(context -> context[0] == 0, first),
                Cognition.branch(context -> context[0] == 0, second)));
        int[] context = {0};
        assertEquals(Cognition.Status.RUNNING, action.tick(context));
        assertEquals(List.of("tick first", "stop first", "tick second"), log);
        context[0] = 1;
        assertEquals(Cognition.Status.FAILURE, action.tick(context));
        assertEquals("stop second", log.get(log.size() - 1));
        log.clear();
        action.stop(context);
        assertEquals(List.of(), log);
    }
}
