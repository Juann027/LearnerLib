package dev.chunkobservatory.example;

import java.util.EnumSet;
import java.util.List;

import dev.chunkobservatory.api.Movement;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = "chunkobservatory")
public final class ExampleSmoke {
    private static ServerLevel level;
    private static BlockPos origin;
    private static int tick = -40;
    private static boolean threatened;
    private static ExamplePrograms.Handle shelter, companion, patrol;
    private static Pig animal, follower, guard;
    private static Pig watcher, prey, neutral;
    private static Observatory.Agent sensor;
    private static boolean sawBeforeWall, sawAfterWall;
    private static int hiddenChecks;

    private static void startVisionTest() {
        var lane = origin.south(9);
        watcher = spawn(lane, true);
        neutral = spawn(lane.east(2), true);
        prey = spawn(lane.east(6), true);
        sensor = Observatory.get(level.getServer()).attach(watcher,
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("examplemod", "vision"),
                new Observatory.Settings(1, 1, 8, true, false, false), agent -> {
                    if (agent.observed(neutral.getUUID()) || agent.observed(watcher.getUUID())) {
                        throw new AssertionError("Vision accepted an excluded entity");
                    }
                    boolean visible = agent.observed(prey.getUUID());
                    if (tick < 30) sawBeforeWall |= visible;
                    else if (tick < 65) {
                        hiddenChecks++;
                        if (visible) throw new AssertionError("Vision detected prey through stone");
                    } else sawAfterWall |= visible;
                    return dev.chunkobservatory.api.Cognition.Status.RUNNING;
                });
        sensor.visionTargets(Pig.class, target -> target == prey);
    }

    // 2.4.0 intruder: the example's terrain settings dig a zombie out of a sealed dirt room.
    private static Zombie intruder;
    private static Movement.Driver intruderDriver;
    private static BlockPos intruderGoal;
    private static boolean intruderOut;

    private static void startIntruderTest() {
        var room = origin.offset(2, 0, 13);
        for (int x = 0; x <= 9; x++) {
            for (int z = 11; z <= 15; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            }
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    boolean inside = dx == 0 && dz == 0 && dy < 2;
                    level.setBlockAndUpdate(room.offset(dx, dy, dz), (inside ? Blocks.AIR : Blocks.DIRT).defaultBlockState());
                }
            }
        }
        intruder = EntityType.ZOMBIE.create(level);
        intruder.goalSelector.removeAllGoals(goal -> true);
        intruder.targetSelector.removeAllGoals(goal -> true);
        intruder.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        intruder.setPersistenceRequired();
        var center = Vec3.atBottomCenterOf(room);
        intruder.moveTo(center.x, center.y, center.z, 0, 0);
        if (!level.addFreshEntity(intruder)) throw new AssertionError("Could not spawn example intruder");
        intruderGoal = room.east(5);
        intruderDriver = new Movement.Driver(intruder);
        intruderDriver.terrain(AdaptiveExamples.intruderTerrain());
        intruderDriver.moveTo(intruderGoal, RouteSearch.Mode.GROUND, 1.0);
    }

    private static boolean paused, released, companionArrived, sheltered, patrolOut, patrolReturn;

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        if (IntruderPlaytest.ENABLED) return; // Manual play test: no automatic checks, no halt.
        level = event.getServer().overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, event.getServer());
        event.getServer().tickRateManager().setTickRate(100);
        var spawn = level.getSharedSpawnPos();
        int x = spawn.getX() >> 4, z = spawn.getZ() >> 4;
        origin = new BlockPos((x << 4) + 3, spawn.getY() + 12, (z << 4) + 4);
        level.setChunkForced(x, z, true);
        level.setChunkForced(x + 1, z, true);
        level.setChunkForced(x, z + 1, true);
        level.setChunkForced(x + 1, z + 1, true);
    }

    private static Pig spawn(BlockPos pos, boolean stationary) {
        var pig = EntityType.PIG.create(level);
        pig.goalSelector.removeAllGoals(goal -> true);
        pig.targetSelector.removeAllGoals(goal -> true);
        pig.setNoAi(stationary);
        pig.setPersistenceRequired();
        var center = Vec3.atBottomCenterOf(pos);
        pig.moveTo(center.x, center.y, center.z, -90, 0);
        pig.setOnGround(true);
        if (!level.addFreshEntity(pig)) throw new AssertionError("Could not spawn example pig");
        return pig;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void post(ServerTickEvent.Post event) {
        if (IntruderPlaytest.ENABLED) return; // Manual play test: no automatic checks, no halt.
        if (tick > 220) {
            // The 2.2.0 examples share the server; halt once they have reported.
            if (AdaptiveSmoke.done()) event.getServer().halt(false);
            return;
        }
        if (++tick < 0) return;
        if (tick == 0) {
            for (int x = 0; x <= 16; x++) {
                for (int z = 0; z <= 9; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                }
            }
            startVisionTest();
            startIntruderTest();
            animal = spawn(origin.south(1), false);
            follower = spawn(origin.south(4), false);
            guard = spawn(origin.south(7), false);
            var owner = spawn(origin.south(4).east(11), true);
            shelter = ExamplePrograms.shelter(animal, () -> threatened, origin.south(1).east(10));
            companion = ExamplePrograms.companion(follower, () -> owner);
            patrol = ExamplePrograms.patrol(guard, List.of(origin.south(7).east(10), origin.south(7)));
            animal.goalSelector.addGoal(0, new Goal() {
                { setFlags(EnumSet.of(Flag.MOVE)); }
                @Override public boolean canUse() { return tick >= 20 && tick < 50; }
            });
        }
        if (tick == 30 || tick == 65) {
            var wall = origin.south(9).east(3);
            var block = tick == 30 ? Blocks.STONE : Blocks.AIR;
            level.setBlockAndUpdate(wall, block.defaultBlockState());
            level.setBlockAndUpdate(wall.above(), block.defaultBlockState());
        }
        if (!intruderOut) {
            intruderDriver.advance(level, 32);
            intruderOut = intruder.position().distanceToSqr(Vec3.atBottomCenterOf(intruderGoal)) <= 0.81;
        }
        if (tick == 5) threatened = true;
        if (tick >= 23 && tick < 50 && !shelter.controlsMovement() && shelter.state() == Movement.State.IDLE) paused = true;
        if (tick >= 53 && shelter.controlsMovement()) released = true;
        sheltered |= within(animal, origin.south(1).east(10), 0.75);
        companionArrived |= within(follower, origin.south(4).east(11), 2.0);
        patrolOut |= within(guard, origin.south(7).east(10), 0.75);
        patrolReturn |= patrolOut && within(guard, origin.south(7), 0.75);
        if (tick == 220) {
            if (!(paused && released && sheltered && companionArrived && patrolReturn)) {
                throw new AssertionError("Examples failed " + List.of(paused, released, sheltered, companionArrived, patrolOut, patrolReturn));
            }
            if (!(sawBeforeWall && hiddenChecks > 0 && sawAfterWall)) throw new AssertionError("Vision phases failed");
            if (!intruderOut) {
                throw new AssertionError("Intruder did not dig out " + intruderDriver.state() + " " + intruderDriver.terrainRefusal());
            }
            intruderDriver.stop();
            intruder.discard();
            System.out.println("OBS_INTRUDER PASS dug-out room");
            System.out.println("OBS_VISION PASS acquisition occlusion filter reacquisition hiddenChecks=" + hiddenChecks);
            sensor.detach();
            shelter.detach();
            companion.detach();
            patrol.detach();
            if (Observatory.get(event.getServer()).stats().agents() != (AdaptiveSmoke.done() ? 0 : AdaptiveSmoke.AGENTS)) {
                throw new AssertionError("Detached examples left managed agents");
            }
            System.out.println("OBS_EXAMPLES PASS shelter companion patrol vanilla-move-preemption detach");
            tick++;
        }
    }

    private static boolean within(Pig pig, BlockPos position, double range) {
        return pig.position().distanceToSqr(Vec3.atBottomCenterOf(position)) <= range * range;
    }
}
