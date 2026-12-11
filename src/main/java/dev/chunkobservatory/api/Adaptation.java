package dev.chunkobservatory.api;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.ToDoubleFunction;
import java.util.function.ToLongFunction;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * Optional outcome-driven adaptation for one agent (since 2.2.0). It keeps, per key, exponentially
 * decaying totals of positive and negative outcomes reported by the consumer and turns them into a
 * bounded bias. The rule is deterministic and explainable:
 *
 * <pre>
 *   bias = (good - bad) / (good + bad + prior), clamped to [-1, 1]
 *   adjusted = score * (1 + bias * maxBonus)     when bias >= 0
 *   adjusted = score * (1 + bias * maxPenalty)   when bias <  0
 * </pre>
 *
 * Totals halve every {@code halfLife} ticks, so old outcomes fade and a creature can recover from a
 * bad streak. Keys are bounded (least recently used keys are dropped). Nothing here reads the world.
 * Instances are confined to the owning server thread.
 */
public final class Adaptation {
    /**
     * @param halfLife   ticks for outcome totals to halve, 20 to 1,728,000
     * @param prior      pseudo-count damping the bias of rarely seen keys, 0.5 to 100
     * @param maxBonus   largest relative increase of a score, 0 to 1
     * @param maxPenalty largest relative decrease of a score, 0 to 1
     * @param capacity   maximum keys retained, 1 to 256
     */
    public record Settings(int halfLife, double prior, double maxBonus, double maxPenalty, int capacity) {
        /** Six in-game minutes half-life, two pseudo-outcomes, +25% / -50% at most, 64 keys. */
        public static final Settings DEFAULT = new Settings(7_200, 2, 0.25, 0.5, 64);

        public Settings {
            if (halfLife < 20 || halfLife > 1_728_000 || !(prior >= 0.5 && prior <= 100) || !(maxBonus >= 0 && maxBonus <= 1)
                    || !(maxPenalty >= 0 && maxPenalty <= 1) || capacity < 1 || capacity > 256) {
                throw new IllegalArgumentException("Invalid adaptation settings");
            }
        }
    }

    /** The decayed totals behind a key's bias, for debugging and explanation. */
    public record Snapshot(String key, double good, double bad, double bias) {}

    private static final class Stat {
        double good;
        double bad;
        long tick;
    }

    private final Settings settings;
    private final LinkedHashMap<String, Stat> stats = new LinkedHashMap<>(16, 0.75f, true);

    public Adaptation(Settings settings) {
        this.settings = Objects.requireNonNull(settings);
    }

    public Settings settings() {
        return settings;
    }

    public int size() {
        return stats.size();
    }

    /** Reports a success (true) or a failure (false) for a key. */
    public void record(String key, boolean success, long now) {
        reward(key, success ? 1 : -1, now);
    }

    /** Reports a signed reinforcement in [-1, 1]; positive values count as good outcomes. */
    public void reward(String key, double reward, long now) {
        Objects.requireNonNull(key);
        if (!Double.isFinite(reward) || reward < -1 || reward > 1) {
            throw new IllegalArgumentException("Reward must be within [-1, 1]");
        }
        var stat = stats.get(key);
        if (stat == null) {
            if (stats.size() >= settings.capacity()) {
                stats.pollFirstEntry();
            }
            stat = new Stat();
            stat.tick = now;
            stats.put(key, stat);
        }
        decay(stat, now);
        if (reward > 0) {
            stat.good += reward;
        } else {
            stat.bad -= reward;
        }
    }

    private void decay(Stat stat, long now) {
        long elapsed = now - stat.tick;
        if (elapsed > 0) {
            double factor = Math.pow(0.5, elapsed / (double) settings.halfLife());
            stat.good *= factor;
            stat.bad *= factor;
            stat.tick = now;
        }
    }

    /** Bias in [-1, 1]; 0 for unknown keys. Does not change the stored totals. */
    public double bias(String key, long now) {
        var stat = stats.get(key);
        if (stat == null) {
            return 0;
        }
        double factor = now > stat.tick ? Math.pow(0.5, (now - stat.tick) / (double) settings.halfLife()) : 1;
        double good = stat.good * factor;
        double bad = stat.bad * factor;
        return Math.clamp((good - bad) / (good + bad + settings.prior()), -1, 1);
    }

    /** The score adjusted by the key's bias within the configured bounds. Non-finite scores pass through. */
    public double adjust(String key, double score, long now) {
        if (!Double.isFinite(score)) {
            return score;
        }
        double bias = bias(key, now);
        double change = bias >= 0 ? bias * settings.maxBonus() : bias * settings.maxPenalty();
        // Relative to the magnitude, so a penalty lowers negative scores too.
        return score + Math.abs(score) * change;
    }

    /** Wraps a utility score so that the choice learns from outcomes recorded under {@code key}. */
    public <C> ToDoubleFunction<C> score(String key, ToDoubleFunction<C> score, ToLongFunction<C> clock) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(score);
        Objects.requireNonNull(clock);
        return context -> adjust(key, score.applyAsDouble(context), clock.applyAsLong(context));
    }

    public Snapshot explain(String key, long now) {
        var stat = stats.get(key);
        if (stat == null) {
            return new Snapshot(key, 0, 0, 0);
        }
        double factor = now > stat.tick ? Math.pow(0.5, (now - stat.tick) / (double) settings.halfLife()) : 1;
        return new Snapshot(key, stat.good * factor, stat.bad * factor, bias(key, now));
    }

    public void forget(String key) {
        stats.remove(key);
    }

    public ListTag save(long now) {
        var list = new ListTag();
        stats.forEach((key, stat) -> {
            decay(stat, now);
            if (stat.good + stat.bad < 1.0e-3) {
                return;
            }
            var tag = new CompoundTag();
            tag.putString("key", key);
            tag.putDouble("good", stat.good);
            tag.putDouble("bad", stat.bad);
            tag.putLong("tick", stat.tick);
            list.add(tag);
        });
        return list;
    }

    public static Adaptation load(ListTag list, Settings settings) {
        var adaptation = new Adaptation(settings);
        for (int i = 0; i < list.size() && adaptation.stats.size() < settings.capacity(); i++) {
            var tag = list.getCompound(i);
            double good = tag.getDouble("good");
            double bad = tag.getDouble("bad");
            if (tag.getString("key").isEmpty() || !tag.contains("tick", Tag.TAG_LONG) || !Double.isFinite(good)
                    || !Double.isFinite(bad) || good < 0 || bad < 0) {
                continue;
            }
            var stat = new Stat();
            stat.good = Math.min(good, 1_000_000);
            stat.bad = Math.min(bad, 1_000_000);
            stat.tick = tag.getLong("tick");
            adaptation.stats.put(tag.getString("key"), stat);
        }
        return adaptation;
    }
}
