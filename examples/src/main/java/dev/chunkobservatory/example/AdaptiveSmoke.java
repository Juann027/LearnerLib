package dev.chunkobservatory.example;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Evidence;
import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * In-world check of {@link AdaptiveExamples}, next to {@link ExampleSmoke}'s arena. Agents only learn
 * about targets through {@link Observatory#signal} (sounds), never through direct position reads;
 * nothing is teleported. Hostile, companion and boss vision of players is not exercised here
 * (no player joins this server).
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class AdaptiveSmoke {
    private static final int END = 900;
    static final int AGENTS = 5;
    private static ServerLevel level;
    private static BlockPos o;
    private static int tick = -40;
    private static boolean done;
    private static Pig keeper, hunter, boss, quarry, wideWalker, blockedWalker;
    private static Observatory.Agent keeperAgent, hunterAgent, bossAgent, wideAgent, blockedAgent;
    private static BlockPos center, den, noise, huntNoise, wideGoal, blockedGoal;
    private static boolean patrolled, heard, investigated, returned, hunted, bossApproached, bossEngaged;
    private static boolean wideProfile;
    private static double bossStart;

    static boolean done() {
        return done;
    }

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        if (IntruderPlaytest.ENABLED) return; // Manual play test: no automatic checks, no halt.
        level = event.getServer().overworld();
        var spawn = level.getSharedSpawnPos();
        int x = spawn.getX() >> 4, z = spawn.getZ() >> 4;
        o = new BlockPos((x << 4) + 3, spawn.getY() + 12, ((z + 1) << 4) + 2);
        for (int cx = x; cx <= x + 2; cx++) {
            for (int cz = z + 1; cz <= z + 2; cz++) {
                level.setChunkForced(cx, cz, true);
            }
        }
    }

    private static Pig spawn(BlockPos pos, boolean stationary) {
        var pig = EntityType.PIG.create(level);
        pig.goalSelector.removeAllGoals(goal -> true);
        pig.targetSelector.removeAllGoals(goal -> true);
        pig.setNoAi(stationary);
        pig.setPersistenceRequired();
        var c = Vec3.atBottomCenterOf(pos);
        pig.moveTo(c.x, c.y, c.z, -90, 0);
        pig.setOnGround(true);
        if (!level.addFreshEntity(pig)) throw new AssertionError("Could not spawn adaptive example pig");
        return pig;
    }

    private static void wall(int x0, int x1, int z) {
        for (int x = x0; x <= x1; x++) {
            for (int y = 0; y < 3; y++) level.setBlockAndUpdate(o.offset(x, y, z), Blocks.STONE.defaultBlockState());
        }
    }

    private static Observatory.Agent walker(Pig pig, BlockPos goal, boolean wide) {
        var agent = Observatory.get(level.getServer()).attach(pig,
                ResourceLocation.fromNamespaceAndPath("examplemod", wide ? "heavy_walker" : "heavy_walker_blocked"),
                Observatory.Settings.STANDARD, new Cognition.Action<>() {
                    boolean sent;
                    @Override public Cognition.Status tick(Observatory.Agent a) {
                        if (!sent) {
                            sent = true;
                            a.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                        }
                        return Cognition.Status.RUNNING;
                    }
                });
        AdaptiveExamples.heavyWalker(agent, goal, 64);
        return agent;
    }

    @SubscribeEvent
    public static void post(ServerTickEvent.Post event) {
        if (IntruderPlaytest.ENABLED) return; // Manual play test: no automatic checks, no halt.
        if (done || ++tick < 0) return;
        if (tick == 0) {
            for (int x = 0; x <= 30; x++) {
                for (int z = 0; z <= 13; z++) level.setBlockAndUpdate(o.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            }
            // Territorial creature: patrols a radius-3 square, investigates a sound, returns to its den.
            center = o.offset(5, 0, 6);
            den = o.offset(1, 0, 1);
            noise = center.offset(0, 0, 6);
            keeper = spawn(center, false);
            keeperAgent = AdaptiveExamples.territorial(keeper, center, 3, den);
            // Hostile: hears an unseen subject and investigates the sound's position.
            hunter = spawn(o.offset(12, 0, 2), false);
            huntNoise = o.offset(12, 0, 11);
            hunterAgent = AdaptiveExamples.hostile(hunter);
            // Boss: hears a stationary pig and runs its learned strategy choice toward it.
            boss = spawn(o.offset(16, 0, 2), false);
            quarry = spawn(o.offset(16, 0, 11), true);
            bossAgent = AdaptiveExamples.boss(boss);
            bossStart = boss.position().distanceTo(quarry.position());
            // Custom navigation profile (1.8 x 2.6 body): a two-wide gap fits, a one-wide gap does not.
            for (int z = 0; z <= 13; z++) {
                wall(18, 18, z);
                wall(24, 24, z);
            }
            wall(19, 23, 6);
            for (int y = 0; y < 3; y++) {
                level.setBlockAndUpdate(o.offset(20, y, 6), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(o.offset(21, y, 6), Blocks.AIR.defaultBlockState());
            }
            wall(25, 30, 6);
            for (int y = 0; y < 3; y++) level.setBlockAndUpdate(o.offset(27, y, 6), Blocks.AIR.defaultBlockState());
            wideGoal = o.offset(20, 0, 11);
            blockedGoal = o.offset(27, 0, 11);
            wideWalker = spawn(o.offset(20, 0, 2), false);
            blockedWalker = spawn(o.offset(27, 0, 2), false);
            wideAgent = walker(wideWalker, wideGoal, true);
            blockedAgent = walker(blockedWalker, blockedGoal, false);
            wideProfile = wideAgent.movement().profile().width() == 1.8 && wideAgent.movement().profile().stepHeight() == 1.0;
        }
        var api = Observatory.get(event.getServer());
        if (tick == 10) api.signal(level, UUID.randomUUID(), Vec3.atBottomCenterOf(huntNoise), Evidence.Sense.HEARING, 24);
        if (tick % 60 == 10 && tick < 600) api.signal(level, quarry.getUUID(), quarry.position(), Evidence.Sense.HEARING, 24);
        if (tick == 250) {
            api.signal(level, UUID.randomUUID(), Vec3.atBottomCenterOf(noise), Evidence.Sense.HEARING, 24);
            heard = true;
        }
        if (tick == 520) keeper.setHealth(keeper.getMaxHealth() * 0.3F);
        if (tick < 250) {
            for (var corner : List.of(center.offset(3, 0, 3), center.offset(-3, 0, 3), center.offset(-3, 0, -3), center.offset(3, 0, -3))) {
                patrolled |= within(keeper, corner, 1.5);
            }
        }
        if (heard && tick < 520) investigated |= within(keeper, noise, 2.5);
        if (tick > 520) returned |= within(keeper, den, 2.5);
        hunted |= within(hunter, huntNoise, 3.0);
        bossApproached |= boss.position().distanceTo(quarry.position()) < Math.min(6, bossStart - 3);
        bossEngaged |= api.metrics().engaged() > 0;
        if (tick == END) {
            var failures = new ArrayList<String>();
            if (!patrolled) failures.add("territorial-patrol");
            if (!investigated) failures.add("territorial-investigate");
            if (!returned) failures.add("territorial-den");
            if (!hunted) failures.add("hostile-investigate");
            if (!bossApproached) failures.add("boss-approach");
            if (!bossEngaged) failures.add("boss-engaged");
            if (!wideProfile) failures.add("profile-applied");
            if (!within(wideWalker, wideGoal, 1.5)) failures.add("wide-two-gap");
            if (blockedWalker.getZ() > o.getZ() + 6) failures.add("wide-one-gap-crossed");
            if (blockedAgent.movement().failure() == Movement.Failure.NONE) failures.add("wide-one-gap-no-failure");
            if (!failures.isEmpty()) throw new AssertionError("Adaptive examples failed " + failures);
            System.out.println("OBS_ADAPTIVE_EXAMPLES PASS territorial(patrol,investigate,den) hostile(sound) boss(approach,engaged) "
                    + "profile(two-gap pass, one-gap " + blockedAgent.movement().failure() + ") "
                    + "bossKeys=" + bossAgent.adaptation().size());
            for (var agent : List.of(keeperAgent, hunterAgent, bossAgent, wideAgent, blockedAgent)) agent.detach();
            done = true;
        }
    }

    private static boolean within(Pig pig, BlockPos position, double range) {
        return pig.position().distanceToSqr(Vec3.atBottomCenterOf(position)) <= range * range;
    }
}
