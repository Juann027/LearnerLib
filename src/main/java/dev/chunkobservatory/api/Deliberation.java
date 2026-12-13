package dev.chunkobservatory.api;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToDoubleFunction;
import java.util.function.ToLongFunction;

/**
 * An explainable choice between named strategies (since 2.3.0-dev). Like {@link Cognition#utility} it
 * runs the best-scoring option, and it adds what a long-lived agent needs to change its mind sensibly:
 * <ul>
 *   <li>a minimum commitment, so a new choice is kept for a while unless an urgent option interrupts it;</li>
 *   <li>hysteresis against oscillation between options with close scores;</li>
 *   <li>abandonment: an option that fails several times in a row is excluded for a cooldown;</li>
 *   <li>a bounded trace of decisions and an {@link #explain} snapshot of the last scores.</li>
 * </ul>
 * Everything is deterministic and bounded by the number of options and {@link Settings#trace}. It runs
 * on the thread that ticks it and keeps no reference to the context between ticks.
 */
public final class Deliberation<C> implements Cognition.Action<C> {
    /** Why the active option is what it is after a tick. */
    public enum Reason {
        /** The highest score won. */
        BEST,
        /** The active option stayed because the best was within the hysteresis. */
        KEPT,
        /** The active option stayed because its minimum commitment had not elapsed. */
        COMMITTED,
        /** An urgent option replaced the active one regardless of commitment. */
        INTERRUPT,
        /** The previous option failed too often in a row and is excluded for a while. */
        ABANDONED,
        /** The previous option completed successfully. */
        FINISHED,
        /** The previous option failed once. */
        FAILED,
        /** No option had a finite score. */
        NONE
    }

    /**
     * A named strategy. Nonfinite scores exclude it for that tick. An urgent option may interrupt the
     * active one before its commitment ends, which is how threats preempt routine work.
     */
    public record Option<C>(String name, ToDoubleFunction<C> score, Cognition.Action<C> action, boolean urgent) {
        public Option {
            Objects.requireNonNull(name);
            Objects.requireNonNull(score);
            Objects.requireNonNull(action);
        }

        public static <C> Option<C> of(String name, ToDoubleFunction<C> score, Cognition.Action<C> action) {
            return new Option<>(name, score, action, false);
        }

        public static <C> Option<C> urgent(String name, ToDoubleFunction<C> score, Cognition.Action<C> action) {
            return new Option<>(name, score, action, true);
        }
    }

    /**
     * @param hysteresis score margin a challenger needs to replace the active option
     * @param commitment ticks a new choice is kept unless an urgent option interrupts it
     * @param failures consecutive failures after which an option is abandoned
     * @param cooldown ticks an abandoned option stays excluded
     * @param trace decisions kept for explanation (0 keeps none)
     */
    public record Settings(double hysteresis, int commitment, int failures, int cooldown, int trace) {
        /** 0.1 hysteresis, one second of commitment, abandon after 3 failures for 30 seconds, 16 decisions. */
        public static final Settings DEFAULT = new Settings(0.1, 20, 3, 600, 16);

        public Settings {
            if (!Double.isFinite(hysteresis) || hysteresis < 0 || commitment < 0 || commitment > 1_200
                    || failures < 1 || failures > 16 || cooldown < 0 || cooldown > 72_000 || trace < 0 || trace > 64) {
                throw new IllegalArgumentException("Invalid deliberation settings");
            }
        }
    }

    /** One change of mind: what was chosen, what it replaced, why, and the scores at that moment. */
    public record Decision(long tick, String chosen, String previous, Reason reason, double score,
                           String runnerUp, double runnerUpScore) {}

    /**
     * The state after the last tick: the active option (or null), why, every option's last score
     * (NaN when excluded or abandoned), abandoned options with the tick they return, and recent decisions.
     */
    public record Explanation(String active, Reason reason, Map<String, Double> scores, Map<String, Long> abandoned,
                              int switches, List<Decision> decisions) {
        public Explanation {
            scores = Map.copyOf(scores);
            abandoned = Map.copyOf(abandoned);
            decisions = List.copyOf(decisions);
        }
    }

    private final List<Option<C>> options;
    private final Settings settings;
    private final ToLongFunction<C> clock;
    private final double[] scores;
    private final int[] failuresInRow;
    private final long[] abandonedUntil;
    private final ArrayDeque<Decision> trace = new ArrayDeque<>();
    private int active = -1;
    private long committedAt;
    private Reason reason = Reason.NONE;
    private int switches;

    public Deliberation(List<Option<C>> options, Settings settings, ToLongFunction<C> clock) {
        this.options = List.copyOf(options);
        if (this.options.isEmpty() || this.options.size() > 32) {
            throw new IllegalArgumentException("A deliberation needs 1 to 32 options");
        }
        var names = new java.util.HashSet<String>();
        for (var option : this.options) {
            if (!names.add(option.name())) {
                throw new IllegalArgumentException("Duplicate option " + option.name());
            }
        }
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
        this.scores = new double[this.options.size()];
        this.failuresInRow = new int[this.options.size()];
        this.abandonedUntil = new long[this.options.size()];
        java.util.Arrays.fill(scores, Double.NaN);
        java.util.Arrays.fill(abandonedUntil, Long.MIN_VALUE);
    }

    @Override public Cognition.Status tick(C context) {
        long now = clock.applyAsLong(context);
        int best = -1;
        int second = -1;
        for (int i = 0; i < options.size(); i++) {
            double score = now < abandonedUntil[i] ? Double.NaN : options.get(i).score().applyAsDouble(context);
            scores[i] = Double.isFinite(score) ? score : Double.NaN;
            if (Double.isNaN(scores[i])) {
                continue;
            }
            if (best < 0 || scores[i] > scores[best]) {
                second = best;
                best = i;
            } else if (second < 0 || scores[i] > scores[second]) {
                second = i;
            }
        }
        int chosen = best;
        Reason why = Reason.BEST;
        if (active >= 0 && best >= 0 && best != active && !Double.isNaN(scores[active])) {
            boolean interrupt = options.get(best).urgent() && !options.get(active).urgent();
            if (interrupt) {
                why = Reason.INTERRUPT;
            } else if (now - committedAt < settings.commitment()) {
                chosen = active;
                why = Reason.COMMITTED;
            } else if (scores[best] - scores[active] <= settings.hysteresis()) {
                chosen = active;
                why = Reason.KEPT;
            }
        }
        if (chosen != active) {
            int previous = active;
            stopActive(context);
            active = chosen;
            if (chosen >= 0) {
                committedAt = now;
                switches++;
                int runner = chosen == best ? second : best;
                record(now, chosen, previous, why, runner);
            }
        }
        if (active < 0) {
            reason = Reason.NONE;
            return Cognition.Status.FAILURE;
        }
        reason = why;
        int running = active;
        var status = options.get(running).action().tick(context);
        if (status == Cognition.Status.SUCCESS) {
            failuresInRow[running] = 0;
            finish(context, now, running, Reason.FINISHED);
        } else if (status == Cognition.Status.FAILURE) {
            if (++failuresInRow[running] >= settings.failures()) {
                failuresInRow[running] = 0;
                abandonedUntil[running] = now + settings.cooldown();
                finish(context, now, running, Reason.ABANDONED);
            } else {
                finish(context, now, running, Reason.FAILED);
            }
        }
        return status;
    }

    private void finish(C context, long now, int option, Reason why) {
        stopActive(context);
        reason = why;
        record(now, -1, option, why, -1);
    }

    private void record(long now, int chosen, int previous, Reason why, int runner) {
        if (settings.trace() == 0) {
            return;
        }
        if (trace.size() >= settings.trace()) {
            trace.pollFirst();
        }
        trace.addLast(new Decision(now, chosen < 0 ? null : options.get(chosen).name(),
                previous < 0 ? null : options.get(previous).name(), why,
                chosen < 0 ? Double.NaN : scores[chosen],
                runner < 0 ? null : options.get(runner).name(), runner < 0 ? Double.NaN : scores[runner]));
    }

    private void stopActive(C context) {
        int previous = active;
        active = -1;
        if (previous >= 0) {
            options.get(previous).action().stop(context);
        }
    }

    @Override public void stop(C context) {
        stopActive(context);
    }

    /** The active option's name, or null. */
    public String active() {
        return active < 0 ? null : options.get(active).name();
    }

    public Reason reason() {
        return reason;
    }

    /** Snapshot for debugging or display; allocates, so call it on demand rather than every tick. */
    public Explanation explain(long now) {
        var named = new LinkedHashMap<String, Double>();
        var abandoned = new LinkedHashMap<String, Long>();
        for (int i = 0; i < options.size(); i++) {
            named.put(options.get(i).name(), scores[i]);
            if (now < abandonedUntil[i]) {
                abandoned.put(options.get(i).name(), abandonedUntil[i]);
            }
        }
        return new Explanation(active(), reason, named, abandoned, switches, new ArrayList<>(trace));
    }

    /** One readable line, e.g. {@code "chase (0.80) over investigate (0.40): BEST; retreat abandoned until 1200"}. */
    public String describe(long now) {
        var text = new StringBuilder();
        if (active < 0) {
            text.append("nothing chosen: ").append(reason);
        } else {
            text.append(options.get(active).name()).append(String.format(java.util.Locale.ROOT, " (%.2f)", scores[active]));
            int runner = -1;
            for (int i = 0; i < options.size(); i++) {
                if (i != active && !Double.isNaN(scores[i]) && (runner < 0 || scores[i] > scores[runner])) {
                    runner = i;
                }
            }
            if (runner >= 0) {
                text.append(" over ").append(options.get(runner).name())
                        .append(String.format(java.util.Locale.ROOT, " (%.2f)", scores[runner]));
            }
            text.append(": ").append(reason);
        }
        for (int i = 0; i < options.size(); i++) {
            if (now < abandonedUntil[i]) {
                text.append("; ").append(options.get(i).name()).append(" abandoned until ").append(abandonedUntil[i]);
            }
        }
        return text.toString();
    }
}
