package dev.chunkobservatory.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/** Building blocks for server-thread behavior. Create stateful actions once per agent. */
public final class Cognition {
    private Cognition() {}

    public enum Status { RUNNING, SUCCESS, FAILURE }

    public interface Action<C> {
        Status tick(C context);
        default void stop(C context) {}
    }

    public static <C> Action<C> when(Predicate<C> condition, Action<C> action) {
        Objects.requireNonNull(condition);
        Objects.requireNonNull(action);
        return new Action<>() {
            private boolean active;

            @Override public Status tick(C context) {
                if (!condition.test(context)) {
                    stop(context);
                    return Status.FAILURE;
                }
                active = true;
                return action.tick(context);
            }

            @Override public void stop(C context) {
                if (active) {
                    active = false;
                    action.stop(context);
                }
            }
        };
    }

    public static <C> Action<C> sequence(List<Action<C>> actions) {
        return composite(actions, Status.SUCCESS);
    }

    /**
     * Selector with memory: a RUNNING child keeps control on later ticks without earlier children
     * being re-evaluated. Use {@link #priority} when higher branches must be able to interrupt.
     */
    public static <C> Action<C> selector(List<Action<C>> actions) {
        return composite(actions, Status.FAILURE);
    }

    /** A guarded branch of {@link #priority}. */
    public record Branch<C>(Predicate<C> condition, Action<C> action) {
        public Branch {
            Objects.requireNonNull(condition);
            Objects.requireNonNull(action);
        }
    }

    public static <C> Branch<C> branch(Predicate<C> condition, Action<C> action) {
        return new Branch<>(condition, action);
    }

    /**
     * Reactive selector (since 2.2.0). Every tick the conditions are tested in order and the first
     * branch whose condition holds runs; a branch that returns FAILURE falls through to the next
     * eligible branch in the same tick. When control moves to another branch, the previous branch is
     * stopped before the new one ticks, so a lower-priority action never cancels the movement a
     * higher one has just issued. FAILURE when no branch is eligible or all eligible branches fail.
     */
    public static <C> Action<C> priority(List<Branch<C>> branches) {
        var options = List.copyOf(branches);
        return new Action<>() {
            private int active = -1;

            @Override public Status tick(C context) {
                for (int i = 0; i < options.size(); i++) {
                    var option = options.get(i);
                    if (!option.condition().test(context)) {
                        continue;
                    }
                    if (active != i) {
                        stop(context);
                        active = i;
                    }
                    Status status = option.action().tick(context);
                    if (status == Status.RUNNING) {
                        return status;
                    }
                    stop(context);
                    if (status == Status.SUCCESS) {
                        return status;
                    }
                }
                stop(context);
                return Status.FAILURE;
            }

            @Override public void stop(C context) {
                if (active >= 0) {
                    int previous = active;
                    active = -1;
                    options.get(previous).action().stop(context);
                }
            }
        };
    }

    private static <C> Action<C> composite(List<Action<C>> actions, Status advanceOn) {
        var children = List.copyOf(actions);
        return new Action<>() {
            private int index;
            private boolean running;

            @Override public Status tick(C context) {
                while (index < children.size()) {
                    var child = children.get(index);
                    Status status = child.tick(context);
                    running = status == Status.RUNNING;
                    if (running) {
                        return status;
                    }
                    child.stop(context);
                    if (status != advanceOn) {
                        index = 0;
                        return status;
                    }
                    index++;
                }
                index = 0;
                return advanceOn;
            }

            @Override public void stop(C context) {
                if (running) {
                    children.get(index).stop(context);
                }
                running = false;
                index = 0;
            }
        };
    }

    public record Choice<C>(ToDoubleFunction<C> score, Action<C> action) {
        public Choice {
            Objects.requireNonNull(score);
            Objects.requireNonNull(action);
        }
    }

    /** Nonfinite scores exclude choices. Hysteresis stabilizes the committed action. */
    public static <C> Action<C> utility(List<Choice<C>> choices, double hysteresis) {
        var options = List.copyOf(choices);
        if (!Double.isFinite(hysteresis) || hysteresis < 0) {
            throw new IllegalArgumentException("Invalid hysteresis");
        }
        return new Action<>() {
            private Choice<C> active;

            @Override public Status tick(C context) {
                Choice<C> best = null;
                double bestScore = Double.NEGATIVE_INFINITY;
                double activeScore = bestScore;
                for (Choice<C> choice : options) {
                    double score = choice.score().applyAsDouble(context);
                    if (Double.isFinite(score)) {
                        if (choice == active) {
                            activeScore = score;
                        }
                        if (score > bestScore) {
                            best = choice;
                            bestScore = score;
                        }
                    }
                }
                if (active != null && Double.isFinite(activeScore) && bestScore - activeScore <= hysteresis) {
                    best = active;
                }
                if (best != active) {
                    stop(context);
                    active = best;
                }
                if (active == null) {
                    return Status.FAILURE;
                }
                Status result = active.action().tick(context);
                if (result != Status.RUNNING) {
                    stop(context);
                }
                return result;
            }

            @Override public void stop(C context) {
                var previous = active;
                active = null;
                if (previous != null) {
                    previous.action().stop(context);
                }
            }
        };
    }

    /** A state machine can itself be a child action, allowing hierarchical states. */
    public static <C, S> Action<C> stateMachine(java.util.function.Function<C, S> state, Map<S, Action<C>> states) {
        var options = Map.copyOf(states);
        return new Action<>() {
            private Action<C> active;

            @Override public Status tick(C context) {
                Action<C> next = options.get(Objects.requireNonNull(state.apply(context)));
                if (active != next) {
                    stop(context);
                    active = next;
                }
                return active == null ? Status.FAILURE : active.tick(context);
            }

            @Override public void stop(C context) {
                var previous = active;
                active = null;
                if (previous != null) {
                    previous.stop(context);
                }
            }
        };
    }

    public record Key<T>(String name, Class<T> type) {
        public Key {
            Objects.requireNonNull(name);
            Objects.requireNonNull(type);
        }
    }

    public static final class Blackboard {
        private final Map<Key<?>, Entry> entries = new HashMap<>();
        private record Entry(Object value, long expires) {}

        public <T> void set(Key<T> key, T value, long expiresAt) {
            if (!entries.containsKey(key) && entries.size() >= 64) {
                throw new IllegalStateException("Blackboard capacity reached");
            }
            entries.put(key, new Entry(key.type().cast(Objects.requireNonNull(value)), expiresAt));
        }

        public <T> T get(Key<T> key, long tick) {
            var entry = entries.get(key);
            if (entry == null) {
                return null;
            }
            if (tick >= entry.expires()) {
                entries.remove(key);
                return null;
            }
            return key.type().cast(entry.value());
        }

        public void remove(Key<?> key) {
            entries.remove(key);
        }

        public void expire(long tick) {
            entries.values().removeIf(entry -> tick >= entry.expires());
        }
    }
}
