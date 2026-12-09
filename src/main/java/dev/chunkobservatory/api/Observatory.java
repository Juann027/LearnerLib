package dev.chunkobservatory.api;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import dev.chunkobservatory.ChunkObservatory;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/** Public server-side API. Runtime and agent methods are confined to the owning server thread. */
public interface Observatory {
    static Observatory get(MinecraftServer server) {
        return ChunkObservatory.api(server);
    }

    record Activity(long ticks, long placed, long broken) {}
    record Limits(long budgetNanos, int maxCallbacks) {
        public Limits {
            if (budgetNanos < 50_000 || budgetNanos > 10_000_000 || maxCallbacks < 1 || maxCallbacks > 2048) {
                throw new IllegalArgumentException("Invalid AI budget");
            }
        }
    }
    record Stats(int agents, int callbacks, long nanos, long deferredTicks, int queuedRoutes, long rejectedRoutes) {}
    record Settings(int nearInterval, int farInterval, int range, boolean vision, boolean signals, boolean persistent) {
        public static final Settings DEFAULT = new Settings(4, 24, 32, true, true, true);
        /** For agents that need frequent decisions even when players are outside sensory range. */
        public static final Settings RESPONSIVE = new Settings(4, 10, 32, true, true, true);

        public Settings {
            if (nearInterval < 1 || farInterval < nearInterval || farInterval > 200 || range < 1 || range > 48) {
                throw new IllegalArgumentException("Invalid sensor or scheduling settings");
            }
        }
    }

    interface Agent {
        Mob mob();
        ServerLevel level();
        long now();
        Cognition.Blackboard blackboard();
        Evidence evidence();
        Movement.Driver movement();
        /** Selects candidates for this agent's enabled vision sensor. Called on the server thread. */
        void visionTargets(Class<? extends LivingEntity> type, Predicate<LivingEntity> filter);
        boolean observed(UUID subject);
        double healthFraction();
        int light();
        void wake();
        void detach();
        void publish(ResourceLocation group, Evidence.Observation observation);
        Evidence.Observation shared(ResourceLocation group);
    }

    record Route(RouteSearch.Status status, List<BlockPos> nodes) {
        public Route {
            nodes = List.copyOf(nodes);
        }
    }

    Agent attach(Mob mob, ResourceLocation id, Settings settings, Cognition.Action<Agent> program);
    Agent agent(Mob mob);
    SpatialProfile recent(UUID player);
    CompletionStage<Activity> activity(ServerLevel level, ChunkPos chunk, UUID player);
    CompletableFuture<Route> path(RouteSearch.Grid grid, RouteSearch.Mode mode, BlockPos start, BlockPos goal, int limit);
    void signal(ServerLevel level, UUID subject, Vec3 position, Evidence.Sense sense, int radius);
    Limits limits();
    void limits(Limits limits);
    Stats stats();
}
