package dev.chunkobservatory;

import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.TerrainAccess;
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
    static final ModConfigSpec.BooleanValue ADAPTIVE;
    static final ModConfigSpec.IntValue ADAPTIVE_BUDGET_MICROS;
    static final ModConfigSpec.IntValue ADAPTIVE_MAX_CALLBACKS;
    static final ModConfigSpec.IntValue ADAPTIVE_TARGET_MICROS;
    static final ModConfigSpec.IntValue ADAPTIVE_TARGET_WAIT;
    static final ModConfigSpec.BooleanValue TERRAIN_ENABLED;
    static final ModConfigSpec.IntValue TERRAIN_CHANGES_PER_TICK;
    static final ModConfigSpec.IntValue TERRAIN_AGENT_COOLDOWN;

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
        ADAPTIVE = builder
                .comment("Raise the per-tick limits toward the adaptive ones while agents wait and the server",
                        "tick stays under adaptiveTargetTickMicros; cut them back when it goes over.")
                .define("adaptive", false);
        ADAPTIVE_BUDGET_MICROS = builder
                .comment("Highest per-tick time budget adaptive limits may reach, in microseconds.")
                .defineInRange("adaptiveBudgetMicros", 8000, 50, 10_000);
        ADAPTIVE_MAX_CALLBACKS = builder
                .comment("Highest per-tick serve limit adaptive limits may reach.")
                .defineInRange("adaptiveMaxCallbacks", 1024, 1, 2048);
        ADAPTIVE_TARGET_MICROS = builder
                .comment("Server tick time that adaptive limits keep under, in microseconds (50000 is one tick at 20 TPS).")
                .defineInRange("adaptiveTargetTickMicros", 40_000, 1000, 200_000);
        ADAPTIVE_TARGET_WAIT = builder
                .comment("Adaptive limits rise only while some agent has waited at least this many ticks past its turn.")
                .defineInRange("adaptiveTargetWaitTicks", 3, 1, 100);
        builder.pop();
        builder.push("terrain");
        TERRAIN_ENABLED = builder
                .comment("Allow mobs whose mod gave them terrain access to break and place blocks on their way.",
                        "false refuses every such change on this server. Mob griefing rules apply either way.")
                .define("enabled", TerrainAccess.Limits.DEFAULT.enabled());
        TERRAIN_CHANGES_PER_TICK = builder
                .comment("Most blocks such mobs may break or place in one level per server tick.")
                .defineInRange("changesPerTick", TerrainAccess.Limits.DEFAULT.changesPerTick(), 1, 256);
        TERRAIN_AGENT_COOLDOWN = builder
                .comment("Shortest gap, in ticks, between two block changes by the same mob.")
                .defineInRange("agentCooldownTicks", TerrainAccess.Limits.DEFAULT.agentCooldownTicks(), 0, 1200);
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
            runtime.adaptive(ADAPTIVE.get() ? new Observatory.Adaptive(new Observatory.Limits(
                    ADAPTIVE_BUDGET_MICROS.get() * 1000L, ADAPTIVE_MAX_CALLBACKS.get()),
                    ADAPTIVE_TARGET_MICROS.get() * 1000L, ADAPTIVE_TARGET_WAIT.get()) : null);
            TerrainAccess.limits(new TerrainAccess.Limits(TERRAIN_ENABLED.get(), TERRAIN_CHANGES_PER_TICK.get(),
                    TERRAIN_AGENT_COOLDOWN.get()));
        } catch (IllegalStateException notLoaded) {
            error.accept("Chunk Observatory config not loaded; using built-in scheduler defaults", notLoaded);
        }
    }
}
