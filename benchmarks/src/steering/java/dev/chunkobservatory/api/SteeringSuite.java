package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dedicated-server checks of the shared per-tick chunk table and of deferred steering (development
 * only, not packaged). It lives in the API package to read the table's package-private size. Each
 * check prints {@code OBS_STEER name,pass,detail}; the run ends with {@code OBS_STEER PASS} only when
 * every check passed, then stops the server.
 */
@EventBusSubscriber(modid = "chunkobservatory")
public final class SteeringSuite {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "steering_suite");
    private static final int Y = 120;
    private static MinecraftServer server;
    private static ServerLevel overworld, nether;
    private static BlockPos spawnBase;
    private static final List<Check> checks = new ArrayList<>();
    private static int index = -1;
    private static int wait = 60;
    private static int passed, failed;

    private abstract static class Check {
        final String name;
        int ticks;

        Check(String name) {
            this.name = name;
        }

        /** Builds and spawns; the check starts ticking {@link #settle} ticks later. */
        void prepare() {}

        int settle() {
            return 40;
        }

        void start() {}

        void levelPre(ServerLevel level) {}

        void levelPost(ServerLevel level) {}

        /** End of the server tick; true when finished. */
        abstract boolean tick();

        void finish() {}

        void report(boolean pass, String detail, Object... args) {
            if (pass) passed++; else failed++;
            System.out.printf(Locale.ROOT, "OBS_STEER %s,%s,%s%n", name, pass,
                    String.format(Locale.ROOT, detail, args).replace(',', ';'));
        }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        server = event.getServer();
        overworld = server.overworld();
        nether = server.getLevel(Level.NETHER);
        overworld.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        var spawn = overworld.getSharedSpawnPos();
        // Well outside the spawn chunks, which stay loaded on their own.
        spawnBase = new BlockPos(((spawn.getX() >> 4) + 24) << 4, Y, ((spawn.getZ() >> 4) + 24) << 4);
        checks.add(new OffThread());
        checks.add(new ExternalRelease(spawnBase));
        checks.add(new TwoDimensions(spawnBase.offset(0, 0, 64)));
        checks.add(new ChunkDowngrade(spawnBase.offset(0, 0, 128)));
        checks.add(new DeferredSteering(spawnBase.offset(160, 0, 0)));
        checks.add(new FluidFloat(spawnBase.offset(0, 0, 192)));
        checks.add(new SquadRing(spawnBase.offset(0, 0, 512)));
    }

    @SubscribeEvent
    public static void levelPre(LevelTickEvent.Pre event) {
        if (index >= 0 && index < checks.size() && wait == 0 && event.getLevel() instanceof ServerLevel level) {
            checks.get(index).levelPre(level);
        }
    }

    @SubscribeEvent
    public static void levelPost(LevelTickEvent.Post event) {
        if (index >= 0 && index < checks.size() && wait == 0 && event.getLevel() instanceof ServerLevel level) {
            checks.get(index).levelPost(level);
        }
    }

    @SubscribeEvent
    public static void post(ServerTickEvent.Post event) {
        if (server == null || index >= checks.size()) {
            return;
        }
        if (wait > 0) {
            if (--wait == 0 && index >= 0) {
                checks.get(index).start();
            }
            return;
        }
        if (index >= 0) {
            var check = checks.get(index);
            boolean finished;
            try {
                finished = check.tick() || ++check.ticks > 2400;
                if (finished && check.ticks > 2400) {
                    check.report(false, "timed out");
                }
            } catch (RuntimeException | AssertionError error) {
                check.report(false, "error %s", error);
                finished = true;
            }
            if (!finished) {
                return;
            }
            check.finish();
        }
        if (++index == checks.size()) {
            System.out.printf(Locale.ROOT, "OBS_STEER_DONE passed=%d failed=%d%n", passed, failed);
            if (failed == 0) {
                System.out.println("OBS_STEER PASS");
            }
            server.halt(false);
            return;
        }
        var next = checks.get(index);
        next.prepare();
        wait = next.settle();
    }

    // ---- helpers

    private static void force(ServerLevel level, BlockPos from, BlockPos to, boolean forced) {
        for (int cx = Math.min(from.getX(), to.getX()) >> 4; cx <= Math.max(from.getX(), to.getX()) >> 4; cx++) {
            for (int cz = Math.min(from.getZ(), to.getZ()) >> 4; cz <= Math.max(from.getZ(), to.getZ()) >> 4; cz++) {
                level.setChunkForced(cx, cz, forced);
            }
        }
    }

    private static void fill(ServerLevel level, BlockPos a, BlockPos b, BlockState state) {
        for (var pos : BlockPos.betweenClosed(a, b)) {
            level.setBlock(pos, state, 2);
        }
    }

    /**
     * A closed stone lane: interior x 0..19, z 1..3, y 0..3 relative to {@code o}, on a floor five
     * blocks thick, so it can be built in the sky or inside nether rock alike.
     */
    private static void lane(ServerLevel level, BlockPos o) {
        fill(level, o.offset(-1, -5, 0), o.offset(20, 4, 4), Blocks.STONE.defaultBlockState());
        fill(level, o.offset(0, 0, 1), o.offset(19, 3, 3), Blocks.AIR.defaultBlockState());
    }

    private static Pig pig(ServerLevel level, BlockPos pos) {
        var pig = EntityType.PIG.create(level);
        pig.goalSelector.removeAllGoals(goal -> true);
        pig.targetSelector.removeAllGoals(goal -> true);
        pig.setPersistenceRequired();
        var c = Vec3.atBottomCenterOf(pos);
        pig.moveTo(c.x, c.y, c.z, -90, 0);
        if (!level.addFreshEntity(pig)) throw new AssertionError("Could not spawn pig");
        return pig;
    }

    private static boolean near(Pig pig, BlockPos pos, double range) {
        return pig.position().distanceToSqr(Vec3.atBottomCenterOf(pos)) <= range * range;
    }

    // ---- checks

    /** Lookups from another thread bypass the table and a release from another thread is ignored. */
    private static final class OffThread extends Check {
        OffThread() {
            super("off-thread");
        }

        @Override int settle() {
            return 1;
        }

        @Override boolean tick() {
            var spawn = new ChunkPos(overworld.getSharedSpawnPos());
            Movement.releaseChunks();
            var main = Movement.TickChunks.get(overworld, spawn.x, spawn.z);
            int held = Movement.TickChunks.held();
            long lookups = Movement.TickChunks.lookups;
            var other = CompletableFuture.supplyAsync(() -> Movement.TickChunks.get(overworld, spawn.x, spawn.z)).join();
            int heldAfter = Movement.TickChunks.held();
            long lookupsAfter = Movement.TickChunks.lookups;
            CompletableFuture.runAsync(Movement::releaseChunks).join();
            int heldAfterForeignRelease = Movement.TickChunks.held();
            Movement.releaseChunks();
            int heldAfterRelease = Movement.TickChunks.held();
            report(main != null && held == 1 && other == null && heldAfter == 1 && lookupsAfter == lookups
                            && heldAfterForeignRelease == 1 && heldAfterRelease == 0,
                    "main=%s held=%d offThread=%s lookupsCounted=%d foreignRelease=%d release=%d",
                    main != null, held, other, lookupsAfter - lookups, heldAfterForeignRelease, heldAfterRelease);
            return true;
        }
    }

    /**
     * A driver used directly by another mod, without the runtime, during the level's entity phase:
     * its chunks are released before the next tick starts and it still reaches its goal.
     */
    private static final class ExternalRelease extends Check {
        final BlockPos o;
        Pig pig;
        Movement.Driver driver;
        BlockPos goal;
        int heldMax, leaked, arrivedAt = -1;

        ExternalRelease(BlockPos o) {
            super("external-driver-release");
            this.o = o;
        }

        @Override void prepare() {
            force(overworld, o.offset(-8, 0, -8), o.offset(28, 0, 12), true);
            lane(overworld, o);
        }

        @Override void start() {
            pig = pig(overworld, o.offset(1, 0, 2));
            driver = new Movement.Driver(pig);
            goal = o.offset(17, 0, 2);
        }

        @Override void levelPre(ServerLevel level) {
            if (level == overworld && driver != null && ticks > 0 && Movement.TickChunks.held() != 0) {
                leaked++;
            }
        }

        @Override void levelPost(ServerLevel level) {
            if (level == overworld && driver != null && arrivedAt < 0) {
                driver.moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                driver.advance(overworld, 12);
                heldMax = Math.max(heldMax, Movement.TickChunks.held());
            }
        }

        @Override boolean tick() {
            if (arrivedAt < 0 && driver.state() == Movement.State.ARRIVED && near(pig, goal, 1.0)) {
                arrivedAt = ticks;
            }
            if (arrivedAt >= 0 || ticks >= 400) {
                report(arrivedAt >= 0 && heldMax > 0 && leaked == 0,
                        "arrivedTick=%d heldDuringTick=%d heldAtNextTick=%d", arrivedAt, heldMax, leaked);
                return true;
            }
            return false;
        }

        @Override void finish() {
            if (pig != null) pig.discard();
        }
    }

    /**
     * The same chunk coordinates in two dimensions, looked up alternately in one tick: an open lane in
     * the overworld and a lane closed by a wall in the nether. Each driver must see its own level.
     */
    private static final class TwoDimensions extends Check {
        final BlockPos o;
        final BlockPos n;
        Pig owPig, netherPig;
        Movement.Driver ow, ne;
        BlockPos owGoal, netherGoal;
        boolean owRouted, netherCrossed;
        long hitsStart;

        TwoDimensions(BlockPos o) {
            super("two-dimensions");
            this.o = o;
            // Same chunk columns in both levels; the nether lane sits below its bedrock ceiling.
            this.n = o.atY(90);
        }

        @Override void prepare() {
            force(overworld, o.offset(-8, 0, -8), o.offset(28, 0, 12), true);
            force(nether, o.offset(-8, 0, -8), o.offset(28, 0, 12), true);
            lane(overworld, o);
            lane(nether, n);
            fill(nether, n.offset(9, 0, 1), n.offset(9, 3, 3), Blocks.STONE.defaultBlockState());
        }

        @Override void start() {
            owPig = pig(overworld, o.offset(1, 0, 2));
            netherPig = pig(nether, n.offset(1, 0, 2));
            ow = new Movement.Driver(owPig);
            ne = new Movement.Driver(netherPig);
            owGoal = o.offset(17, 0, 2);
            netherGoal = n.offset(17, 0, 2);
            hitsStart = Movement.TickChunks.hits;
        }

        @Override boolean tick() {
            for (int i = 0; i < 4; i++) {
                ow.moveTo(owGoal, RouteSearch.Mode.GROUND, 1.0);
                ow.advance(overworld, 6);
                ne.moveTo(netherGoal, RouteSearch.Mode.GROUND, 1.0);
                ne.advance(nether, 6);
            }
            owRouted |= ow.state() == Movement.State.MOVING || ow.state() == Movement.State.ARRIVED;
            for (var point : ne.remaining()) {
                netherCrossed |= point.getX() >= o.getX() + 9;
            }
            netherCrossed |= netherPig.getX() > o.getX() + 9;
            boolean netherDone = ne.state() == Movement.State.BLOCKED;
            if ((owRouted && netherDone) || ticks >= 300) {
                long hits = Movement.TickChunks.hits - hitsStart;
                report(owRouted && netherDone && !netherCrossed && hits > 0,
                        "overworldRouted=%s netherState=%s netherFailure=%s netherCrossedWall=%s sharedHits=%d",
                        owRouted, ne.state(), ne.failure(), netherCrossed, hits);
                return true;
            }
            return false;
        }

        @Override void finish() {
            if (owPig != null) owPig.discard();
            if (netherPig != null) netherPig.discard();
            force(nether, o.offset(-8, 0, -8), o.offset(28, 0, 12), false);
        }
    }

    /**
     * A chunk looked up early in a tick that stops being a full chunk later in the same tick: a lookup
     * after that must report it unloaded, as the vanilla lookup does. The server usually applies ticket
     * changes between ticks; the check applies them inside the tick, as the chunk source also does
     * while a level ticks, by draining its pending updates right after dropping the forced ticket.
     */
    private static final class ChunkDowngrade extends Check {
        final BlockPos o;
        BlockPos goal;
        ChunkPos far;
        Pig pig;
        int loadedFor;

        ChunkDowngrade(BlockPos o) {
            super("chunk-unload-in-tick");
            this.o = o;
        }

        @Override void prepare() {
            far = new ChunkPos((o.getX() >> 4) + 3, o.getZ() >> 4);
            goal = new BlockPos(far.getMiddleBlockX(), Y, far.getMiddleBlockZ());
            force(overworld, o, o, true);
            overworld.setChunkForced(far.x, far.z, true);
            lane(overworld, o);
            fill(overworld, goal.offset(-2, -1, -2), goal.offset(2, -1, 2), Blocks.STONE.defaultBlockState());
        }

        @Override void start() {
            pig = pig(overworld, o.offset(8, 0, 2));
        }

        @Override boolean tick() {
            if (overworld.getChunkSource().getChunkNow(far.x, far.z) == null || ++loadedFor < 20) {
                if (ticks >= 600) {
                    report(false, "the far chunk never loaded");
                    return true;
                }
                return false;
            }
            // Another mod plans toward the chunk earlier in this tick, so the table holds it.
            var probe = new Movement.Driver(pig);
            probe.moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
            long before = Movement.TickChunks.lookups;
            probe.advance(overworld, 1);
            boolean cached = Movement.TickChunks.lookups > before && Movement.TickChunks.held() > 0;
            overworld.setChunkForced(far.x, far.z, false);
            for (int i = 0; i < 64 && overworld.getChunkSource().getChunkNow(far.x, far.z) != null; i++) {
                overworld.getChunkSource().pollTask();
            }
            boolean dropped = overworld.getChunkSource().getChunkNow(far.x, far.z) == null;
            int heldBefore = Movement.TickChunks.held();
            var driver = new Movement.Driver(pig);
            driver.moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
            var state = driver.advance(overworld, 4);
            report(cached && dropped && state == Movement.State.BLOCKED && driver.failure() == Movement.Failure.UNLOADED,
                    "cachedEarlier=%s droppedInTick=%s tableEntries=%d afterTicket state=%s failure=%s",
                    cached, dropped, heldBefore, state, driver.failure());
            return true;
        }

        @Override void finish() {
            if (pig != null) pig.discard();
        }
    }

    /**
     * Agents served by an overloaded scheduler (two callbacks per tick) keep their heading through
     * {@link Movement.Driver#steer}. Terrain and goals change while they are deferred; control drivers
     * advanced every tick face the same changes.
     */
    private static final class DeferredSteering extends Check {
        final BlockPos o;
        final List<Lane> lanes = new ArrayList<>();
        Observatory api;
        Observatory.Limits limits;
        long steeredStart;

        DeferredSteering(BlockPos o) {
            super("deferred-steering");
            this.o = o;
        }

        final class Lane {
            final String kind;
            final boolean deferred;
            final BlockPos base;
            BlockPos goal;
            Pig pig;
            Observatory.Agent agent;
            Movement.Driver control;
            boolean triggered, arrived, fell;
            int insideBlock, wallTicks;
            double triggerX = Double.NaN, furthest = Double.NEGATIVE_INFINITY;

            Lane(String kind, boolean deferred, BlockPos base) {
                this.kind = kind;
                this.deferred = deferred;
                this.base = base;
                this.goal = base.offset(17, kind.equals("descent") ? -2 : 0, 2);
            }

            Movement.Driver driver() {
                return deferred ? agent.movement() : control;
            }

            double x() {
                return pig.getX() - base.getX();
            }
        }

        @Override int settle() {
            return 60;
        }

        @Override void prepare() {
            String[] kinds = {"obstacle", "pit", "pit", "goal-change", "goal-change", "descent", "wide-body"};
            boolean[] deferred = {true, true, false, true, false, true, true};
            force(overworld, o.offset(-8, 0, -8), o.offset(28, 0, kinds.length * 6 + 8), true);
            for (int i = 0; i < kinds.length; i++) {
                var lane = new Lane(kinds[i], deferred[i], o.offset(0, 0, i * 6));
                lane(overworld, lane.base);
                if (lane.kind.equals("descent")) {
                    fill(overworld, lane.base.offset(8, -2, 1), lane.base.offset(19, -1, 3), Blocks.AIR.defaultBlockState());
                }
                if (lane.kind.equals("wide-body")) {
                    fill(overworld, lane.base.offset(9, 0, 3), lane.base.offset(9, 3, 3), Blocks.STONE.defaultBlockState());
                }
                lanes.add(lane);
            }
        }

        @Override void start() {
            api = Observatory.get(server);
            limits = api.limits();
            api.limits(new Observatory.Limits(limits.budgetNanos(), 2));
            steeredStart = Movement.steeredTicks();
            for (var lane : lanes) {
                lane.pig = pig(overworld, lane.base.offset(1, 0, 2));
                if (lane.deferred) {
                    var goal = lane.goal;
                    lane.agent = api.attach(lane.pig, ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                        boolean sent;
                        @Override public Cognition.Status tick(Observatory.Agent a) {
                            if (!sent) {
                                sent = true;
                                a.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                            }
                            return Cognition.Status.RUNNING;
                        }
                    });
                    if (lane.kind.equals("wide-body")) {
                        lane.agent.movement().profile(NavigationProfile.of(lane.pig).withBody(1.8, 2.6).withStepHeight(1.0));
                    }
                } else {
                    lane.control = new Movement.Driver(lane.pig);
                }
            }
        }

        @Override boolean tick() {
            boolean done = true;
            for (var lane : lanes) {
                if (lane.control != null && !lane.arrived) {
                    lane.control.moveTo(lane.goal, RouteSearch.Mode.GROUND, 1.0);
                    lane.control.advance(overworld, 12);
                }
                double x = lane.x();
                if (!lane.triggered && x >= switch (lane.kind) { case "obstacle" -> 4.0; case "pit" -> 5.0; case "goal-change" -> 6.0; default -> 99; }) {
                    lane.triggered = true;
                    lane.triggerX = x;
                    var b = lane.base;
                    switch (lane.kind) {
                        case "obstacle" -> fill(overworld, b.offset(9, 0, 1), b.offset(9, 3, 2), Blocks.STONE.defaultBlockState());
                        case "pit" -> fill(overworld, b.offset(7, -4, 1), b.offset(8, -1, 3), Blocks.AIR.defaultBlockState());
                        case "goal-change" -> {
                            lane.goal = b.offset(1, 0, 2);
                            lane.driver().moveTo(lane.goal, RouteSearch.Mode.GROUND, 1.0);
                        }
                        default -> {}
                    }
                }
                if (lane.triggered) {
                    lane.furthest = Math.max(lane.furthest, x);
                }
                if (!overworld.noCollision(lane.pig, lane.pig.getBoundingBox().deflate(1.0e-3))) {
                    lane.insideBlock++;
                }
                if (lane.pig.horizontalCollision) {
                    lane.wallTicks++;
                }
                double floor = lane.kind.equals("descent") && x >= 8 ? -2 : 0;
                if (lane.pig.getY() - lane.base.getY() < floor - 0.5) {
                    lane.fell = true;
                }
                if (!lane.arrived && near(lane.pig, lane.goal, 1.0)
                        && (lane.driver().state() == Movement.State.ARRIVED || lane.control != null)) {
                    lane.arrived = true;
                }
                boolean settled = lane.arrived || (lane.kind.equals("pit") && lane.triggered
                        && lane.driver().state() == Movement.State.BLOCKED && ticks > 200);
                done &= settled;
            }
            return done || ticks >= 900;
        }

        @Override void finish() {
            api.limits(limits);
            long steered = Movement.steeredTicks() - steeredStart;
            for (var lane : lanes) {
                String role = lane.deferred ? "deferred" : "control";
                switch (lane.kind) {
                    case "pit" -> report(!lane.fell && lane.insideBlock == 0, "%s %s fell=%s state=%s failure=%s triggerX=%.2f furthestX=%.2f",
                            lane.kind, role, lane.fell, lane.driver().state(), lane.driver().failure(), lane.triggerX, lane.furthest);
                    case "goal-change" -> report(lane.arrived && lane.insideBlock == 0,
                            "%s %s arrived=%s overshoot=%.2f", lane.kind, role, lane.arrived, lane.furthest - lane.triggerX);
                    default -> report(lane.arrived && !lane.fell && lane.insideBlock == 0,
                            "%s %s arrived=%s fell=%s insideBlock=%d wallTicks=%d", lane.kind, role, lane.arrived, lane.fell,
                            lane.insideBlock, lane.wallTicks);
                }
                if (lane.agent != null) lane.agent.detach();
                lane.pig.discard();
            }
            report(steered > 0, "steeredTicks=%d", steered);
        }
    }

    /**
     * Agents with a walking goal in a pool four blocks deep: a pig, whose navigation floats as its
     * FloatGoal set it, stays at the surface; an iron golem, which walks the bottom in vanilla, and a
     * pig that a mod opted out with setCanFloat(false) stay on the floor. The library must not lift
     * bodies that vanilla or their mod keep submerged.
     */
    private static final class FluidFloat extends Check {
        final BlockPos o;
        Observatory api;
        final List<Mob> mobs = new ArrayList<>();
        final List<Observatory.Agent> agents = new ArrayList<>();
        final double[] maxY = new double[3];
        final boolean[] dead = new boolean[3];

        FluidFloat(BlockPos o) {
            super("fluid-float");
            this.o = o;
        }

        @Override void prepare() {
            force(overworld, o.offset(-8, 0, -8), o.offset(20, 0, 20), true);
            fill(overworld, o.offset(-1, -3, -1), o.offset(12, 7, 12), Blocks.STONE.defaultBlockState());
            fill(overworld, o.offset(0, 0, 0), o.offset(11, 3, 11), Blocks.WATER.defaultBlockState());
            fill(overworld, o.offset(0, 4, 0), o.offset(11, 7, 11), Blocks.AIR.defaultBlockState());
        }

        @Override void start() {
            api = Observatory.get(server);
            var floater = pig(overworld, o.offset(2, 0, 2));
            var golem = EntityType.IRON_GOLEM.create(overworld);
            golem.goalSelector.removeAllGoals(goal -> true);
            golem.targetSelector.removeAllGoals(goal -> true);
            golem.setPersistenceRequired();
            golem.moveTo(o.getX() + 6.5, o.getY(), o.getZ() + 6.5, 0, 0);
            if (!overworld.addFreshEntity(golem)) throw new AssertionError("Could not spawn golem");
            var optedOut = pig(overworld, o.offset(9, 0, 2));
            optedOut.getNavigation().setCanFloat(false);
            mobs.add(floater);
            mobs.add(golem);
            mobs.add(optedOut);
            var goal = o.offset(5, 0, 9);
            for (var mob : mobs) {
                var agent = api.attach(mob, ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                    boolean sent;
                    @Override public Cognition.Status tick(Observatory.Agent a) {
                        if (!sent) {
                            sent = true;
                            a.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                        }
                        return Cognition.Status.RUNNING;
                    }
                });
                if (agent == null) throw new AssertionError("Could not attach " + mob);
                agents.add(agent);
            }
        }

        @Override boolean tick() {
            for (int i = 0; i < mobs.size(); i++) {
                var mob = mobs.get(i);
                if (!mob.isAlive()) dead[i] = true;
                if (ticks >= 20) maxY[i] = Math.max(maxY[i], mob.getY() - o.getY());
            }
            if (ticks < 160) return false;
            report(!dead[0] && maxY[0] >= 2.8 && maxY[1] <= 0.6 && maxY[2] <= 0.6,
                    "pig maxY=%.2f golem maxY=%.2f optedOut maxY=%.2f dead=%s/%s/%s",
                    maxY[0], maxY[1], maxY[2], dead[0], dead[1], dead[2]);
            return true;
        }

        @Override void finish() {
            agents.forEach(Observatory.Agent::detach);
            mobs.forEach(Mob::discard);
        }
    }

    /**
     * Demo: a squad surrounds a spot without sharing routes. A scout calls for help at a point; four
     * helpers read the call from the squad board, each claims a numbered "ring" slot and walks to its
     * own point on a ring around the call with its own route search. Coordination costs one call and
     * four claims, not messages between every pair.
     */
    private static final class SquadRing extends Check {
        static final ResourceLocation SQUAD = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_ring");
        final BlockPos o;
        Observatory api;
        final List<Pig> pigs = new ArrayList<>();
        final List<Observatory.Agent> agents = new ArrayList<>();
        final int[] slots = {-1, -1, -1, -1};
        final Vec3[] points = new Vec3[4];
        final boolean[] heard = new boolean[4];
        Squad squad;

        SquadRing(BlockPos o) {
            super("squad-ring");
            this.o = o;
        }

        @Override void prepare() {
            force(overworld, o.offset(-4, 0, -4), o.offset(24, 0, 24), true);
            fill(overworld, o.offset(-1, -4, -1), o.offset(21, 4, 21), Blocks.STONE.defaultBlockState());
            fill(overworld, o.offset(0, 0, 0), o.offset(20, 3, 20), Blocks.AIR.defaultBlockState());
        }

        @Override void start() {
            api = Observatory.get(server);
            var call = Vec3.atBottomCenterOf(o.offset(12, 0, 10));
            var scout = pig(overworld, o.offset(17, 0, 17));
            var scoutAgent = api.attach(scout, ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                boolean called;
                @Override public Cognition.Status tick(Observatory.Agent a) {
                    if (!called) {
                        called = true;
                        a.squad(SQUAD).distress(call, null, 1.0, a.now(), 1_200);
                    }
                    return Cognition.Status.RUNNING;
                }
            });
            if (scoutAgent == null) throw new AssertionError("Could not attach scout");
            pigs.add(scout);
            agents.add(scoutAgent);
            squad = scoutAgent.squad(SQUAD).squad();
            squad.routeSharing(Squad.RouteSharing.INDEPENDENT);
            for (int i = 0; i < 4; i++) {
                final int index = i;
                var helper = pig(overworld, o.offset(2, 0, 4 + i * 3));
                var agent = api.attach(helper, ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                    BlockPos goal;
                    @Override public Cognition.Status tick(Observatory.Agent a) {
                        var member = a.squad(SQUAD);
                        var calls = member.calls(a.now());
                        if (calls.isEmpty()) return Cognition.Status.RUNNING;
                        heard[index] = true;
                        var where = calls.getFirst().where();
                        if (!member.claim("ring", 4, a.now(), 200)) return Cognition.Status.RUNNING;
                        int slot = member.slot("ring", a.now());
                        slots[index] = slot;
                        points[index] = Tactics.ringPoint(where, where.add(1, 0, 0), slot, 4, 3);
                        var next = BlockPos.containing(points[index]);
                        if (!next.equals(goal)) {
                            goal = next;
                            a.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                        }
                        return Cognition.Status.RUNNING;
                    }
                });
                if (agent == null) throw new AssertionError("Could not attach helper " + i);
                pigs.add(helper);
                agents.add(agent);
            }
        }

        @Override boolean tick() {
            if (ticks < 40) return false;
            int there = 0;
            for (int i = 0; i < 4; i++) {
                var pig = pigs.get(i + 1);
                if (points[i] != null && pig.position().distanceToSqr(points[i].x, pig.getY(), points[i].z) <= 1.5 * 1.5) {
                    there++;
                }
            }
            if (there < 4 && ticks < 900) return false;
            double closest = Double.MAX_VALUE;
            for (int i = 1; i < pigs.size(); i++) {
                for (int j = i + 1; j < pigs.size(); j++) {
                    closest = Math.min(closest, pigs.get(i).position().distanceTo(pigs.get(j).position()));
                }
            }
            var distinct = java.util.Arrays.stream(slots).filter(slot -> slot >= 0).distinct().count();
            var traffic = squad.traffic();
            boolean allHeard = heard[0] && heard[1] && heard[2] && heard[3];
            report(there == 4 && distinct == 4 && allHeard && closest >= 2.5 && traffic.routesShared() == 0,
                    "arrived=%d/4 slots=%d,%d,%d,%d heard=%s closest=%.2f routesShared=%d ticks=%d",
                    there, slots[0], slots[1], slots[2], slots[3], allHeard, closest, traffic.routesShared(), ticks);
            return true;
        }

        @Override void finish() {
            agents.forEach(Observatory.Agent::detach);
            pigs.forEach(Mob::discard);
            force(overworld, o.offset(-4, 0, -4), o.offset(24, 0, 24), false);
        }
    }
}
