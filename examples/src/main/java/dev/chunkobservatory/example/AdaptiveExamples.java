package dev.chunkobservatory.example;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.GeckoAnimation;
import dev.chunkobservatory.api.NavigationProfile;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.SpatialMemory;
import dev.chunkobservatory.api.Tactics;
import dev.chunkobservatory.api.TerrainAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * LearnerLib 2.2.0 integration examples. Every program is opt-in: attach it on the server thread to
 * entities your mod owns (for example in {@code EntityJoinLevelEvent}). The library supplies
 * perception, memory, navigation and tactical primitives; the rules (when to attack, how much
 * damage, which animations) stay in your mod. Replace "examplemod" with your namespace.
 */
public final class AdaptiveExamples {
    private AdaptiveExamples() {}

    private static Observatory api(Mob mob) {
        if (!(mob.level() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("Programs attach on the server");
        }
        return Observatory.get(level.getServer());
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("examplemod", path);
    }

    /** Where the agent believes a subject is, from its own evidence only. */
    private static Function<Observatory.Agent, Vec3> believed(Function<Observatory.Agent, UUID> subject) {
        return agent -> {
            var id = subject.apply(agent);
            var estimate = id == null ? null : agent.evidence().estimate(id, agent.now());
            return estimate == null ? null : estimate.position();
        };
    }

    // ------------------------------------------------------------------ intelligent hostile mob

    /**
     * Hunts players it has perceived: pursues while it sees them, investigates the last known
     * position when contact is lost, and gives up when the evidence is stale. It never reads player
     * positions directly: targets come from vision and sounds collected by the runtime.
     */
    public static Observatory.Agent hostile(Mob mob) {
        var target = Tactics.targets(Tactics::proximity, 0.1);
        var pursue = Tactics.pursue(target, Tactics.Pursuit.DEFAULT);
        var investigate = Tactics.investigate(Tactics.lead(target), Tactics.Search.DEFAULT);
        Cognition.Action<Observatory.Agent> program = agent -> {
            var subject = target.apply(agent);
            var estimate = subject == null ? null : agent.evidence().estimate(subject, agent.now());
            if (estimate == null) {
                return Cognition.Status.FAILURE;
            }
            if (estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                investigate.stop(agent);
                var status = pursue.tick(agent);
                // SUCCESS means "in reach": your mod decides whether and how to attack here.
                return status == Cognition.Status.FAILURE ? Cognition.Status.FAILURE : Cognition.Status.RUNNING;
            }
            pursue.stop(agent);
            return investigate.tick(agent);
        };
        var agent = api(mob).attach(mob, id("hostile"), Observatory.Settings.STANDARD, program);
        agent.visionTargets(ServerPlayer.class, player -> !((ServerPlayer) player).isCreative());
        Tactics.avoidRemembered(agent);
        return agent;
    }

    // ------------------------------------------------------------------ companion

    /**
     * Follows its owner, investigates where the owner was last seen when contact is lost, and steps
     * away from remembered danger first. The owner is identified by UUID so no entity reference is
     * kept across reconnects.
     */
    public static Observatory.Agent companion(Mob mob, UUID owner) {
        Objects.requireNonNull(owner);
        var follow = Tactics.pursue(agent -> owner, new Tactics.Pursuit(1.2, 3.0, 2.0));
        var search = Tactics.investigate(Tactics.lead(agent -> owner), new Tactics.Search(1.1, 6, 4, 80, 900, 0.02));
        Cognition.Action<Observatory.Agent> objective = agent -> {
            var estimate = agent.evidence().estimate(owner, agent.now());
            if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                search.stop(agent);
                if (follow.tick(agent) == Cognition.Status.SUCCESS) {
                    agent.movement().stop();
                }
                return Cognition.Status.RUNNING;
            }
            follow.stop(agent);
            search.tick(agent);
            return Cognition.Status.RUNNING;
        };
        var nearestDanger = (Function<Observatory.Agent, Vec3>) agent -> {
            var danger = agent.memory().nearest(SpatialMemory.Kind.DANGER, agent.level().dimension(),
                    agent.mob().blockPosition(), agent.now(), 0.5);
            return danger == null || !danger.pos().closerThan(agent.mob().blockPosition(), 3) ? null
                    : Vec3.atBottomCenterOf(danger.pos());
        };
        var program = Tactics.resumable(objective, agent -> nearestDanger.apply(agent) != null,
                Tactics.retreat(nearestDanger, 5, 1.2));
        var agent = api(mob).attach(mob, id("companion"), Observatory.Settings.COMPANION, program);
        agent.visionTargets(ServerPlayer.class, player -> player.getUUID().equals(owner));
        Tactics.avoidRemembered(agent);
        return agent;
    }

    // ------------------------------------------------------------------ territorial creature

    /**
     * Patrols the corners of its territory, investigates sounds inside it and returns to its den.
     * Only the den and the territory given here are known to the creature; it does not receive any
     * player telemetry. Report block breaks in the territory with {@link Observatory#signal}.
     */
    public static Observatory.Agent territorial(Mob mob, BlockPos center, int radius, BlockPos den) {
        var corners = List.of(center.offset(radius, 0, radius), center.offset(-radius, 0, radius),
                center.offset(-radius, 0, -radius), center.offset(radius, 0, -radius));
        var patrol = Tactics.patrol(corners, 1.0, 40);
        var intruder = Tactics.targets((agent, estimate) ->
                estimate.position().distanceTo(Vec3.atCenterOf(center)) <= radius + 4 ? estimate.confidence() : -1, 0.1);
        var investigate = Tactics.investigate(Tactics.lead(intruder), new Tactics.Search(1.1, 4, 3, 60, 600, 0.05));
        var home = Tactics.guard(agent -> den, 2, 1.0);
        // priority (not selector) so a wounded creature abandons patrol or investigation at once.
        Cognition.Action<Observatory.Agent> program = Cognition.priority(List.of(
                Cognition.branch(agent -> agent.healthFraction() < 0.4, home),
                Cognition.branch(agent -> intruder.apply(agent) != null, investigate),
                Cognition.branch(agent -> true, patrol)));
        var agent = api(mob).attach(mob, id("territorial"), Observatory.Settings.STANDARD, program);
        agent.memory().remember(SpatialMemory.Kind.SAFE, mob.level().dimension(), den, SpatialMemory.Source.PROVIDED, 1,
                agent.now(), SpatialMemory.MAX_LIFETIME);
        Tactics.avoidRemembered(agent);
        return agent;
    }

    // ------------------------------------------------------------------ tactical boss

    /**
     * Boss with learned strategy selection: charge, flank with its minions' squad, or hold a ranged
     * distance. Failed strategies lose priority (bounded, decaying) and the boss retreats to recover
     * at low health. Optional GeckoLib animations are triggered when GeckoLib is installed.
     */
    public static Observatory.Agent boss(Mob mob) {
        var target = Tactics.targets(Tactics::proximity, 0.2);
        var where = believed(target);
        var squad = id("boss_guard");
        var choices = Cognition.utility(List.of(
                Tactics.learned("charge", agent -> 1.0, animated("charge", Tactics.pursue(target, Tactics.Pursuit.DEFAULT))),
                Tactics.learned("flank", agent -> 0.8, animated("walk", Tactics.flank(where, agent -> agent.squad(squad), 6, 1.1))),
                Tactics.learned("ranged", agent -> 0.7, animated("aim", Tactics.keepDistance(where, 8, 14, 1.0)))), 0.05);
        var program = Cognition.priority(List.of(
                Cognition.branch(agent -> agent.healthFraction() < 0.25, animated("retreat", Tactics.retreat(where, 16, 1.3))),
                Cognition.branch(agent -> where.apply(agent) != null, choices)));
        var agent = api(mob).attach(mob, id("boss"), Observatory.Settings.TACTICAL, program);
        agent.visionTargets(ServerPlayer.class, player -> !player.isSpectator());
        agent.engage(1200);
        Tactics.avoidRemembered(agent);
        return agent;
    }

    /** Plays an animation through the optional GeckoLib bridge when an action starts. No-op without GeckoLib. */
    private static Cognition.Action<Observatory.Agent> animated(String animation, Cognition.Action<Observatory.Agent> action) {
        return new Cognition.Action<>() {
            boolean running;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                if (!running) {
                    running = true;
                    GeckoAnimation.trigger(agent.mob(), "main", animation);
                }
                var status = action.tick(agent);
                if (status != Cognition.Status.RUNNING) {
                    running = false;
                }
                return status;
            }

            @Override public void stop(Observatory.Agent agent) {
                running = false;
                action.stop(agent);
            }
        };
    }

    // ------------------------------------------------------------------ intruder (2.4.0)

    /**
     * A zombie-like intruder that stalks players it has seen: it follows out of their sight, hides
     * when watched, closes in from behind and investigates the last known position when contact is
     * lost. When the way is shut it breaks soft blocks, digs down and bridges or pillars with a small
     * stock of cobblestone. Terrain changes go through the library's checks: {@code mobGriefing},
     * protected blocks, block entities, the {@code chunkobservatory:never_modify} tag, the server
     * limits and any {@link TerrainAccess.Guard} a protection mod registers. Drops fall on the ground.
     */
    public static Observatory.Agent intruder(Mob mob) {
        var target = Tactics.targets(Tactics::proximity, 0.1);
        var stalk = Tactics.stalk(target, Tactics.Stalking.DEFAULT);
        var investigate = Tactics.investigate(Tactics.lead(target), Tactics.Search.DEFAULT);
        Cognition.Action<Observatory.Agent> program = agent -> {
            var subject = target.apply(agent);
            var estimate = subject == null ? null : agent.evidence().estimate(subject, agent.now());
            if (estimate == null) {
                return Cognition.Status.FAILURE;
            }
            if (estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                investigate.stop(agent);
                // SUCCESS means "in reach behind the target": your mod decides how to attack.
                return stalk.tick(agent) == Cognition.Status.FAILURE ? Cognition.Status.FAILURE : Cognition.Status.RUNNING;
            }
            stalk.stop(agent);
            return investigate.tick(agent);
        };
        var agent = api(mob).attach(mob, id("intruder"), Observatory.Settings.STANDARD, program);
        agent.visionTargets(ServerPlayer.class, player -> !((ServerPlayer) player).isCreative());
        agent.movement().terrain(intruderTerrain());
        return agent;
    }

    /** Soft blocks only (dirt, sand, wood, leaves...), digging allowed, 32 cobblestone per intruder. */
    static TerrainAccess intruderTerrain() {
        return TerrainAccess.breaking(state -> {
                    float hardness = state.getBlock().defaultDestroyTime();
                    return hardness >= 0 && hardness <= 2.0f;
                })
                .withDigging(true)
                .withPlacing(TerrainAccess.BlockSupply.counted(Blocks.COBBLESTONE.defaultBlockState(), 32))
                .withMaxChanges(12);
    }

    // ------------------------------------------------------------------ custom navigation profile

    /**
     * Custom navigation profile for a modded creature: a wide, tall body that can step one full block,
     * survives five-block drops and may open wooden doors only inside the given area.
     */
    public static void heavyWalker(Observatory.Agent agent, BlockPos village, int radius) {
        var profile = NavigationProfile.of(agent.mob())
                .withBody(1.8, 2.6)
                .withStepHeight(1.0)
                .withSafeDrop(5)
                .withDoors(pos -> pos.closerThan(village, radius));
        agent.movement().profile(profile);
    }
}
