package dev.chunkobservatory;

import dev.chunkobservatory.api.Observatory;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Server-wide scheduler settings, read when a server starts. The defaults are the library's
 * built-in values, so a missing or untouched file changes nothing. Mods can still change every
 * value at runtime through {@link Observatory}; commands change them until the server stops.
 */
final class ObservatoryConfig {
    static final ModConfigSpec SPEC;
    static final ModConfigSpec.IntValue MAX_AGENTS;
    static final ModConfigSpec.IntValue BUDGET_MICROS;
    static final ModConfigSpec.IntValue MAX_CALLBACKS;
    static final ModConfigSpec.BooleanValue DEGRADATION;

    static {
        var builder = new ModConfigSpec.Builder();
        builder.push("scheduler");
        MAX_AGENTS = builder
                .comment("Most agents that may be registered at once. Registration is refused above it;",
                        "per-tick work is bounded separately by budgetMicros and maxCallbacks.")
                .defineInRange("maxAgents", Observatory.DEFAULT_MAX_AGENTS, 1, Observatory.MAX_AGENTS_CEILING);
        BUDGET_MICROS = builder
                .comment("Time the scheduler may spend serving agents in one server tick, in microseconds.")
                .defineInRange("budgetMicros", 2000, 50, 10_000);
        MAX_CALLBACKS = builder
                .comment("Most agent serves (decisions and movement steps) in one server tick.")
                .defineInRange("maxCallbacks", 256, 1, 2048);
        DEGRADATION = builder
                .comment("Under sustained overload, slow the decisions of far, idle agents until the load clears.")
                .define("degradation", false);
        builder.pop();
        SPEC = builder.build();
    }

    private ObservatoryConfig() {}

    /** Applies the configured values; leaves the built-in defaults when the file is not loaded. */
    static void apply(Observatory runtime, java.util.function.BiConsumer<String, Throwable> error) {
        try {
            runtime.maxAgents(MAX_AGENTS.get());
            runtime.limits(new Observatory.Limits(BUDGET_MICROS.get() * 1000L, MAX_CALLBACKS.get()));
            runtime.degradation(DEGRADATION.get());
        } catch (IllegalStateException notLoaded) {
            error.accept("Chunk Observatory config not loaded; using built-in scheduler defaults", notLoaded);
        }
    }
}
