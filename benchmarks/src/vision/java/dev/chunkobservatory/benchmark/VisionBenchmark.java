package dev.chunkobservatory.benchmark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Observatory;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.scores.Team;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = "chunkobservatory")
public final class VisionBenchmark {
    private static final List<Mob> entities = new ArrayList<>();
    private static final long[] times = new long[150];
    private static final long[] tickTimes = new long[150];
    private static long tickStart;
    private static int count = 100, tick = -40;
    private static int[] latency;
    private static int hiddenChecks, falsePositives;
    private static long initialBacklog;
    private static BlockPos start;
    private static ServerLevel level;
    private static Sheep prey;

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        level = event.getServer().overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, event.getServer());
        var spawn = level.getSharedSpawnPos();
        start = new BlockPos((spawn.getX() & ~15) + 2, spawn.getY() + 15, (spawn.getZ() & ~15) + 3);
        level.setChunkForced(start.getX() >> 4, start.getZ() >> 4, true);
        var board = level.getScoreboard();
        var team = board.getPlayerTeam("obs_vision");
        if (team == null) team = board.addPlayerTeam("obs_vision");
        team.setCollisionRule(Team.CollisionRule.NEVER);
    }

    private static <T extends Mob> T spawn(EntityType<T> type, int offset) {
        T mob = type.create(level);
        mob.moveTo(start.getX() + offset + .5, start.getY(), start.getZ() + .5, -90, 0);
        mob.setNoAi(true);
        mob.setPersistenceRequired();
        level.getScoreboard().addPlayerToTeam(mob.getScoreboardName(), level.getScoreboard().getPlayerTeam("obs_vision"));
        if (!level.addFreshEntity(mob)) throw new AssertionError("Spawn failed");
        entities.add(mob);
        return mob;
    }

    private static void wall(boolean closed) {
        var block = closed ? Blocks.STONE : Blocks.AIR;
        for (int y = 0; y < 3; y++) level.setBlockAndUpdate(start.east(3).above(y), block.defaultBlockState());
    }

    private static void setup(Observatory api) {
        latency = new int[count];
        Arrays.fill(latency, -1);
        hiddenChecks = falsePositives = 0;
        for (int x = 0; x <= 6; x++) level.setBlockAndUpdate(start.east(x).below(), Blocks.STONE.defaultBlockState());
        wall(true);
        prey = spawn(EntityType.SHEEP, 6);
        var neutral = spawn(EntityType.SHEEP, 2);
        var id = ResourceLocation.fromNamespaceAndPath("examplemod", "vision_load");
        for (int i = 0; i < count; i++) {
            int index = i;
            var agent = api.attach(spawn(EntityType.PIG, 0), id, Observatory.Settings.DEFAULT, a -> {
                boolean seen = a.observed(prey.getUUID());
                if (tick < 60) hiddenChecks++;
                if ((tick < 60 && seen) || a.observed(neutral.getUUID())) falsePositives++;
                if (tick >= 60 && seen && latency[index] < 0) latency[index] = tick + 1 - 60;
                return Cognition.Status.RUNNING;
            });
            agent.visionTargets(Sheep.class, s -> s == prey);
        }
        initialBacklog = api.stats().deferredTicks();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void pre(ServerTickEvent.Pre event) {
        tickStart = System.nanoTime();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (++tick < 0) return;
        var api = Observatory.get(event.getServer());
        if (tick == 0) setup(api);
        if (tick == 60) wall(false);
        if (tick >= 1 && tick <= 150) {
            times[tick - 1] = api.stats().nanos();
            tickTimes[tick - 1] = System.nanoTime() - tickStart;
        }
        if (tick != 150) return;
        Arrays.sort(latency);
        Arrays.sort(times);
        Arrays.sort(tickTimes);
        System.out.printf("OBS_VISION_LOAD agents=%d hiddenChecks=%d falsePositives=%d worst=%d p95=%d p99=%d aiP95ns=%d tickP95ns=%d deferredTicks=%d%n",
                count, hiddenChecks, falsePositives, latency[count - 1], latency[(95 * count - 1) / 100],
                latency[(99 * count - 1) / 100], times[142], tickTimes[142], api.stats().deferredTicks() - initialBacklog);
        if (latency[0] < 0 || falsePositives != 0 || hiddenChecks < count) throw new AssertionError("Vision load failed");
        for (var mob : entities) mob.discard();
        entities.clear();
        if (count == 500) event.getServer().halt(false);
        else {
            count = 500;
            tick = -20;
        }
    }
}
