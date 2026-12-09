package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

/** Incremental least-cost planning over up to 64 Boolean facts. */
public final class Goap {
    private Goap() {}

    public record Step(String id, long required, long forbidden, long add, long remove, int cost) {
        public Step {
            Objects.requireNonNull(id);
            if (cost <= 0 || (required & forbidden) != 0 || (add & remove) != 0) {
                throw new IllegalArgumentException("Invalid action facts or cost");
            }
        }
    }

    public enum Result { SEARCHING, FOUND, UNREACHABLE, LIMIT }

    private record Node(long facts, long cost, long order, Node parent, Step step) {}

    public static final class Search {
        private final long goal;
        private final long forbidden;
        private final List<Step> steps;
        private final int limit;
        private final PriorityQueue<Node> frontier = new PriorityQueue<>(
                Comparator.comparingLong(Node::cost).thenComparingLong(Node::order));
        private final HashMap<Long, Long> best = new HashMap<>();
        private Result result = Result.SEARCHING;
        private List<Step> plan = List.of();
        private int expanded;
        private long order;

        public Search(long initial, long goal, long forbidden, List<Step> steps, int limit) {
            this.steps = List.copyOf(steps);
            if ((goal & forbidden) != 0 || limit < 1 || limit > 16_384 || steps.size() > 64) {
                throw new IllegalArgumentException("Invalid search bounds");
            }
            this.goal = goal;
            this.forbidden = forbidden;
            this.limit = limit;
            frontier.add(new Node(initial, 0, order++, null, null));
            best.put(initial, 0L);
        }

        /** Each unit pops at most one entry. Stop calling once it reaches a terminal result. */
        public Result advance(int work) {
            if (work < 1) {
                throw new IllegalArgumentException("Work must be positive");
            }
            while (work-- > 0 && result == Result.SEARCHING) {
                var current = frontier.poll();
                if (current == null) {
                    finish(Result.UNREACHABLE);
                } else if (current.cost() == best.get(current.facts())) {
                    expand(current);
                }
            }
            return result;
        }

        private void expand(Node current) {
            long facts = current.facts();
            if ((facts & goal) == goal && (facts & forbidden) == 0) {
                var path = new ArrayList<Step>();
                for (var cursor = current; cursor.step() != null; cursor = cursor.parent()) {
                    path.add(cursor.step());
                }
                Collections.reverse(path);
                plan = List.copyOf(path);
                finish(Result.FOUND);
                return;
            }
            if (expanded++ >= limit) {
                finish(Result.LIMIT);
                return;
            }
            for (Step step : steps) {
                if ((facts & step.required()) != step.required() || (facts & step.forbidden()) != 0) {
                    continue;
                }
                long next = (facts | step.add()) & ~step.remove();
                long cost = current.cost() + step.cost();
                if (cost < best.getOrDefault(next, Long.MAX_VALUE)) {
                    if (frontier.size() >= limit || (best.size() >= limit && !best.containsKey(next))) {
                        finish(Result.LIMIT);
                        return;
                    }
                    best.put(next, cost);
                    frontier.add(new Node(next, cost, order++, current, step));
                }
            }
        }

        private void finish(Result terminal) {
            result = terminal;
            frontier.clear();
            best.clear();
        }

        public List<Step> plan() {
            return plan;
        }
    }
}
