package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dedicated-server checks of terrain changes (since 2.4.0-dev; development only, not packaged). Vanilla
 * zombies without their own goals are driven by {@link Movement.Driver}s with a {@link TerrainAccess}.
 * Each check prints {@code OBS_TERRAIN name,pass,detail}; the run ends with {@code OBS_TERRAIN PASS} only
 * when every check passed, then stops the server.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class TerrainSuite {
    private static final int Y = 120;
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static MinecraftServer server;
    private static ServerLevel level;
    private static BlockPos base;
    private static final List<Check> checks = new ArrayList<>();
    private static int index = -1;
    private static int wait = 40;
    private static int passed, failed;

    private abstract static class Check {
        final String name;
        final BlockPos o;
        final List<Zombie> zombies = new ArrayList<>();
        final List<Movement.Driver> drivers = new ArrayList<>();
        final List<BlockPos> goals = new ArrayList<>();
        int ticks;

        Check(String name, BlockPos o) {
            this.name = name;
            this.o = o;
        }

        abstract void prepare();

        int limit() {
            return 1600;
        }

        /** True when finished. */
        boolean tick() {
            for (var driver : drivers) {
                driver.advance(level, 32);
            }
            return arrivedAll();
        }

        boolean arrivedAll() {
            for (int i = 0; i < zombies.size(); i++) {
                if (!near(zombies.get(i), goals.get(i), 0.9)) return false;
            }
            return true;
        }

        abstract void finish(boolean timedOut);

        void add(BlockPos at, BlockPos goal, TerrainAccess access) {
            var zombie = zombie(at);
            var driver = new Movement.Driver(zombie);
            driver.terrain(access);
            driver.moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
            zombies.add(zombie);
            drivers.add(driver);
            goals.add(goal);
        }

        void cleanup() {
            for (var driver : drivers) driver.stop();
            for (var zombie : zombies) zombie.discard();
        }

        void report(boolean pass, String detail, Object... args) {
            if (pass) passed++; else failed++;
            System.out.printf(Locale.ROOT, "OBS_TERRAIN %s,%s,%s%n", name, pass,
                    String.format(Locale.ROOT, detail, args).replace(',', ';'));
        }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        server = event.getServer();
        level = server.overworld();
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.setDayTime(18_000);
        var spawn = level.getSharedSpawnPos();
        base = new BlockPos(((spawn.getX() >> 4) + 24) << 4, Y, ((spawn.getZ() >> 4) + 24) << 4);
        checks.add(new Escape(base));
        checks.add(new Protected(base.offset(0, 0, 32)));
        checks.add(new Dig(base.offset(0, 0, 64)));
        checks.add(new Bridge(base.offset(0, 0, 96)));
        checks.add(new Pillar(base.offset(0, 0, 128)));
        checks.add(new Stalk(base.offset(0, 0, 160)));
    }

    @SubscribeEvent
    public static void post(ServerTickEvent.Post event) {
        if (server == null || index >= checks.size()) {
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        if (index >= 0) {
            var check = checks.get(index);
            boolean finished, timedOut = false;
            try {
                finished = check.tick();
                if (!finished && ++check.ticks > check.limit()) {
                    finished = timedOut = true;
                }
                if (finished) check.finish(timedOut);
            } catch (RuntimeException | AssertionError error) {
                check.report(false, "error %s", error);
                finished = true;
            }
            if (!finished) {
                return;
            }
            check.cleanup();
        }
        if (++index == checks.size()) {
            System.out.printf(Locale.ROOT, "OBS_TERRAIN_DONE passed=%d failed=%d broken=%d placed=%d refused=%d searches=%d%n",
                    passed, failed, TerrainWork.totalBroken, TerrainWork.totalPlaced, TerrainWork.totalRefused,
                    TerrainWork.totalSearches);
            if (failed == 0) {
                System.out.println("OBS_TERRAIN PASS");
            }
            server.halt(false);
            return;
        }
        var next = checks.get(index);
        force(next.o.offset(-8, 0, -8), next.o.offset(48, 0, 24));
        next.prepare();
        wait = 20;
    }

    // ---- helpers

    private static void force(BlockPos from, BlockPos to) {
        for (int cx = from.getX() >> 4; cx <= to.getX() >> 4; cx++) {
            for (int cz = from.getZ() >> 4; cz <= to.getZ() >> 4; cz++) {
                level.setChunkForced(cx, cz, true);
            }
        }
    }

    private static void fill(BlockPos a, BlockPos b, BlockState state) {
        for (var pos : BlockPos.betweenClosed(a, b)) {
            level.setBlock(pos, state, 2);
        }
    }

    /** A one-cell room two blocks tall with its feet at {@code at}, walled and roofed with stone. */
    private static void room(BlockPos at) {
        fill(at.offset(-1, 0, -1), at.offset(1, 2, 1), STONE);
        fill(at, at.above(), AIR);
    }

    private static Zombie zombie(BlockPos pos) {
        var zombie = EntityType.ZOMBIE.create(level);
        zombie.goalSelector.removeAllGoals(goal -> true);
        zombie.targetSelector.removeAllGoals(goal -> true);
        zombie.setPersistenceRequired();
        var c = Vec3.atBottomCenterOf(pos);
        zombie.moveTo(c.x, c.y, c.z, 0, 0);
        if (!level.addFreshEntity(zombie)) throw new AssertionError("Could not spawn zombie");
        return zombie;
    }

    private static boolean near(Zombie zombie, BlockPos pos, double range) {
        return zombie.position().distanceToSqr(Vec3.atBottomCenterOf(pos)) <= range * range;
    }

    private static TerrainAccess breakStone() {
        return TerrainAccess.breaking(state -> state.is(Blocks.STONE));
    }

    private static TerrainAccess cobblestone() {
        return TerrainAccess.placing(TerrainAccess.BlockSupply.infinite(Blocks.COBBLESTONE.defaultBlockState()));
    }

    // ---- checks

    /**
     * Twelve zombies, each sealed in its own stone room, break out to a goal outside. Every change must
     * keep to the per-level limit of changes per tick.
     */
    private static final class Escape extends Check {
        long before;
        long lastTotal;
        int worstTick;

        Escape(BlockPos o) {
            super("escape-12", o);
        }

        @Override void prepare() {
            fill(o.offset(-2, -3, -2), o.offset(40, -1, 10), STONE);
            for (int i = 0; i < 12; i++) {
                var at = o.offset(2 + 3 * i, 0, 2);
                room(at);
                add(at, at.offset(0, 0, 6), breakStone());
            }
            before = TerrainWork.totalBroken + TerrainWork.totalPlaced;
            lastTotal = before;
        }

        @Override boolean tick() {
            boolean done = super.tick();
            long total = TerrainWork.totalBroken + TerrainWork.totalPlaced;
            worstTick = Math.max(worstTick, (int) (total - lastTotal));
            lastTotal = total;
            return done;
        }

        @Override void finish(boolean timedOut) {
            int arrived = 0;
            for (int i = 0; i < zombies.size(); i++) if (near(zombies.get(i), goals.get(i), 0.9)) arrived++;
            long changes = lastTotal - before;
            report(!timedOut && worstTick <= TerrainAccess.limits().changesPerTick(),
                    "arrived=%d/12 changes=%d worstTick=%d limit=%d ticks=%d", arrived, changes, worstTick,
                    TerrainAccess.limits().changesPerTick(), ticks);
        }
    }

    /** mobGriefing off: nothing is planned or broken. Then a guard refuses: nothing is broken either. */
    private static final class Protected extends Check {
        TerrainAccess.Guard guard;
        boolean griefingPhaseKept;
        int wallsBefore;

        Protected(BlockPos o) {
            super("protected", o);
        }

        @Override void prepare() {
            fill(o.offset(-2, -3, -2), o.offset(8, -1, 10), STONE);
            room(o.offset(2, 0, 2));
            level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(false, server);
            add(o.offset(2, 0, 2), o.offset(2, 0, 8), breakStone());
            wallsBefore = walls();
        }

        int walls() {
            int count = 0;
            for (var pos : BlockPos.betweenClosed(o.offset(1, 0, 1), o.offset(3, 2, 3))) {
                if (level.getBlockState(pos).is(Blocks.STONE)) count++;
            }
            return count;
        }

        @Override boolean tick() {
            super.tick();
            if (ticks == 200) {
                griefingPhaseKept = walls() == wallsBefore && drivers.getFirst().state() == Movement.State.BLOCKED;
                level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, server);
                var area = o;
                guard = (l, mob, pos, change) -> !pos.closerThan(area, 16);
                TerrainAccess.addGuard(guard);
            }
            return ticks >= 600;
        }

        @Override int limit() {
            return 700;
        }

        @Override void finish(boolean timedOut) {
            var refusal = drivers.getFirst().terrainRefusal();
            report(griefingPhaseKept && walls() == wallsBefore && refusal == TerrainAccess.Refusal.GUARD,
                    "griefingOffKept=%s wallsKept=%s refusal=%s", griefingPhaseKept, walls() == wallsBefore, refusal);
        }

        @Override void cleanup() {
            super.cleanup();
            TerrainAccess.removeGuard(guard);
            level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, server);
        }
    }

    /** A zombie digs straight down through stone into a closed pocket three blocks under its feet. */
    private static final class Dig extends Check {
        Dig(BlockPos o) {
            super("dig", o);
        }

        @Override void prepare() {
            fill(o.offset(-2, -9, -2), o.offset(6, -1, 6), STONE);
            fill(o.offset(2, -6, 2), o.offset(2, -5, 2), AIR);
            add(o.offset(2, 0, 2), o.offset(2, -6, 2), breakStone().withDigging(true));
        }

        @Override void finish(boolean timedOut) {
            report(!timedOut, "ticks=%d y=%.2f", ticks, zombies.getFirst().getY() - o.getY());
        }
    }

    /** A zombie bridges a three-block gap over the void between two platforms. */
    private static final class Bridge extends Check {
        Bridge(BlockPos o) {
            super("bridge", o);
        }

        @Override void prepare() {
            fill(o.offset(0, -1, 0), o.offset(3, -1, 4), STONE);
            fill(o.offset(7, -1, 0), o.offset(10, -1, 4), STONE);
            add(o.offset(1, 0, 2), o.offset(9, 0, 2), cobblestone());
        }

        @Override void finish(boolean timedOut) {
            int placed = 0;
            for (int x = 4; x <= 6; x++) if (level.getBlockState(o.offset(x, -1, 2)).is(Blocks.COBBLESTONE)) placed++;
            report(!timedOut && placed == 3, "ticks=%d placed=%d", ticks, placed);
        }
    }

    /** A zombie pillars up onto a ledge three blocks high. */
    private static final class Pillar extends Check {
        Pillar(BlockPos o) {
            super("pillar", o);
        }

        @Override void prepare() {
            fill(o.offset(0, -1, 0), o.offset(8, -1, 4), STONE);
            fill(o.offset(6, 0, 0), o.offset(8, 2, 4), STONE);
            add(o.offset(1, 0, 2), o.offset(7, 3, 2), cobblestone());
        }

        @Override void finish(boolean timedOut) {
            report(!timedOut, "ticks=%d placed=%d", ticks, TerrainWork.totalPlaced);
        }
    }
    /**
     * A zombie stalks a walking pig that it only knows through its own vision. Halfway the pig stops and
     * turns to face the zombie for six seconds: the zombie must notice that it is watched and hide or
     * freeze, then close in from behind once the pig walks on and stops.
     */
    private static final class Stalk extends Check {
        Pig pig;
        Movement.Driver pigDriver;
        Observatory.Agent agent;
        Tactics.Stalker stalker;
        Cognition.Status result;
        final java.util.EnumSet<Tactics.StalkPhase> phases = java.util.EnumSet.noneOf(Tactics.StalkPhase.class);
        double turnStart = -1, turnEnd = -1;
        BlockPos pigGoal;

        Stalk(BlockPos o) {
            super("stalk", o);
        }

        @Override void prepare() {
            fill(o.offset(-2, -1, -2), o.offset(46, -1, 14), STONE);
            for (var column : List.of(o.offset(12, 0, 3), o.offset(16, 0, 9), o.offset(22, 0, 3), o.offset(28, 0, 9))) {
                fill(column, column.above(2), STONE);
            }
            pig = EntityType.PIG.create(level);
            pig.goalSelector.removeAllGoals(goal -> true);
            pig.targetSelector.removeAllGoals(goal -> true);
            pig.setPersistenceRequired();
            var start = Vec3.atBottomCenterOf(o.offset(10, 0, 6));
            pig.moveTo(start.x, start.y, start.z, -90, 0);
            if (!level.addFreshEntity(pig)) throw new AssertionError("Could not spawn pig");
            pigDriver = new Movement.Driver(pig);
            pigGoal = o.offset(40, 0, 6);
            var zombie = zombie(o.offset(1, 0, 6));
            zombies.add(zombie);
            stalker = Tactics.stalk(a -> pig.getUUID(), new Tactics.Stalking(1.0, 8, 2.0, 80, 8));
            agent = Observatory.get(server).attach(zombie, ResourceLocation.fromNamespaceAndPath("chunkobservatory", "stalker"),
                    Observatory.Settings.TACTICAL, new Cognition.Action<>() {
                        @Override public Cognition.Status tick(Observatory.Agent a) {
                            if (result != null) return result;
                            var status = stalker.tick(a);
                            phases.add(stalker.phase());
                            if (status != Cognition.Status.RUNNING) result = status;
                            return Cognition.Status.RUNNING;
                        }
                    });
            agent.visionTargets(Pig.class, candidate -> candidate == pig);
        }

        @Override int limit() {
            return 2000;
        }

        @Override boolean tick() {
            var zombie = zombies.getFirst();
            boolean turned = ticks >= 160 && ticks < 280;
            if (ticks == 160) turnStart = zombie.distanceTo(pig);
            if (ticks == 280) turnEnd = zombie.distanceTo(pig);
            if (turned) {
                pigDriver.stop();
                pig.setYRot(90);
                pig.setYHeadRot(90);
                pig.yBodyRot = 90;
            } else if (ticks < 160) {
                pigDriver.moveTo(o.offset(24, 0, 6), RouteSearch.Mode.GROUND, 0.6);
                pigDriver.advance(level, 32);
            } else {
                pigDriver.moveTo(pigGoal, RouteSearch.Mode.GROUND, 0.6);
                pigDriver.advance(level, 32);
            }
            return result != null;
        }

        @Override void finish(boolean timedOut) {
            var zombie = zombies.getFirst();
            boolean hid = phases.contains(Tactics.StalkPhase.HIDE) && stalker.exposures() > 0;
            boolean closedWhileWatched = turnStart >= 0 && turnEnd >= 0 && turnEnd < turnStart - 3;
            report(!timedOut && result == Cognition.Status.SUCCESS && hid && !closedWhileWatched
                            && phases.contains(Tactics.StalkPhase.FOLLOW) && phases.contains(Tactics.StalkPhase.APPROACH),
                    "result=%s phases=%s exposures=%d watchedDistance=%.1f->%.1f final=%.1f ticks=%d", result, phases,
                    stalker.exposures(), turnStart, turnEnd, zombie.distanceTo(pig), ticks);
        }

        @Override void cleanup() {
            if (agent != null) agent.detach();
            pigDriver.stop();
            pig.discard();
            super.cleanup();
        }
    }
}
