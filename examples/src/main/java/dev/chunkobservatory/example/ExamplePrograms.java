package dev.chunkobservatory.example;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

/** Opt-in programs for ground mobs. Register them on the server for entities your mod owns. */
public final class ExamplePrograms {
    private ExamplePrograms() {}

    public static Handle companion(Mob mob, Supplier<? extends LivingEntity> owner) {
        Objects.requireNonNull(owner);
        return attach(mob, "companion", () -> {
            var target = owner.get();
            return target != null && target.isAlive() && target.level() == mob.level()
                    && mob.distanceToSqr(target) > 4 ? target.blockPosition() : null;
        });
    }

    public static Handle shelter(Mob mob, BooleanSupplier threatened, BlockPos shelter) {
        Objects.requireNonNull(threatened);
        BlockPos destination = shelter.immutable();
        return attach(mob, "shelter", () -> threatened.getAsBoolean() ? destination : null);
    }

    public static Handle patrol(Mob mob, List<BlockPos> route) {
        var stops = route.stream().map(BlockPos::immutable).toList();
        if (stops.size() < 2) throw new IllegalArgumentException("Patrol needs at least two stops");
        return attach(mob, "patrol", new Supplier<>() {
            int next;
            @Override public BlockPos get() {
                if (mob.blockPosition().equals(stops.get(next))) next = (next + 1) % stops.size();
                return stops.get(next);
            }
        });
    }

    private static Handle attach(Mob mob, String name, Supplier<BlockPos> destination) {
        if (!(mob.level() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("Examples require a server-side mob");
        }
        var api = Observatory.get(level.getServer());
        var lease = new MovementGoal();
        var program = new Cognition.Action<Observatory.Agent>() {
            @Override public Cognition.Status tick(Observatory.Agent agent) {
                lease.target = destination.get();
                if (lease.target == null) {
                    agent.movement().stop();
                } else if (lease.ownsMovement) {
                    agent.movement().moveTo(lease.target, RouteSearch.Mode.GROUND, 1.2);
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                lease.target = null;
                mob.goalSelector.removeGoal(lease);
            }
        };
        var settings = new Observatory.Settings(4, 4, 32, false, false, false);
        lease.agent = api.attach(mob, ResourceLocation.fromNamespaceAndPath("examplemod", name), settings, program);
        mob.goalSelector.addGoal(2, lease);
        return new Handle(lease.agent, lease);
    }

    public static final class Handle {
        private final Observatory.Agent agent;
        private final MovementGoal lease;

        private Handle(Observatory.Agent agent, MovementGoal lease) {
            this.agent = agent;
            this.lease = lease;
        }

        public Movement.State state() { return agent.movement().state(); }
        public boolean controlsMovement() { return lease.ownsMovement; }
        public void detach() { agent.detach(); }
    }

    private static final class MovementGoal extends Goal {
        private Observatory.Agent agent;
        private BlockPos target;
        private boolean ownsMovement;

        private MovementGoal() {
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override public boolean canUse() { return target != null; }
        @Override public boolean canContinueToUse() { return canUse(); }

        @Override public void start() {
            agent.mob().getNavigation().stop();
            ownsMovement = true;
            agent.wake();
        }

        @Override public void stop() {
            ownsMovement = false;
            agent.movement().stop();
        }
    }
}
