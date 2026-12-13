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
        checks.add(new WallClimb(spawnBase.offset(0, 0, 256)));
        checks.add(new LearnDanger(spawnBase.offset(0, 0, 448)));
        checks.add(new LongTravel(spawnBase.offset(0, 0, 384)));
        checks.add(new SquadRing(spawnBase.offset(0, 0, 512)));
        checks.add(new AdaptiveBoss(spawnBase.offset(0, 0, 576)));
        checks.add(new Predator(spawnBase.offset(0, 0, 640)));
        checks.add(new SpatialRecall(spawnBase.offset(0, 0, 704)));
        checks.add(new Integrated(spawnBase.offset(0, 0, 768)));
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
     * A spider whose profile climbs reaches the top of a four-block pillar; a spider with the derived
     * profile (no climbing) and a pig given the same climbing profile (whose body cannot climb) do not.
     */
    private static final class WallClimb extends Check {
        final BlockPos o;
        Observatory api;
        final List<Mob> mobs = new ArrayList<>();
        final List<Observatory.Agent> agents = new ArrayList<>();
        final double[] maxY = new double[3];
        final Movement.State[] states = new Movement.State[3];

        WallClimb(BlockPos o) {
            super("wall-climb");
            this.o = o;
        }

        @Override void prepare() {
            force(overworld, o.offset(-8, 0, -8), o.offset(24, 0, 24), true);
            fill(overworld, o.offset(-2, -2, -2), o.offset(18, -1, 18), Blocks.STONE.defaultBlockState());
            fill(overworld, o.offset(-2, 0, -2), o.offset(18, 10, 18), Blocks.AIR.defaultBlockState());
            fill(overworld, o.offset(10, 0, 4), o.offset(13, 3, 11), Blocks.STONE.defaultBlockState());
        }

        private Mob spider(BlockPos at) {
            var spider = EntityType.SPIDER.create(overworld);
            spider.goalSelector.removeAllGoals(goal -> true);
            spider.targetSelector.removeAllGoals(goal -> true);
            spider.setPersistenceRequired();
            spider.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            if (!overworld.addFreshEntity(spider)) throw new AssertionError("Could not spawn spider");
            return spider;
        }

        @Override void start() {
            api = Observatory.get(server);
            mobs.add(spider(o.offset(3, 0, 5)));
            mobs.add(spider(o.offset(3, 0, 10)));
            mobs.add(pig(overworld, o.offset(6, 0, 8)));
            var climbing = NavigationProfile.Climbing.of(6);
            BlockPos[] goals = {o.offset(12, 4, 5), o.offset(12, 4, 10), o.offset(11, 4, 8)};
            for (int i = 0; i < mobs.size(); i++) {
                int index = i;
                var agent = api.attach(mobs.get(i), ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                    boolean sent;
                    @Override public Cognition.Status tick(Observatory.Agent a) {
                        if (!sent) {
                            sent = true;
                            if (index != 1) {
                                a.movement().profile(NavigationProfile.of(a.mob()).withClimbing(climbing));
                            }
                            a.movement().moveTo(goals[index], RouteSearch.Mode.GROUND, 1.0);
                        }
                        states[index] = a.movement().state();
                        return Cognition.Status.RUNNING;
                    }
                });
                if (agent == null) throw new AssertionError("Could not attach " + mobs.get(i));
                agents.add(agent);
            }
        }

        @Override boolean tick() {
            for (int i = 0; i < mobs.size(); i++) {
                maxY[i] = Math.max(maxY[i], mobs.get(i).getY() - o.getY());
            }
            if (ticks < 240) return false;
            boolean climbed = mobs.get(0).isAlive() && maxY[0] >= 3.9;
            report(climbed && maxY[1] <= 1.2 && maxY[2] <= 1.3,
                    "climber maxY=%.2f state=%s plain maxY=%.2f state=%s pig maxY=%.2f state=%s",
                    maxY[0], states[0], maxY[1], states[1], maxY[2], states[2]);
            return true;
        }

        @Override void finish() {
            agents.forEach(Observatory.Agent::detach);
            mobs.forEach(Mob::discard);
        }
    }

    /**
     * Demo: learning to avoid a hazard the terrain model cannot see. Two corridors join at both ends;
     * the short one holds a scripted trap (damage the check applies, standing in for an unseen
     * attacker or trap). A pig wrapped in {@link Tactics#wary} with {@link Tactics#avoidRemembered}
     * crosses twice, as does a plain pig in an identical arena. The learner should be hurt on the
     * first crossing only and take the long corridor the second time; the plain pig is hurt both times.
     */
    private static final class LearnDanger extends Check {
        final BlockPos[] origins;
        Observatory api;
        final Pig[] pigs = new Pig[2];
        final Observatory.Agent[] agents = new Observatory.Agent[2];
        final int[][] hits = new int[2][2];
        final int[] trip = new int[2];
        final boolean[] sent = new boolean[2];
        final boolean[] arrived = new boolean[2];
        final int[] tripTicks = new int[2];
        final double[] maxZ = new double[2];

        LearnDanger(BlockPos o) {
            super("learn-danger");
            origins = new BlockPos[] {o, o.offset(0, 0, 20)};
        }

        @Override void prepare() {
            for (var o : origins) {
                force(overworld, o.offset(-6, 0, -4), o.offset(22, 0, 14), true);
                fill(overworld, o.offset(-4, -4, -2), o.offset(20, 4, 12), Blocks.STONE.defaultBlockState());
                fill(overworld, o.offset(-3, 0, -1), o.offset(19, 3, 11), Blocks.AIR.defaultBlockState());
                // Short corridor z 1..3 (x 1..15), long corridor z 6..11; both open at x <= 0 and x >= 16.
                fill(overworld, o.offset(1, 0, -1), o.offset(15, 3, 0), Blocks.STONE.defaultBlockState());
                fill(overworld, o.offset(1, 0, 4), o.offset(15, 3, 5), Blocks.STONE.defaultBlockState());
            }
        }

        @Override void start() {
            api = Observatory.get(server);
            for (int i = 0; i < 2; i++) {
                final int index = i;
                var o = origins[i];
                pigs[i] = pig(overworld, o.offset(0, 0, 2));
                var goal = o.offset(16, 0, 2);
                Cognition.Action<Observatory.Agent> cross = new Cognition.Action<>() {
                    @Override public Cognition.Status tick(Observatory.Agent agent) {
                        if (!sent[index]) {
                            sent[index] = true;
                            agent.movement().moveTo(goal, RouteSearch.Mode.GROUND, 1.0);
                        }
                        return Cognition.Status.RUNNING;
                    }
                };
                var action = i == 0 ? Tactics.wary(cross, 0.05, 2_400) : cross;
                agents[i] = api.attach(pigs[i], ID, Observatory.Settings.STANDARD, action);
                if (agents[i] == null) throw new AssertionError("Could not attach pig " + i);
                if (i == 0) Tactics.avoidRemembered(agents[i]);
            }
        }

        @Override boolean tick() {
            boolean done = true;
            for (int i = 0; i < 2; i++) {
                var o = origins[i];
                var pig = pigs[i];
                if (trip[i] >= 2) continue;
                done = false;
                double x = pig.getX() - o.getX(), z = pig.getZ() - o.getZ();
                if (x >= 7 && x < 10 && z < 5 && pig.hurt(overworld.damageSources().generic(), 1.0f)) {
                    hits[i][trip[i]]++;
                }
                if (trip[i] == 1) maxZ[i] = Math.max(maxZ[i], z);
                tripTicks[i]++;
                boolean there = near(pig, o.offset(16, 0, 2), 1.5);
                if (there || tripTicks[i] > 900) {
                    if (trip[i] == 1) arrived[i] = there;
                    agents[i].movement().stop();
                    trip[i]++;
                    tripTicks[i] = 0;
                    if (trip[i] < 2) {
                        pig.setHealth(pig.getMaxHealth());
                        var start = Vec3.atBottomCenterOf(o.offset(0, 0, 2));
                        pig.teleportTo(start.x, start.y, start.z);
                        pig.setDeltaMovement(Vec3.ZERO);
                        sent[i] = false;
                    }
                }
            }
            if (!done) return false;
            int remembered = agents[0].memory().snapshot(agents[0].now()).size();
            report(hits[0][0] > 0 && hits[0][1] == 0 && arrived[0] && maxZ[0] >= 6 && hits[1][0] > 0 && hits[1][1] > 0,
                    "learner hits=%d/%d arrived=%s maxZ=%.1f memories=%d plain hits=%d/%d maxZ=%.1f",
                    hits[0][0], hits[0][1], arrived[0], maxZ[0], remembered, hits[1][0], hits[1][1], maxZ[1]);
            return true;
        }

        @Override void finish() {
            for (int i = 0; i < 2; i++) {
                if (agents[i] != null) agents[i].detach();
                if (pigs[i] != null) pigs[i].discard();
                force(overworld, origins[i].offset(-6, 0, -4), origins[i].offset(22, 0, 14), false);
            }
        }
    }

    /**
     * A goal 83 blocks away behind a wall with one gap: a plain driver refuses it (out of range), a
     * journey over a region map plans across chunks, detours through the gap and arrives.
     */
    private static final class LongTravel extends Check {
        final BlockPos o;
        Observatory api;
        Mob traveller;
        Mob plain;
        Observatory.Agent travelling;
        Observatory.Agent direct;
        Tactics.Journey journey;
        RegionMap map;
        Movement.Failure plainFailure = Movement.Failure.NONE;
        double reachedX = Double.NaN;
        final StringBuilder log = new StringBuilder();
        String firstPlan;

        LongTravel(BlockPos o) {
            super("long-travel");
            this.o = o;
        }

        @Override void prepare() {
            force(overworld, o.offset(-8, 0, -8), o.offset(100, 0, 48), true);
            fill(overworld, o.offset(-2, -2, -2), o.offset(92, -1, 40), Blocks.STONE.defaultBlockState());
            fill(overworld, o.offset(-2, 0, -2), o.offset(92, 6, 40), Blocks.AIR.defaultBlockState());
            fill(overworld, o.offset(45, 0, -2), o.offset(45, 2, 27), Blocks.STONE.defaultBlockState());
            fill(overworld, o.offset(45, 0, 31), o.offset(45, 2, 40), Blocks.STONE.defaultBlockState());
        }

        @Override void start() {
            api = Observatory.get(server);
            traveller = pig(overworld, o.offset(2, 0, 4));
            plain = pig(overworld, o.offset(2, 0, 10));
            var goal = o.offset(85, 0, 4);
            map = new RegionMap(NavigationProfile.of(traveller), o.getY() - 6, o.getY() + 6, RegionMap.Settings.DEFAULT);
            journey = Tactics.travel(agent -> goal, map, Tactics.Travel.DEFAULT);
            travelling = api.attach(traveller, ID, Observatory.Settings.STANDARD, journey);
            direct = api.attach(plain, ID, Observatory.Settings.STANDARD, new Cognition.Action<>() {
                boolean sent;
                @Override public Cognition.Status tick(Observatory.Agent a) {
                    if (!sent) {
                        sent = true;
                        a.movement().moveTo(o.offset(85, 0, 10), RouteSearch.Mode.GROUND, 1.0);
                    }
                    if (a.movement().failure() != Movement.Failure.NONE) {
                        plainFailure = a.movement().failure();
                    }
                    return Cognition.Status.RUNNING;
                }
            });
            if (travelling == null || direct == null) throw new AssertionError("Could not attach the travellers");
        }

        @Override boolean tick() {
            var at = traveller.blockPosition();
            if (firstPlan == null && !journey.waypoints().isEmpty()) {
                var sb = new StringBuilder();
                for (var w : journey.waypoints()) sb.append(' ').append(rel(w));
                firstPlan = sb.toString();
            }
            var driver = travelling.movement();
            if (driver.state() == Movement.State.BLOCKED && journey.target() != null && log.length() < 400) {
                String entry = " [" + rel(at) + "->" + rel(journey.target()) + ":" + driver.failure() + "]";
                if (log.indexOf(entry) < 0) log.append(entry);
            }
            boolean arrived = journey.leg() == Tactics.Leg.ARRIVED
                    || (Math.abs(at.getX() - o.getX() - 85) <= 2 && Math.abs(at.getZ() - o.getZ() - 4) <= 2);
            if (!arrived && ticks < 2_400 && journey.leg() != Tactics.Leg.FAILED) return false;
            report(arrived && plainFailure == Movement.Failure.OUT_OF_RANGE,
                    "arrived=%s ticks=%d leg=%s reason='%s' replans=%d regions=%d builds=%d buildMs=%.2f "
                            + "waypoints=%d at=%d/%d plainFailure=%s plan=%s blocked=%s",
                    arrived, ticks, journey.leg(), journey.reason(), journey.replans(), map.regions(), map.builds(),
                    map.buildNanos() / 1e6, journey.waypoints().size(), at.getX() - o.getX(), at.getZ() - o.getZ(),
                    plainFailure, firstPlan, log);
            return true;
        }

        private String rel(BlockPos p) {
            return (p.getX() - o.getX()) + "/" + (p.getY() - o.getY()) + "/" + (p.getZ() - o.getZ());
        }

        @Override void finish() {
            travelling.detach();
            direct.detach();
            traveller.discard();
            plain.discard();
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

    /** Measures the server-thread time of an agent's decisions (the program's tick, not path search). */
    private static final class Timed implements Cognition.Action<Observatory.Agent> {
        final Cognition.Action<Observatory.Agent> inner;
        long nanos;
        long calls;

        Timed(Cognition.Action<Observatory.Agent> inner) {
            this.inner = inner;
        }

        @Override public Cognition.Status tick(Observatory.Agent agent) {
            long started = System.nanoTime();
            var status = inner.tick(agent);
            nanos += System.nanoTime() - started;
            calls++;
            return status;
        }

        @Override public void stop(Observatory.Agent agent) {
            inner.stop(agent);
        }

        double micros() {
            return calls == 0 ? 0 : nanos / 1_000.0 / calls;
        }
    }

    private static <T extends Mob> T creature(EntityType<T> type, BlockPos pos) {
        var mob = type.create(overworld);
        if (mob == null) throw new AssertionError("Could not create " + type);
        mob.goalSelector.removeAllGoals(goal -> true);
        mob.targetSelector.removeAllGoals(goal -> true);
        mob.setPersistenceRequired();
        var c = Vec3.atBottomCenterOf(pos);
        mob.moveTo(c.x, c.y, c.z, -90, 0);
        if (!overworld.addFreshEntity(mob)) throw new AssertionError("Could not spawn " + type);
        return mob;
    }

    /** A flat stone arena: floor below y 0, interior x 0..w, z 0..d, y 0..h, closed by stone walls. */
    private static void arena(BlockPos o, int w, int d, int h) {
        force(overworld, o.offset(-4, 0, -4), o.offset(w + 4, 0, d + 4), true);
        fill(overworld, o.offset(-1, -3, -1), o.offset(w + 1, h + 1, d + 1), Blocks.STONE.defaultBlockState());
        fill(overworld, o, o.offset(w, h, d), Blocks.AIR.defaultBlockState());
    }

    /**
     * Demo: adaptive boss. An iron golem (standing in for a boss) attacks a pinned target with two
     * strategies: a direct charge from the west, which a glass screen makes fail, and a flank from the
     * east, which works. Both go through {@link Tactics#learnedOption}, so failures lower the charge's
     * score and, after two in a row, the deliberation sets it aside. Midway through an attack the check
     * hurts the golem and marks a threat; an urgent evade option interrupts the attack, retreats, and
     * the attack resumes with the strategy that works. The decisions are read back from
     * {@link Deliberation#explain}.
     */
    private static final class AdaptiveBoss extends Check {
        final BlockPos o;
        Observatory api;
        Mob boss;
        Pig target;
        Observatory.Agent agent;
        Deliberation<Observatory.Agent> mind;
        BlockPos pinned;
        Vec3 threat;
        boolean threatened;
        int hits;
        int chargeAttempts;
        int chargeAfterAbandon;
        int evadesFinished;
        boolean chargeAbandoned;
        Timed timed;

        AdaptiveBoss(BlockPos o) {
            super("adaptive-boss");
            this.o = o;
        }

        @Override void prepare() {
            arena(o, 24, 16, 5);
            // A glass screen two blocks west of the target: the charge stops behind it.
            fill(overworld, o.offset(14, 0, 4), o.offset(14, 3, 12), Blocks.GLASS.defaultBlockState());
        }

        /** Walks to {@code approach}; succeeds if the target is then within reach and in sight. */
        private Cognition.Action<Observatory.Agent> strike(BlockPos approach, boolean charge) {
            return new Cognition.Action<>() {
                long started = -1;
                int windup;

                @Override public Cognition.Status tick(Observatory.Agent a) {
                    long now = a.now();
                    if (started < 0) {
                        started = now;
                        windup = 0;
                        if (charge) {
                            chargeAttempts++;
                            if (chargeAbandoned) chargeAfterAbandon++;
                        }
                    }
                    var state = a.movement().moveTo(approach, RouteSearch.Mode.GROUND, 1.0);
                    var aim = Vec3.atBottomCenterOf(pinned).add(0, 0.5, 0);
                    boolean reach = boss.position().distanceTo(Vec3.atBottomCenterOf(pinned)) <= 2.6
                            && Environment.visible(overworld, boss, aim);
                    if (reach) {
                        a.movement().stop();
                        if (++windup >= 10) {
                            hits++;
                            started = -1;
                            return Cognition.Status.SUCCESS;
                        }
                        return Cognition.Status.RUNNING;
                    }
                    if (state == Movement.State.ARRIVED || state == Movement.State.BLOCKED || now - started > 240) {
                        a.movement().stop();
                        started = -1;
                        return Cognition.Status.FAILURE;
                    }
                    return Cognition.Status.RUNNING;
                }

                @Override public void stop(Observatory.Agent a) {
                    started = -1;
                    a.movement().stop();
                }
            };
        }

        @Override void start() {
            api = Observatory.get(server);
            pinned = o.offset(16, 0, 8);
            target = pig(overworld, pinned);
            target.setNoAi(true);
            target.setInvulnerable(true);
            boss = creature(EntityType.IRON_GOLEM, o.offset(4, 0, 8));
            var retreat = Tactics.retreat(a -> threatened ? threat : null, 6, 1.2);
            Cognition.Action<Observatory.Agent> evade = new Cognition.Action<>() {
                @Override public Cognition.Status tick(Observatory.Agent a) {
                    var status = retreat.tick(a);
                    if (status != Cognition.Status.RUNNING) {
                        threatened = false;
                        evadesFinished++;
                    }
                    return status;
                }

                @Override public void stop(Observatory.Agent a) {
                    retreat.stop(a);
                }
            };
            mind = Tactics.deliberate(List.of(
                    Tactics.learnedOption("charge", a -> 0.9, strike(o.offset(12, 0, 8), true), false),
                    Tactics.learnedOption("flank", a -> 0.6, strike(o.offset(18, 0, 8), false), false),
                    Deliberation.Option.urgent("evade", a -> threatened ? 2.0 : Double.NaN, evade)),
                    new Deliberation.Settings(0.1, 20, 2, 1_200, 32));
            timed = new Timed(a -> {
                mind.tick(a);
                return Cognition.Status.RUNNING;
            });
            agent = api.attach(boss, ID, new Observatory.Settings(2, 2, 32, false, false, false), timed);
            if (agent == null) throw new AssertionError("Could not attach the golem");
        }

        @Override boolean tick() {
            long now = agent.now();
            if (!chargeAbandoned && mind.explain(now).abandoned().containsKey("charge")) {
                chargeAbandoned = true;
            }
            // The threat comes while an attack is under way, after the first successful hit.
            if (hits == 1 && threat == null && "flank".equals(mind.active())) {
                threat = Vec3.atBottomCenterOf(pinned);
                threatened = true;
                boss.hurt(overworld.damageSources().generic(), 2.0f);
            }
            if (hits < 3 && ticks < 2_200) {
                return false;
            }
            var explanation = mind.explain(now);
            boolean interrupted = explanation.decisions().stream()
                    .anyMatch(d -> "evade".equals(d.chosen()) && d.reason() == Deliberation.Reason.INTERRUPT);
            var story = new StringBuilder();
            for (var d : explanation.decisions()) {
                if (story.length() > 0) story.append(' ');
                story.append(d.chosen() == null ? d.previous() : d.chosen()).append(':').append(d.reason());
            }
            report(hits >= 3 && chargeAttempts >= 1 && chargeAttempts <= 2 && chargeAfterAbandon == 0 && interrupted
                            && evadesFinished >= 1,
                    "hits=%d chargeAttempts=%d afterAbandon=%d interrupted=%s evades=%d decisionMicros=%.1f now=[%s] decisions=[%s]",
                    hits, chargeAttempts, chargeAfterAbandon, interrupted, evadesFinished, timed.micros(), mind.describe(now), story);
            return true;
        }

        @Override void finish() {
            if (agent != null) agent.detach();
            if (boss != null) boss.discard();
            if (target != null) target.discard();
            force(overworld, o.offset(-4, 0, -4), o.offset(28, 0, 20), false);
        }
    }

    /**
     * Demo: intelligent predator without omniscience. A wolf sees a pig only through the runtime's own
     * line-of-sight vision. The pig is chased, then slips behind a wall; the wolf investigates the last
     * position it saw, weakens that lead with {@link Evidence#refute} at each place it looked without
     * seeing the pig, and gives up once the lead is no longer reliable. The pig then makes a sound in
     * the open; the wolf hears it, sees it again and catches it. While the pig is hidden the wolf gets no
     * new observation and never heads for the hiding place.
     */
    private static final class Predator extends Check {
        final BlockPos o;
        Observatory api;
        Mob wolf;
        Pig prey;
        Observatory.Agent agent;
        Tactics.Investigation investigation;
        Cognition.Action<Observatory.Agent> pursue;
        String mode = "idle";
        int phase;
        long hiddenAt = -1;
        long gaveUpAt = -1;
        BlockPos lastSeen;
        BlockPos hiding;
        int refutations;
        long lastRefute = Long.MIN_VALUE / 2;
        Timed timed;
        boolean sawFirst;
        boolean reachedLastKnown;
        boolean gaveUp;
        boolean resumed;
        boolean caught;
        long newestObservationWhileHidden = Long.MIN_VALUE;
        double closestToHiding = Double.MAX_VALUE;
        double estimateToHiding = Double.MAX_VALUE;

        Predator(BlockPos o) {
            super("predator");
            this.o = o;
        }

        @Override void prepare() {
            overworld.setDayTime(6_000);
            arena(o, 30, 20, 4);
            // Open to the sky, so daylight reaches the runtime's vision check.
            fill(overworld, o.offset(-1, 5, -1), o.offset(31, 5, 21), Blocks.AIR.defaultBlockState());
            // A wall at x 16 from z 0 to 17 hides the east side from the west; the gap is at z 18 to 20.
            fill(overworld, o.offset(16, 0, 0), o.offset(16, 4, 17), Blocks.STONE.defaultBlockState());
        }

        @Override void start() {
            api = Observatory.get(server);
            wolf = creature(EntityType.WOLF, o.offset(3, 0, 10));
            prey = pig(overworld, o.offset(11, 0, 10));
            prey.setNoAi(true);
            prey.setInvulnerable(true);
            hiding = o.offset(26, 0, 4);
            var id = prey.getUUID();
            pursue = Tactics.pursue(a -> id, new Tactics.Pursuit(1.2, 2.0, 2.5));
            investigation = Tactics.investigate(Tactics.lead(a -> id), new Tactics.Search(1.0, 4, 4, 80, 1_200, 0.2));
            timed = new Timed(a -> {
                long now = a.now();
                var estimate = a.evidence().estimate(id, now);
                if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                    if (!"chase".equals(mode)) {
                        investigation.stop(a);
                        mode = "chase";
                    }
                    if (pursue.tick(a) == Cognition.Status.SUCCESS) {
                        caught = gaveUp;
                        a.movement().stop();
                    }
                    return Cognition.Status.RUNNING;
                }
                if (estimate == null && !"investigate".equals(mode)) {
                    return Cognition.Status.RUNNING;
                }
                if ("chase".equals(mode)) {
                    pursue.stop(a);
                    mode = "investigate";
                }
                if (!"investigate".equals(mode)) {
                    mode = "investigate";
                }
                // Looked here and saw nothing: the lead near this spot loses weight.
                var here = a.mob().position();
                if (estimate != null && estimate.position().distanceTo(here) <= 3 && now - lastRefute >= 20) {
                    lastRefute = now;
                    refutations += a.evidence().refute(id, here, 3, 0.4, now);
                }
                if (investigation.tick(a) == Cognition.Status.FAILURE) {
                    mode = "gave-up";
                    a.movement().stop();
                }
                return Cognition.Status.RUNNING;
            });
            agent = api.attach(wolf, ID, Observatory.Settings.TACTICAL, timed);
            if (agent == null) throw new AssertionError("Could not attach the wolf");
            agent.visionTargets(Pig.class, entity -> entity == prey);
        }

        private void place(Pig pig, BlockPos pos) {
            var c = Vec3.atBottomCenterOf(pos);
            pig.teleportTo(c.x, c.y, c.z);
            pig.setDeltaMovement(Vec3.ZERO);
        }

        @Override boolean tick() {
            long now = agent.now();
            var id = prey.getUUID();
            var estimate = agent.evidence().estimate(id, now);
            if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED && phase == 0) {
                sawFirst = true;
            }
            if (phase == 0 && sawFirst && wolf.distanceTo(prey) < 5) {
                // The pig slips away behind the wall.
                lastSeen = prey.blockPosition();
                place(prey, hiding);
                hiddenAt = now;
                phase = 1;
            } else if (phase == 1) {
                var newest = agent.evidence().last(id, now);
                if (newest != null && newest.tick() > hiddenAt) {
                    newestObservationWhileHidden = Math.max(newestObservationWhileHidden, newest.tick());
                }
                closestToHiding = Math.min(closestToHiding, wolf.position().distanceTo(Vec3.atBottomCenterOf(hiding)));
                if (estimate != null) {
                    estimateToHiding = Math.min(estimateToHiding, estimate.position().distanceTo(Vec3.atBottomCenterOf(hiding)));
                }
                if (wolf.position().distanceTo(Vec3.atBottomCenterOf(lastSeen)) <= 2.5) {
                    reachedLastKnown = true;
                }
                if ("gave-up".equals(mode)) {
                    gaveUp = true;
                    gaveUpAt = now;
                    phase = 2;
                } else if (now - hiddenAt > 1_500) {
                    phase = 9;
                }
            } else if (phase == 2 && now - gaveUpAt >= 20) {
                // The pig shows up in the open on the wolf's side and makes a sound there.
                var spot = o.offset(6, 0, 17);
                place(prey, spot);
                api.signal(overworld, id, Vec3.atBottomCenterOf(spot), Evidence.Sense.HEARING, 24);
                phase = 3;
            } else if (phase == 3) {
                if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                    resumed = true;
                }
                if (caught || ticks > 2_300) {
                    phase = 9;
                }
            }
            if (phase != 9 && ticks < 2_350) {
                return false;
            }
            boolean blind = newestObservationWhileHidden == Long.MIN_VALUE && closestToHiding > 8 && estimateToHiding > 8;
            report(sawFirst && reachedLastKnown && refutations > 0 && gaveUp && blind && resumed && caught,
                    "saw=%s lastKnown=%s refuted=%d gaveUp=%s blind=%s wolfToHiding=%.1f beliefToHiding=%.1f resumed=%s caught=%s visited=%d mode=%s decisionMicros=%.1f",
                    sawFirst, reachedLastKnown, refutations, gaveUp, blind, closestToHiding, estimateToHiding, resumed, caught,
                    investigation.visited(), mode, timed.micros());
            return true;
        }

        @Override void finish() {
            if (agent != null) agent.detach();
            if (wolf != null) wolf.discard();
            if (prey != null) prey.discard();
            force(overworld, o.offset(-4, 0, -4), o.offset(34, 0, 24), false);
        }
    }

    /**
     * Demo: spatial memory changes decisions and then fades. A pig explores three places, choosing each
     * time the one with the best score from its own memory: unvisited places first, remembered danger
     * strongly avoided. It leaves a trail ({@link Tactics#trail}) and learns harm ({@link Tactics#wary});
     * the first place hurts it. From the start point the fresh pig picks that place; with the memory
     * live it picks another; once the memory has expired it picks the first place again. Clusters of
     * VISITED and DANGER give its explored area and danger zone.
     */
    private static final class SpatialRecall extends Check {
        static final int LIFETIME = 600;
        final BlockPos o;
        Observatory api;
        Pig pig;
        Observatory.Agent agent;
        BlockPos start;
        BlockPos[] places;
        final List<Integer> order = new ArrayList<>();
        int going = -1;
        long arrivedAt = -1;
        long sent = -1;
        boolean exploring = true;
        int hurt;
        int freshChoice = -1;
        int liveChoice = -1;
        int expiredChoice = -1;
        int visitedClusters;
        int dangerClusters;
        long waitFrom = -1;
        int places0;
        Timed timed;

        SpatialRecall(BlockPos o) {
            super("spatial-memory");
            this.o = o;
        }

        @Override void prepare() {
            arena(o, 24, 24, 4);
        }

        int choose(Observatory.Agent a, BlockPos from) {
            var dimension = a.level().dimension();
            long now = a.now();
            int best = -1;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < places.length; i++) {
                var place = places[i];
                double score = 1 - a.memory().near(SpatialMemory.Kind.VISITED, dimension, place, 4, now)
                        - 2 * a.memory().near(SpatialMemory.Kind.DANGER, dimension, place, 4, now)
                        - 0.01 * Math.sqrt(place.distSqr(from)) - 0.001 * i;
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
            return best;
        }

        @Override void start() {
            api = Observatory.get(server);
            start = o.offset(12, 0, 2);
            places = new BlockPos[] {o.offset(4, 0, 12), o.offset(12, 0, 21), o.offset(20, 0, 12)};
            pig = pig(overworld, start);
            Cognition.Action<Observatory.Agent> explore = a -> {
                if (!exploring) return Cognition.Status.RUNNING;
                long now = a.now();
                if (going < 0) {
                    going = choose(a, a.mob().blockPosition());
                    order.add(going);
                    sent = now;
                    arrivedAt = -1;
                }
                var state = a.movement().moveTo(places[going], RouteSearch.Mode.GROUND, 1.0);
                boolean there = a.mob().position().distanceTo(Vec3.atBottomCenterOf(places[going])) <= 1.5
                        || state == Movement.State.ARRIVED;
                if (there && arrivedAt < 0) arrivedAt = now;
                if ((arrivedAt >= 0 && now - arrivedAt >= 30) || now - sent > 500) {
                    a.movement().stop();
                    going = -1;
                    if (order.size() >= 3) exploring = false;
                }
                return Cognition.Status.RUNNING;
            };
            timed = new Timed(Tactics.wary(Tactics.trail(explore, 10, LIFETIME), 0.05, LIFETIME));
            agent = api.attach(pig, ID, new Observatory.Settings(2, 2, 32, false, false, false), timed);
            if (agent == null) throw new AssertionError("Could not attach the pig");
            Tactics.avoidRemembered(agent);
            freshChoice = choose(agent, start);
        }

        @Override boolean tick() {
            long now = agent.now();
            var dimension = agent.level().dimension();
            // The first place holds a hidden hazard.
            if (pig.position().distanceTo(Vec3.atBottomCenterOf(places[0])) <= 2.5
                    && pig.hurt(overworld.damageSources().generic(), 1.0f)) {
                hurt++;
                pig.setHealth(Math.max(pig.getHealth(), 4));
            }
            if (exploring) {
                return ticks > 2_300 && fail("still exploring order=" + order);
            }
            if (waitFrom < 0) {
                waitFrom = now;
                var c = Vec3.atBottomCenterOf(start);
                pig.teleportTo(c.x, c.y, c.z);
                liveChoice = choose(agent, start);
                places0 = agent.memory().size();
                visitedClusters = agent.memory().clusters(SpatialMemory.Kind.VISITED, dimension, 6, now, 16, true).size();
                dangerClusters = (int) agent.memory().clusters(SpatialMemory.Kind.DANGER, dimension, 6, now, 16, true).stream()
                        .filter(c2 -> c2.center().distSqr(places[0]) <= 25).count();
                return false;
            }
            boolean faded = agent.memory().near(SpatialMemory.Kind.DANGER, dimension, places[0], 4, now) < 0.01
                    && agent.memory().near(SpatialMemory.Kind.VISITED, dimension, places[0], 4, now) < 0.01;
            if (!faded) {
                return ticks > 2_300 && fail("memory did not fade");
            }
            expiredChoice = choose(agent, start);
            report(order.size() == 3 && order.get(0) == 0 && !order.subList(1, 3).contains(0) && hurt > 0
                            && freshChoice == 0 && liveChoice != 0 && expiredChoice == 0 && visitedClusters >= 2
                            && dangerClusters >= 1,
                    "order=%s hurt=%d fresh=%d live=%d expired=%d visitedClusters=%d dangerClusters=%d memories=%d fadedAfter=%d decisionMicros=%.1f",
                    order, hurt, freshChoice, liveChoice, expiredChoice, visitedClusters, dangerClusters, places0, now - waitFrom,
                    timed.micros());
            return true;
        }

        private boolean fail(String detail) {
            report(false, "%s", detail);
            return true;
        }

        @Override void finish() {
            if (agent != null) agent.detach();
            if (pig != null) pig.discard();
            force(overworld, o.offset(-4, 0, -4), o.offset(28, 0, 28), false);
        }
    }

    /**
     * Integrated validation: every 2.3 feature on the same agents. Two spiders with a climbing profile
     * share a squad, each runs a deliberation (travel through a region map that knows climbing, plus an
     * urgent hold) wrapped in harm learning and a trail, with remembered danger as a route penalty. A
     * closed four-block wall splits the arena, so only climbing crosses it, and the goal is beyond the
     * driver's local range, so only the hierarchical plan reaches it. Midway the check raises an alarm;
     * each spider holds, then resumes its journey. A pig with the same journey over a map for its own
     * (non-climbing) body must find no route.
     */
    private static final class Integrated extends Check {
        static final ResourceLocation PACK = ResourceLocation.fromNamespaceAndPath("chunkobservatory", "demo_pack");
        final BlockPos o;
        Observatory api;
        final Mob[] spiders = new Mob[2];
        final Observatory.Agent[] agents = new Observatory.Agent[2];
        final Tactics.Journey[] journeys = new Tactics.Journey[2];
        final List<Deliberation<Observatory.Agent>> minds = new ArrayList<>();
        final boolean[] alarm = new boolean[2];
        final int[] holds = new int[2];
        final int[] slots = {-1, -1};
        final boolean[] arrived = new boolean[2];
        final double[] maxY = new double[2];
        final Timed[] timed = new Timed[2];
        Pig walker;
        Observatory.Agent walking;
        Tactics.Journey walkerJourney;
        RegionMap map;
        RegionMap walkerMap;
        BlockPos goal;
        int hurt;
        boolean alarmed;

        Integrated(BlockPos o) {
            super("integrated");
            this.o = o;
        }

        @Override void prepare() {
            arena(o, 66, 16, 6);
            fill(overworld, o.offset(30, 0, 0), o.offset(30, 3, 16), Blocks.STONE.defaultBlockState());
        }

        @Override void start() {
            api = Observatory.get(server);
            goal = o.offset(62, 0, 8);
            var climbing = NavigationProfile.Climbing.of(6).withDescent(6);
            for (int i = 0; i < 2; i++) {
                final int index = i;
                spiders[i] = creature(EntityType.SPIDER, o.offset(2, 0, 4 + 8 * i));
                var profile = NavigationProfile.of(spiders[i]).withClimbing(climbing);
                if (map == null) {
                    map = new RegionMap(profile, o.getY() - 6, o.getY() + 6, RegionMap.Settings.DEFAULT);
                }
                journeys[i] = Tactics.travel(a -> goal, map, Tactics.Travel.DEFAULT);
                Cognition.Action<Observatory.Agent> hold = new Cognition.Action<>() {
                    int waited;
                    @Override public Cognition.Status tick(Observatory.Agent a) {
                        a.movement().stop();
                        if (++waited >= 20) {
                            waited = 0;
                            alarm[index] = false;
                            holds[index]++;
                            return Cognition.Status.SUCCESS;
                        }
                        return Cognition.Status.RUNNING;
                    }
                };
                var mind = Tactics.deliberate(List.of(
                        Tactics.learnedOption("travel", a -> 0.8, journeys[i], false),
                        Deliberation.Option.urgent("hold", a -> alarm[index] ? 2.0 : Double.NaN, hold)),
                        Deliberation.Settings.DEFAULT);
                minds.add(mind);
                Cognition.Action<Observatory.Agent> squadded = a -> {
                    var member = a.squad(PACK);
                    if (slots[index] < 0 && member != null && member.claim("pack", 2, a.now(), 1_200)) {
                        slots[index] = member.slot("pack", a.now());
                    }
                    mind.tick(a);
                    return Cognition.Status.RUNNING;
                };
                timed[i] = new Timed(Tactics.wary(Tactics.trail(squadded, 10, 2_400), 0.05, 2_400));
                agents[i] = api.attach(spiders[i], ID, new Observatory.Settings(2, 2, 32, false, false, false), timed[i]);
                if (agents[i] == null) throw new AssertionError("Could not attach spider " + i);
                agents[i].movement().profile(profile);
                Tactics.avoidRemembered(agents[i]);
            }
            walker = pig(overworld, o.offset(2, 0, 8));
            walkerMap = new RegionMap(NavigationProfile.of(walker), o.getY() - 6, o.getY() + 6, RegionMap.Settings.DEFAULT);
            walkerJourney = Tactics.travel(a -> goal, walkerMap, Tactics.Travel.DEFAULT);
            walking = api.attach(walker, ID, Observatory.Settings.STANDARD, walkerJourney);
            if (walking == null) throw new AssertionError("Could not attach the pig");
        }

        @Override boolean tick() {
            for (int i = 0; i < 2; i++) {
                var spider = spiders[i];
                maxY[i] = Math.max(maxY[i], spider.getY() - o.getY());
                double x = spider.getX() - o.getX();
                // A hidden hazard on the near side of the wall.
                if (x >= 10 && x < 13 && spider.hurt(overworld.damageSources().generic(), 1.0f)) {
                    hurt++;
                    spider.setHealth(Math.max(spider.getHealth(), 8));
                }
                if (spider.position().distanceTo(Vec3.atBottomCenterOf(goal)) <= 2.5) {
                    arrived[i] = true;
                }
            }
            // The alarm sounds once, while both are still on the way.
            if (!alarmed && ticks >= 120) {
                alarmed = true;
                alarm[0] = true;
                alarm[1] = true;
            }
            boolean done = arrived[0] && arrived[1] && walkerJourney.leg() == Tactics.Leg.FAILED;
            if (!done && ticks < 2_350) return false;
            long now = agents[0].now();
            var dimension = overworld.dimension();
            int interrupts = 0;
            for (var mind : minds) {
                interrupts += (int) mind.explain(now).decisions().stream()
                        .filter(d -> "hold".equals(d.chosen()) && d.reason() == Deliberation.Reason.INTERRUPT).count();
            }
            int visited = agents[0].memory().recall(SpatialMemory.Kind.VISITED, dimension, now).size();
            int danger = agents[0].memory().recall(SpatialMemory.Kind.DANGER, dimension, now).size()
                    + agents[1].memory().recall(SpatialMemory.Kind.DANGER, dimension, now).size();
            report(arrived[0] && arrived[1] && interrupts >= 1 && holds[0] >= 1 && holds[1] >= 1 && slots[0] >= 0
                            && slots[1] >= 0 && slots[0] != slots[1] && visited >= 5 && maxY[0] >= 3.9
                            && walkerJourney.leg() == Tactics.Leg.FAILED,
                    "arrived=%s/%s ticks=%d interrupts=%d holds=%d/%d slots=%d/%d maxY=%.1f/%.1f visited=%d danger=%d hurt=%d "
                            + "legs=%s/%s replans=%d/%d regions=%d buildMs=%.2f deferred=%d memoryKB=%.0f walker=%s '%s' decisionMicros=%.1f/%.1f",
                    arrived[0], arrived[1], ticks, interrupts, holds[0], holds[1], slots[0], slots[1], maxY[0], maxY[1],
                    visited, danger, hurt, journeys[0].leg(), journeys[1].leg(), journeys[0].replans(), journeys[1].replans(),
                    map.regions(), map.buildNanos() / 1e6, map.deferred(), map.memoryEstimate() / 1024.0,
                    walkerJourney.leg(), walkerJourney.reason(), timed[0].micros(), timed[1].micros());
            return true;
        }

        @Override void finish() {
            for (int i = 0; i < 2; i++) {
                if (agents[i] != null) agents[i].detach();
                if (spiders[i] != null) spiders[i].discard();
            }
            if (walking != null) walking.detach();
            if (walker != null) walker.discard();
            force(overworld, o.offset(-4, 0, -4), o.offset(70, 0, 20), false);
        }
    }
}
