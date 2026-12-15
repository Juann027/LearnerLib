package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleBiFunction;
import java.util.function.ToDoubleFunction;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Reusable tactical behaviour primitives for {@link Observatory.Agent} programs (since 2.2.0).
 *
 * <p>Every factory returns a new stateful {@link Cognition.Action}: create one per agent, as with the
 * other {@link Cognition} composites. The primitives only move the agent through its
 * {@link Movement.Driver}; they never teleport, never read targets the agent has not perceived (all
 * target positions come from callbacks, normally {@link Evidence#estimate}) and never load chunks.
 * Gameplay rules (attacks, abilities, when to flee) stay with the consumer.
 */
public final class Tactics {
    private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
    private static final int BLOCKED_LIMIT = 3;

    private Tactics() {}

    // ---------------------------------------------------------------- geometry (pure, deterministic)

    /** Horizontal point {@code distance} blocks from {@code from}, directly away from {@code threat}. */
    public static Vec3 away(Vec3 from, Vec3 threat, double distance) {
        double x = from.x - threat.x;
        double z = from.z - threat.z;
        double length = Math.sqrt(x * x + z * z);
        if (length < 1e-6) {
            x = 1;
            z = 0;
            length = 1;
        }
        return new Vec3(from.x + x / length * distance, from.y, from.z + z / length * distance);
    }

    /**
     * {@code count} deterministic search points on a sunflower spiral around {@code center}, at most
     * {@code radius} blocks away. The rotation depends only on {@code seed}, so the same agent searches
     * the same pattern for the same origin.
     */
    public static List<Vec3> searchPoints(Vec3 center, double radius, int count, long seed) {
        if (count < 1 || count > 32 || !(radius > 0) || radius > 32) {
            throw new IllegalArgumentException("Search needs 1-32 points within 32 blocks");
        }
        long mixed = seed * 0x9E3779B97F4A7C15L;
        mixed = (mixed ^ (mixed >>> 33)) * 0xFF51AFD7ED558CCDL;
        mixed = (mixed ^ (mixed >>> 33)) * 0xC4CEB9FE1A85EC53L;
        mixed ^= mixed >>> 33;
        double rotation = (mixed >>> 11) * 0x1.0p-53 * Math.PI * 2;
        var points = new ArrayList<Vec3>(count);
        for (int i = 0; i < count; i++) {
            double r = radius * Math.sqrt((i + 1.0) / count);
            double angle = rotation + i * GOLDEN_ANGLE;
            points.add(new Vec3(center.x + Math.cos(angle) * r, center.y, center.z + Math.sin(angle) * r));
        }
        return points;
    }

    /**
     * Flanking point beside {@code target}: the target-to-attacker direction rotated by
     * {@code angleDegrees} (positive counter-clockwise), {@code distance} blocks from the target.
     */
    public static Vec3 flankPoint(Vec3 target, Vec3 attacker, double distance, double angleDegrees) {
        double x = attacker.x - target.x;
        double z = attacker.z - target.z;
        double length = Math.sqrt(x * x + z * z);
        if (length < 1e-6) {
            x = 1;
            z = 0;
            length = 1;
        }
        double angle = Math.toRadians(angleDegrees);
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        double rx = (x * cos - z * sin) / length;
        double rz = (x * sin + z * cos) / length;
        return new Vec3(target.x + rx * distance, attacker.y, target.z + rz * distance);
    }

    /**
     * Where to stand to keep between {@code min} and {@code max} blocks (horizontal) from
     * {@code target}, or null when {@code self} is already inside the band.
     */
    public static Vec3 band(Vec3 self, Vec3 target, double min, double max) {
        if (!(min >= 0) || max < min) {
            throw new IllegalArgumentException("Invalid distance band");
        }
        double x = self.x - target.x;
        double z = self.z - target.z;
        double distance = Math.sqrt(x * x + z * z);
        if (distance >= min && distance <= max) {
            return null;
        }
        double wanted = (min + max) / 2;
        if (distance < 1e-6) {
            return new Vec3(target.x + wanted, self.y, target.z);
        }
        return new Vec3(target.x + x / distance * wanted, self.y, target.z + z / distance * wanted);
    }

    private static double horizontal(Vec3 a, Vec3 b) {
        double x = a.x - b.x;
        double z = a.z - b.z;
        return Math.sqrt(x * x + z * z);
    }

    // ---------------------------------------------------------------- settings

    /** Pursuit tuning: {@code repath} is the goal drift (blocks) tolerated before re-targeting. */
    public record Pursuit(double speed, double reach, double repath) {
        public static final Pursuit DEFAULT = new Pursuit(1.0, 2.0, 2.5);

        public Pursuit {
            check(speed);
            if (!(reach > 0) || !(repath >= 0)) {
                throw new IllegalArgumentException("Invalid pursuit settings");
            }
        }
    }

    /**
     * Investigation tuning. The agent walks to the lead, then visits {@code points} search points within
     * {@code radius}, spending at most {@code pointTicks} on each, and abandons after {@code maxTicks}
     * or when the lead's confidence falls below {@code minConfidence}.
     */
    public record Search(double speed, int radius, int points, int pointTicks, int maxTicks, double minConfidence) {
        public static final Search DEFAULT = new Search(1.0, 8, 6, 100, 1_200, 0.1);

        public Search {
            check(speed);
            if (radius < 1 || radius > 32 || points < 0 || points > 32 || pointTicks < 1 || maxTicks < pointTicks
                    || !(minConfidence >= 0) || minConfidence > 1) {
                throw new IllegalArgumentException("Invalid search settings");
            }
        }
    }

    private static void check(double speed) {
        if (!Double.isFinite(speed) || speed <= 0 || speed > 4) {
            throw new IllegalArgumentException("Invalid movement speed");
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private static BlockPos block(Vec3 position) {
        return BlockPos.containing(position.x, position.y + 0.01, position.z);
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos);
    }

    private static RouteSearch.Mode mode(Observatory.Agent agent) {
        var mob = agent.mob();
        if (mob.isNoGravity()) {
            return RouteSearch.Mode.FLY;
        }
        return mob.isInWater() && !mob.onGround() ? RouteSearch.Mode.SWIM : RouteSearch.Mode.GROUND;
    }

    private static void failedRoute(Observatory.Agent agent, BlockPos goal) {
        agent.memory().remember(SpatialMemory.Kind.NAVIGATION_FAILURE, agent.level().dimension(), goal,
                SpatialMemory.Source.LEARNED, 0.8, agent.now(), 2_400);
    }

    /**
     * Makes the agent's driver avoid remembered danger and failed routes: installs
     * {@link SpatialMemory#penalties} as the driver's cost penalty.
     */
    public static void avoidRemembered(Observatory.Agent agent) {
        agent.movement().penalty(agent.memory().penalties(agent.level().dimension(), agent::now));
    }

    // ---------------------------------------------------------------- pursuit

    /**
     * Pursues the subject returned by {@code target} using the agent's own evidence. SUCCESS when the
     * subject is observed within reach; FAILURE when there is no estimate, when the agent reaches a
     * predicted (not observed) position, or after repeated blocked routes, which are remembered as
     * navigation failures. Small target movements (below {@code repath}) do not re-target the driver.
     */
    public static Cognition.Action<Observatory.Agent> pursue(Function<Observatory.Agent, UUID> target, Pursuit settings) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(settings);
        return new Cognition.Action<>() {
            private BlockPos goal;
            private int blocked;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var subject = target.apply(agent);
                var estimate = subject == null ? null : agent.evidence().estimate(subject, agent.now());
                if (estimate == null) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                agent.engage(40);
                var dimension = agent.level().dimension();
                if (estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                    agent.memory().remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, dimension, block(estimate.observed()),
                            subject, SpatialMemory.Source.PERCEIVED, estimate.confidence(), agent.now(), 1_200);
                }
                var position = agent.mob().position();
                if (horizontal(position, estimate.position()) <= settings.reach()
                        && Math.abs(position.y - estimate.position().y) < 2.5) {
                    stop(agent);
                    return estimate.knowledge() == Evidence.Knowledge.OBSERVED
                            ? Cognition.Status.SUCCESS : Cognition.Status.FAILURE;
                }
                var next = block(estimate.position());
                var state = agent.movement().state();
                if (goal == null || !goal.closerThan(next, settings.repath()) || state == Movement.State.IDLE
                        || state == Movement.State.ARRIVED) {
                    goal = next;
                    agent.movement().moveTo(goal, mode(agent), settings.speed());
                } else if (state == Movement.State.BLOCKED) {
                    if (++blocked >= BLOCKED_LIMIT) {
                        failedRoute(agent, goal);
                        stop(agent);
                        return Cognition.Status.FAILURE;
                    }
                    agent.movement().moveTo(goal, mode(agent), settings.speed());
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                blocked = 0;
                if (goal != null) agent.movement().stop();
                goal = null;
            }
        };
    }

    // ---------------------------------------------------------------- stalking

    /** Stalking phases reported by {@link Stalker#phase()} (since 2.4.0-dev). */
    public enum StalkPhase { IDLE, FOLLOW, HIDE, APPROACH, SEARCH }

    /**
     * Stalking settings (since 2.4.0-dev).
     *
     * @param speed       movement speed
     * @param keep        distance kept behind the subject while following, 4 to 24 blocks
     * @param reach       distance at which the stalk succeeds, 1 to 4 blocks
     * @param patience    ticks unseen before closing in from behind, 0 to 1200
     * @param coverRadius how far to look for cover when the subject looks at the stalker, 2 to 16 blocks
     */
    public record Stalking(double speed, double keep, double reach, int patience, int coverRadius) {
        public static final Stalking DEFAULT = new Stalking(1.0, 10, 2.0, 60, 8);

        public Stalking {
            check(speed);
            if (!(keep >= 4) || keep > 24 || !(reach >= 1) || reach > 4 || patience < 0 || patience > 1200
                    || coverRadius < 2 || coverRadius > 16) {
                throw new IllegalArgumentException("Invalid stalking settings");
            }
        }
    }

    /**
     * Follows a subject unseen and closes in from behind (since 2.4.0-dev). It knows only what the agent's
     * evidence says: while the subject is observed it keeps {@code keep} blocks behind it, out of its view;
     * when the subject looks at the stalker (one sight check every four ticks, from the subject's eyes) it
     * breaks line of sight at the nearest cover it finds, or stands still when there is none; after
     * {@code patience} ticks unseen, or once within {@code keep}, it approaches from behind. When the
     * subject is only predicted or remembered it goes to that position and fails there if the subject is
     * not found. While active it adds a cost to cells in front of the subject to the driver's own penalty,
     * and restores the driver's penalty on stop. SUCCESS within {@code reach}; FAILURE when the subject is
     * lost or routes stay blocked. Combine with {@link Movement.Driver#terrain} to let the stalker dig or
     * build its way after the subject.
     */
    public static final class Stalker implements Cognition.Action<Observatory.Agent> {
        private static final int LOOK_TICKS = 4;
        private static final int CANDIDATES = 8;
        private static final int RAYS_PER_TICK = 2;
        private final Function<Observatory.Agent, UUID> target;
        private final Stalking settings;
        private StalkPhase phase = StalkPhase.IDLE;
        private BlockPos goal;
        private int blocked;
        private long nextLook;
        private boolean watched;
        private int unseen;
        private int exposures;
        private List<Vec3> cover;
        private int coverNext;
        private BlockPos hide;
        private Vec3 seenAt;
        private Vec3 seenLook;
        private java.util.function.ToIntFunction<BlockPos> saved;
        private boolean installed;

        Stalker(Function<Observatory.Agent, UUID> target, Stalking settings) {
            this.target = Objects.requireNonNull(target);
            this.settings = Objects.requireNonNull(settings);
        }

        public StalkPhase phase() { return phase; }

        /** Times the subject looked at the stalker. */
        public int exposures() { return exposures; }

        @Override public Cognition.Status tick(Observatory.Agent agent) {
            var subject = target.apply(agent);
            var estimate = subject == null ? null : agent.evidence().estimate(subject, agent.now());
            if (estimate == null) {
                stop(agent);
                return Cognition.Status.FAILURE;
            }
            agent.engage(40);
            var level = agent.level();
            var self = agent.mob();
            var where = estimate.position();
            double distance = horizontal(self.position(), where);
            boolean close = distance <= settings.reach() && Math.abs(self.getY() - where.y) < 2.5;
            if (estimate.knowledge() != Evidence.Knowledge.OBSERVED) {
                phase = StalkPhase.SEARCH;
                watched = false;
                if (close) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                return go(agent, block(where));
            }
            agent.memory().remember(SpatialMemory.Kind.LAST_KNOWN_TARGET, level.dimension(), block(estimate.observed()),
                    subject, SpatialMemory.Source.PERCEIVED, estimate.confidence(), agent.now(), 1_200);
            if (close) {
                stop(agent);
                return Cognition.Status.SUCCESS;
            }
            // Only an observed subject is read, and only what the stalker sees: where it is and where it looks.
            var body = level.getEntity(subject) instanceof net.minecraft.world.entity.LivingEntity living
                    && living.position().distanceToSqr(estimate.observed()) < 4 ? living : null;
            seenAt = where;
            seenLook = body == null ? flat(where.subtract(self.position())) : flat(body.getLookAngle());
            install(agent);
            if (agent.now() >= nextLook) {
                nextLook = agent.now() + LOOK_TICKS;
                boolean was = watched;
                watched = body != null && switch (Environment.visibility(level, body, self.getEyePosition(), 48)) {
                    case DIRECT, PERIPHERAL -> true;
                    default -> false;
                };
                if (watched && !was) {
                    exposures++;
                    // Freeze at once: any step toward the old goal is a step in plain view.
                    if (goal != null) agent.movement().stop();
                    goal = null;
                }
            }
            if (watched) {
                unseen = 0;
                phase = StalkPhase.HIDE;
                return hide(agent, body);
            }
            cover = null;
            hide = null;
            unseen++;
            Vec3 point;
            if (unseen >= settings.patience() || distance <= settings.keep()) {
                phase = StalkPhase.APPROACH;
                point = where.subtract(seenLook.scale(Math.min(1.5, settings.reach() * 0.75)));
            } else {
                phase = StalkPhase.FOLLOW;
                point = where.subtract(seenLook.scale(settings.keep()));
            }
            return go(agent, block(point));
        }

        /** Breaks line of sight: the nearest sampled cover the subject cannot see, or standing still. */
        private Cognition.Status hide(Observatory.Agent agent, net.minecraft.world.entity.LivingEntity body) {
            var level = agent.level();
            var self = agent.mob();
            double eye = self.getEyeHeight();
            var eyes = body.getEyePosition();
            if (hide != null) {
                if (clear(level, eyes, Vec3.atBottomCenterOf(hide).add(0, eye, 0), agent)) {
                    hide = null; // The subject moved and now sees that spot.
                } else {
                    return go(agent, hide);
                }
            }
            if (cover == null) {
                cover = new ArrayList<>(searchPoints(self.position(), settings.coverRadius(), CANDIDATES,
                        self.getUUID().getLeastSignificantBits() ^ agent.now()));
                var from = self.position();
                cover.sort(java.util.Comparator.comparingDouble(point -> horizontal(point, from)));
                coverNext = 0;
            }
            for (int budget = RAYS_PER_TICK; budget > 0 && coverNext < cover.size(); coverNext++) {
                var stand = standable(level, block(cover.get(coverNext)));
                if (stand == null || agent.memory().penalty(level.dimension(), stand, agent.now()) > 0) {
                    continue;
                }
                // Cover must not bring the stalker closer to the subject while it is watched.
                if (horizontal(Vec3.atBottomCenterOf(stand), eyes) + 0.5 < horizontal(self.position(), eyes)) {
                    continue;
                }
                budget--;
                if (!clear(level, eyes, Vec3.atBottomCenterOf(stand).add(0, eye, 0), agent)) {
                    hide = stand;
                    return go(agent, hide);
                }
            }
            if (coverNext >= cover.size()) {
                // No cover nearby: freeze until the subject looks away.
                if (goal != null) agent.movement().stop();
                goal = null;
            }
            return Cognition.Status.RUNNING;
        }

        private Cognition.Status go(Observatory.Agent agent, BlockPos next) {
            var state = agent.movement().state();
            if (goal == null || !goal.closerThan(next, 2.5) || state == Movement.State.IDLE
                    || state == Movement.State.ARRIVED) {
                goal = next;
                agent.movement().moveTo(goal, mode(agent), settings.speed());
            } else if (state == Movement.State.BLOCKED) {
                if (++blocked >= BLOCKED_LIMIT) {
                    failedRoute(agent, goal);
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                agent.movement().moveTo(goal, mode(agent), settings.speed());
            }
            return Cognition.Status.RUNNING;
        }

        /** Adds a cost to cells in front of the subject, within 24 blocks and 60 degrees of its look. */
        private void install(Observatory.Agent agent) {
            if (installed) {
                return;
            }
            installed = true;
            var driver = agent.movement();
            saved = driver.penaltyFunction();
            var base = saved;
            driver.penalty(pos -> {
                int cost = base == null ? 0 : base.applyAsInt(pos);
                var at = seenAt;
                var look = seenLook;
                if (at != null && look != null) {
                    double dx = pos.getX() + 0.5 - at.x, dz = pos.getZ() + 0.5 - at.z;
                    double length = Math.sqrt(dx * dx + dz * dz);
                    if (length > 1 && length < 24 && (dx * look.x + dz * look.z) / length > 0.5) {
                        cost += 16;
                    }
                }
                return Math.min(64, cost);
            });
        }

        @Override public void stop(Observatory.Agent agent) {
            if (installed) {
                agent.movement().penalty(saved);
                installed = false;
                saved = null;
            }
            if (goal != null) agent.movement().stop();
            goal = null;
            blocked = 0;
            cover = null;
            hide = null;
            unseen = 0;
            watched = false;
            phase = StalkPhase.IDLE;
        }

        private static Vec3 flat(Vec3 direction) {
            double length = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
            return length < 1.0E-6 ? new Vec3(1, 0, 0) : new Vec3(direction.x / length, 0, direction.z / length);
        }
    }

    /** A {@link Stalker} of the subject returned by {@code target} (since 2.4.0-dev). */
    public static Stalker stalk(Function<Observatory.Agent, UUID> target, Stalking settings) {
        return new Stalker(target, settings);
    }

    // ---------------------------------------------------------------- investigation

    /** Investigation phases reported by {@link Investigation#phase()}. */
    public enum Phase { IDLE, APPROACH, SEARCH, FOUND, ABANDONED }

    /**
     * Investigation of a lead (last known position, sound, vibration, shared sighting). The action is
     * also a small report: its phase, origin and counters show why it ended.
     */
    public static final class Investigation implements Cognition.Action<Observatory.Agent> {
        private final Function<Observatory.Agent, Evidence.Estimate> lead;
        private final Search settings;
        private Phase phase = Phase.IDLE;
        private Vec3 origin;
        private List<Vec3> points = List.of();
        private int index;
        private int checked = -1;
        private long started;
        private long pointStarted;
        private int visited;
        private int skipped;
        private int restarts;
        private double confidence;

        Investigation(Function<Observatory.Agent, Evidence.Estimate> lead, Search settings) {
            this.lead = Objects.requireNonNull(lead);
            this.settings = Objects.requireNonNull(settings);
        }

        public Phase phase() { return phase; }
        public Vec3 origin() { return origin; }
        public int visited() { return visited; }
        public int skipped() { return skipped; }
        public int restarts() { return restarts; }
        /** Confidence of the lead at the last tick. */
        public double confidence() { return confidence; }

        @Override public Cognition.Status tick(Observatory.Agent agent) {
            long now = agent.now();
            var estimate = lead.apply(agent);
            confidence = estimate == null ? 0 : estimate.confidence();
            if (estimate != null && estimate.knowledge() == Evidence.Knowledge.OBSERVED) {
                end(agent, Phase.FOUND);
                return Cognition.Status.SUCCESS;
            }
            if (phase == Phase.IDLE || phase == Phase.FOUND || phase == Phase.ABANDONED) {
                if (estimate == null || confidence < settings.minConfidence()) {
                    phase = Phase.ABANDONED;
                    return Cognition.Status.FAILURE;
                }
                begin(agent, estimate.position(), now);
            } else if (estimate != null && confidence >= settings.minConfidence()
                    && horizontal(estimate.position(), origin) > 4) {
                restarts++;
                begin(agent, estimate.position(), now);
            } else if (phase == Phase.APPROACH && (estimate == null || confidence < settings.minConfidence())) {
                end(agent, Phase.ABANDONED);
                return Cognition.Status.FAILURE;
            }
            if (now - started > settings.maxTicks()) {
                end(agent, Phase.ABANDONED);
                return Cognition.Status.FAILURE;
            }
            var position = agent.mob().position();
            if (phase == Phase.APPROACH) {
                var state = agent.movement().moveTo(block(origin), mode(agent), settings.speed());
                if (horizontal(position, origin) <= 1.5 || state == Movement.State.ARRIVED
                        || state == Movement.State.BLOCKED || now - pointStarted > settings.pointTicks() * 2L) {
                    if (state == Movement.State.BLOCKED) {
                        failedRoute(agent, block(origin));
                    }
                    searched(agent, origin);
                    points = settings.points() == 0 ? List.of() : searchPoints(origin, settings.radius(), settings.points(),
                            agent.mob().getUUID().getLeastSignificantBits() ^ block(origin).asLong());
                    index = 0;
                    checked = -1;
                    phase = Phase.SEARCH;
                    pointStarted = now;
                    agent.movement().stop();
                }
                return Cognition.Status.RUNNING;
            }
            while (index < points.size()) {
                var point = points.get(index);
                var goal = block(point);
                if (checked != index) {
                    checked = index;
                    pointStarted = now;
                    if (!usable(agent, goal)) {
                        skipped++;
                        index++;
                        continue;
                    }
                }
                var state = agent.movement().moveTo(goal, mode(agent), settings.speed());
                if (horizontal(position, point) <= 1.5 || state == Movement.State.ARRIVED
                        || state == Movement.State.BLOCKED || now - pointStarted > settings.pointTicks()) {
                    if (state == Movement.State.BLOCKED) {
                        failedRoute(agent, goal);
                    } else {
                        visited++;
                    }
                    searched(agent, point);
                    index++;
                    pointStarted = now;
                    agent.movement().stop();
                    if (index < points.size()) {
                        return Cognition.Status.RUNNING;
                    }
                    break;
                }
                return Cognition.Status.RUNNING;
            }
            end(agent, Phase.ABANDONED);
            return Cognition.Status.FAILURE;
        }

        private boolean usable(Observatory.Agent agent, BlockPos goal) {
            var dimension = agent.level().dimension();
            long now = agent.now();
            return loaded(agent.level(), goal)
                    && agent.memory().near(SpatialMemory.Kind.SEARCHED, dimension, goal, 2, now) < 0.5
                    && agent.memory().near(SpatialMemory.Kind.NAVIGATION_FAILURE, dimension, goal, 1.5, now) < 0.3
                    && agent.memory().near(SpatialMemory.Kind.DANGER, dimension, goal, 3, now) < 0.5;
        }

        private void searched(Observatory.Agent agent, Vec3 point) {
            agent.memory().remember(SpatialMemory.Kind.SEARCHED, agent.level().dimension(), block(point),
                    SpatialMemory.Source.PERCEIVED, 0.9, agent.now(), 1_200);
        }

        private void begin(Observatory.Agent agent, Vec3 position, long now) {
            origin = position;
            phase = Phase.APPROACH;
            if (started == 0 || restarts == 0) {
                started = now;
            }
            pointStarted = now;
            points = List.of();
            index = 0;
            checked = -1;
        }

        private void end(Observatory.Agent agent, Phase result) {
            phase = result;
            points = List.of();
            index = 0;
            started = 0;
            agent.movement().stop();
        }

        @Override public void stop(Observatory.Agent agent) {
            if (phase == Phase.APPROACH || phase == Phase.SEARCH) {
                end(agent, Phase.IDLE);
            }
            restarts = 0;
        }
    }

    /** Investigates {@code lead}; SUCCESS when the subject is observed again, FAILURE when abandoned. */
    public static Investigation investigate(Function<Observatory.Agent, Evidence.Estimate> lead, Search settings) {
        return new Investigation(lead, settings);
    }

    /** The agent's own estimate of {@code subject}, for {@link #investigate}. */
    public static Function<Observatory.Agent, Evidence.Estimate> lead(Function<Observatory.Agent, UUID> subject) {
        Objects.requireNonNull(subject);
        return agent -> {
            var id = subject.apply(agent);
            return id == null ? null : agent.evidence().estimate(id, agent.now());
        };
    }

    // ---------------------------------------------------------------- retreat and threat avoidance

    /**
     * Retreats from the threat position returned by {@code threat} (null means no threat: SUCCESS).
     * Prefers a remembered SAFE place that is at least {@code distance} from the threat and farther
     * from it than the agent; otherwise moves directly away. The threat position is remembered as
     * DANGER and the place where the agent ends up safe as SAFE, so later retreats can reuse it.
     */
    public static Cognition.Action<Observatory.Agent> retreat(Function<Observatory.Agent, Vec3> threat, int distance,
                                                              double speed) {
        Objects.requireNonNull(threat);
        check(speed);
        if (distance < 2 || distance > 32) {
            throw new IllegalArgumentException("Retreat distance must be 2-32");
        }
        return new Cognition.Action<>() {
            private BlockPos goal;
            private int blocked;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var danger = threat.apply(agent);
                if (danger == null) {
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                agent.engage(40);
                var dimension = agent.level().dimension();
                var memory = agent.memory();
                long now = agent.now();
                var position = agent.mob().position();
                if (goal == null) {
                    memory.remember(SpatialMemory.Kind.DANGER, dimension, block(danger), SpatialMemory.Source.PERCEIVED,
                            0.7, now, 2_400);
                }
                if (horizontal(position, danger) >= distance) {
                    memory.remember(SpatialMemory.Kind.SAFE, dimension, agent.mob().blockPosition(),
                            SpatialMemory.Source.LEARNED, 0.6, now, 6_000);
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                if (goal == null || agent.movement().state() == Movement.State.BLOCKED) {
                    if (goal != null && ++blocked >= BLOCKED_LIMIT) {
                        failedRoute(agent, goal);
                        stop(agent);
                        return Cognition.Status.FAILURE;
                    }
                    goal = choose(agent, position, danger, blocked);
                }
                agent.movement().moveTo(goal, mode(agent), speed);
                return Cognition.Status.RUNNING;
            }

            private BlockPos choose(Observatory.Agent agent, Vec3 position, Vec3 danger, int attempt) {
                double own = horizontal(position, danger);
                for (var place : agent.memory().recall(SpatialMemory.Kind.SAFE, agent.level().dimension(), agent.now())) {
                    var center = Vec3.atBottomCenterOf(place.pos());
                    if (horizontal(center, danger) >= distance && horizontal(center, danger) > own
                            && horizontal(center, position) <= 2.5 * distance && loaded(agent.level(), place.pos())
                            && !place.pos().equals(goal)) {
                        return place.pos();
                    }
                }
                // Rotate the escape direction on each retry so a blocked line is not tried again.
                var away = flankPoint(position, danger, distance + 1, attempt == 0 ? 180 : 180 + 50 * (attempt % 2 == 0 ? attempt : -attempt));
                return block(new Vec3(away.x, position.y, away.z));
            }

            @Override public void stop(Observatory.Agent agent) {
                blocked = 0;
                if (goal != null) agent.movement().stop();
                goal = null;
            }
        };
    }

    // ---------------------------------------------------------------- patrol and guard

    /**
     * Patrols {@code route} forever (RUNNING), waiting {@code dwell} ticks at each waypoint. Waypoints
     * that recently failed or lie near remembered danger are skipped; a blocked waypoint is
     * remembered as a navigation failure. The waypoint index survives interruptions.
     */
    public static Cognition.Action<Observatory.Agent> patrol(List<BlockPos> route, double speed, int dwell) {
        var waypoints = List.copyOf(route);
        check(speed);
        if (waypoints.isEmpty() || waypoints.size() > 64 || dwell < 0 || dwell > 1_200) {
            throw new IllegalArgumentException("Patrol needs 1-64 waypoints and dwell 0-1200");
        }
        return new Cognition.Action<>() {
            private int index;
            private long waitUntil = -1;
            private boolean moving;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                long now = agent.now();
                if (waitUntil > now) {
                    return Cognition.Status.RUNNING;
                }
                var dimension = agent.level().dimension();
                for (int attempt = 0; attempt < waypoints.size(); attempt++) {
                    var goal = waypoints.get(index);
                    if (!moving && (!loaded(agent.level(), goal)
                            || agent.memory().near(SpatialMemory.Kind.NAVIGATION_FAILURE, dimension, goal, 1.5, now) >= 0.3
                            || agent.memory().near(SpatialMemory.Kind.DANGER, dimension, goal, 4, now) >= 0.5)) {
                        index = (index + 1) % waypoints.size();
                        continue;
                    }
                    var state = agent.movement().moveTo(goal, mode(agent), speed);
                    moving = true;
                    if (state == Movement.State.ARRIVED || agent.mob().blockPosition().closerThan(goal, 1.5)) {
                        agent.memory().remember(SpatialMemory.Kind.VISITED, dimension, goal, SpatialMemory.Source.PERCEIVED,
                                0.5, now, 2_400);
                        next(agent, now + dwell);
                    } else if (state == Movement.State.BLOCKED) {
                        failedRoute(agent, goal);
                        next(agent, now);
                    }
                    return Cognition.Status.RUNNING;
                }
                waitUntil = now + 20;
                return Cognition.Status.RUNNING;
            }

            private void next(Observatory.Agent agent, long until) {
                index = (index + 1) % waypoints.size();
                waitUntil = until;
                moving = false;
                agent.movement().stop();
            }

            @Override public void stop(Observatory.Agent agent) {
                if (moving) agent.movement().stop();
                moving = false;
                waitUntil = -1;
            }
        };
    }

    /** Returns to {@code post} whenever the agent is more than {@code radius} blocks away. Always RUNNING. */
    public static Cognition.Action<Observatory.Agent> guard(Function<Observatory.Agent, BlockPos> post, double radius,
                                                            double speed) {
        Objects.requireNonNull(post);
        check(speed);
        if (!(radius >= 1) || radius > 64) {
            throw new IllegalArgumentException("Guard radius must be 1-64");
        }
        return new Cognition.Action<>() {
            private boolean returning;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var target = post.apply(agent);
                if (target == null) {
                    return Cognition.Status.FAILURE;
                }
                boolean outside = !agent.mob().blockPosition().closerThan(target, radius);
                if (outside || returning) {
                    var state = agent.movement().moveTo(target, mode(agent), speed);
                    returning = state != Movement.State.ARRIVED && !agent.mob().blockPosition().closerThan(target, 1.5)
                            && state != Movement.State.BLOCKED;
                    if (!returning) {
                        agent.movement().stop();
                    }
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                if (returning) agent.movement().stop();
                returning = false;
            }
        };
    }

    // ---------------------------------------------------------------- combat positioning

    /**
     * Keeps between {@code min} and {@code max} blocks from the position returned by {@code target}.
     * SUCCESS once inside the band, FAILURE without a target or after repeated blocked routes.
     */
    public static Cognition.Action<Observatory.Agent> keepDistance(Function<Observatory.Agent, Vec3> target, double min,
                                                                   double max, double speed) {
        Objects.requireNonNull(target);
        check(speed);
        band(Vec3.ZERO, Vec3.ZERO, min, max);
        return new Cognition.Action<>() {
            private BlockPos goal;
            private int blocked;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var position = target.apply(agent);
                if (position == null) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                agent.engage(40);
                var wanted = band(agent.mob().position(), position, min, max);
                if (wanted == null) {
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                var next = block(wanted);
                if (agent.movement().state() == Movement.State.BLOCKED && goal != null) {
                    if (++blocked >= BLOCKED_LIMIT) {
                        failedRoute(agent, goal);
                        stop(agent);
                        return Cognition.Status.FAILURE;
                    }
                    // Slide sideways around the band instead of retrying the same point.
                    next = block(flankPoint(position, wanted, (min + max) / 2, blocked % 2 == 0 ? 40 : -40));
                }
                if (goal == null || !goal.closerThan(next, 1.5)) {
                    goal = next;
                    agent.movement().moveTo(goal, mode(agent), speed);
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                blocked = 0;
                if (goal != null) agent.movement().stop();
                goal = null;
            }
        };
    }

    /**
     * Moves to the nearest sampled position within {@code radius} that blocks line of sight from the
     * threat. At most {@code samples} (1-16) ray casts are spent per decision tick, and only loaded,
     * standable positions are considered. SUCCESS when covered, FAILURE when no cover was found.
     */
    public static Cognition.Action<Observatory.Agent> seekCover(Function<Observatory.Agent, Vec3> threat, int radius,
                                                                int samples, double speed) {
        Objects.requireNonNull(threat);
        check(speed);
        if (radius < 2 || radius > 16 || samples < 1 || samples > 16) {
            throw new IllegalArgumentException("Cover needs radius 2-16 and 1-16 samples");
        }
        return new Cognition.Action<>() {
            private BlockPos goal;
            private List<Vec3> candidates;
            private int next;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var danger = threat.apply(agent);
                if (danger == null) {
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                agent.engage(40);
                var level = agent.level();
                double eye = agent.mob().getEyeHeight();
                if (goal != null) {
                    if (agent.mob().blockPosition().closerThan(goal, 1.2)) {
                        boolean covered = !clear(level, danger, Vec3.atBottomCenterOf(goal).add(0, eye, 0), agent);
                        stop(agent);
                        return covered ? Cognition.Status.SUCCESS : Cognition.Status.FAILURE;
                    }
                    if (agent.movement().moveTo(goal, mode(agent), speed) == Movement.State.BLOCKED) {
                        failedRoute(agent, goal);
                        goal = null;
                    }
                    return Cognition.Status.RUNNING;
                }
                if (candidates == null) {
                    candidates = new ArrayList<>(searchPoints(agent.mob().position(), radius, 16,
                            agent.mob().getUUID().getMostSignificantBits()));
                    var self = agent.mob().position();
                    candidates.sort(java.util.Comparator.comparingDouble(point -> horizontal(point, self)));
                    next = 0;
                }
                for (int budget = samples; budget > 0 && next < candidates.size(); next++) {
                    var pos = block(candidates.get(next));
                    var stand = standable(level, pos);
                    if (stand == null || agent.memory().penalty(level.dimension(), stand, agent.now()) > 0) {
                        continue;
                    }
                    budget--;
                    if (!clear(level, danger, Vec3.atBottomCenterOf(stand).add(0, eye, 0), agent)) {
                        goal = stand;
                        agent.movement().moveTo(goal, mode(agent), speed);
                        return Cognition.Status.RUNNING;
                    }
                }
                if (next >= candidates.size()) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                if (goal != null) agent.movement().stop();
                candidates = null;
                goal = null;
            }
        };
    }

    private static boolean clear(ServerLevel level, Vec3 from, Vec3 to, Observatory.Agent agent) {
        if (!loaded(level, BlockPos.containing(from)) || !loaded(level, BlockPos.containing(to))) {
            return true;
        }
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, agent.mob()))
                .getType() == HitResult.Type.MISS;
    }

    /** A loaded position near {@code pos} (same level, one up or down) with a solid floor and two free blocks. */
    private static BlockPos standable(ServerLevel level, BlockPos pos) {
        for (int dy : new int[] {0, 1, -1}) {
            var feet = pos.above(dy);
            if (!loaded(level, feet)) {
                return null;
            }
            var below = feet.below();
            if (level.getBlockState(below).isFaceSturdy(level, below, net.minecraft.core.Direction.UP)
                    && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                    && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()) {
                return feet;
            }
        }
        return null;
    }

    /**
     * Moves to a flanking point beside the target position. With a squad member, the point is reserved
     * so squad mates choose the other side (or wait); the reservation is released on stop. Tries the
     * left side, then the right; SUCCESS on arrival, FAILURE when both are blocked or reserved.
     */
    public static Cognition.Action<Observatory.Agent> flank(Function<Observatory.Agent, Vec3> target,
                                                            Function<Observatory.Agent, Squad.Member> squad,
                                                            double distance, double speed) {
        Objects.requireNonNull(target);
        check(speed);
        if (!(distance >= 2) || distance > 16) {
            throw new IllegalArgumentException("Flank distance must be 2-16");
        }
        return new Cognition.Action<>() {
            private BlockPos goal;
            private int side;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var position = target.apply(agent);
                if (position == null) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                agent.engage(40);
                var member = squad == null ? null : squad.apply(agent);
                long now = agent.now();
                while (goal == null) {
                    if (side > 1) {
                        stop(agent);
                        return Cognition.Status.FAILURE;
                    }
                    var candidate = block(flankPoint(position, agent.mob().position(), distance, side == 0 ? 75 : -75));
                    if (!loaded(agent.level(), candidate) || agent.memory().penalty(agent.level().dimension(), candidate, now) > 0
                            || (member != null && !member.reserve(candidate, 2, now, 100))) {
                        side++;
                        continue;
                    }
                    goal = candidate;
                }
                var state = agent.movement().moveTo(goal, mode(agent), speed);
                if (state == Movement.State.ARRIVED || agent.mob().blockPosition().closerThan(goal, 1.5)) {
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                if (state == Movement.State.BLOCKED) {
                    failedRoute(agent, goal);
                    if (member != null) {
                        member.release();
                    }
                    goal = null;
                    side++;
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                if (goal != null) agent.movement().stop();
                side = 0;
                var member = squad == null ? null : squad.apply(agent);
                if (member != null) {
                    member.release();
                }
                goal = null;
            }
        };
    }

    // ---------------------------------------------------------------- composition

    /**
     * Runs {@code objective}; while {@code interrupt} holds, stops it and runs {@code interruption}
     * instead, then resumes the objective. The objective keeps whatever state its own stop() keeps
     * (for example the patrol index). The returned action counts resumptions for diagnostics.
     */
    public static final class Resumable implements Cognition.Action<Observatory.Agent> {
        private final Cognition.Action<Observatory.Agent> objective;
        private final Predicate<Observatory.Agent> interrupt;
        private final Cognition.Action<Observatory.Agent> interruption;
        private boolean interrupted;
        private int interruptions;
        private int resumptions;

        Resumable(Cognition.Action<Observatory.Agent> objective, Predicate<Observatory.Agent> interrupt,
                  Cognition.Action<Observatory.Agent> interruption) {
            this.objective = Objects.requireNonNull(objective);
            this.interrupt = Objects.requireNonNull(interrupt);
            this.interruption = Objects.requireNonNull(interruption);
        }

        public boolean interrupted() { return interrupted; }
        public int interruptions() { return interruptions; }
        public int resumptions() { return resumptions; }

        @Override public Cognition.Status tick(Observatory.Agent agent) {
            if (interrupt.test(agent)) {
                if (!interrupted) {
                    objective.stop(agent);
                    interrupted = true;
                    interruptions++;
                }
                var status = interruption.tick(agent);
                if (status == Cognition.Status.RUNNING) {
                    return status;
                }
                interruption.stop(agent);
                if (status == Cognition.Status.FAILURE) {
                    return status;
                }
            }
            if (interrupted) {
                interruption.stop(agent);
                interrupted = false;
                resumptions++;
            }
            return objective.tick(agent);
        }

        @Override public void stop(Observatory.Agent agent) {
            if (interrupted) {
                interruption.stop(agent);
                interrupted = false;
            }
            objective.stop(agent);
        }
    }

    public static Resumable resumable(Cognition.Action<Observatory.Agent> objective, Predicate<Observatory.Agent> interrupt,
                                      Cognition.Action<Observatory.Agent> interruption) {
        return new Resumable(objective, interrupt, interruption);
    }

    /**
     * Contextual target selection over the agent's own evidence: scores every remembered subject with
     * {@code score} (non-finite or negative scores exclude it) and keeps the current target unless
     * another beats it by {@code hysteresis}. The returned function is stateful: one per agent.
     */
    public static Function<Observatory.Agent, UUID> targets(ToDoubleBiFunction<Observatory.Agent, Evidence.Estimate> score,
                                                            double hysteresis) {
        Objects.requireNonNull(score);
        if (!(hysteresis >= 0)) {
            throw new IllegalArgumentException("Invalid hysteresis");
        }
        return new Function<>() {
            private UUID current;

            @Override public UUID apply(Observatory.Agent agent) {
                long now = agent.now();
                UUID best = null;
                double bestScore = Double.NEGATIVE_INFINITY;
                double currentScore = Double.NEGATIVE_INFINITY;
                for (var subject : agent.evidence().subjects(now)) {
                    var estimate = agent.evidence().estimate(subject, now);
                    if (estimate == null) {
                        continue;
                    }
                    double value = score.applyAsDouble(agent, estimate);
                    if (!Double.isFinite(value) || value < 0) {
                        continue;
                    }
                    if (subject.equals(current)) {
                        currentScore = value;
                    }
                    if (value > bestScore) {
                        bestScore = value;
                        best = subject;
                    }
                }
                if (current != null && Double.isFinite(currentScore) && bestScore - currentScore <= hysteresis) {
                    return current;
                }
                current = best;
                return best;
            }
        };
    }

    /** Default target score: confidence, halved for non-observed knowledge, divided by distance. */
    public static double proximity(Observatory.Agent agent, Evidence.Estimate estimate) {
        double distance = agent.mob().position().distanceTo(estimate.position());
        double weight = estimate.knowledge() == Evidence.Knowledge.OBSERVED ? 1 : 0.5;
        return estimate.confidence() * weight / (1 + distance / 16);
    }

    /**
     * A utility choice whose score is adjusted by the agent's learned outcomes for {@code key}
     * ({@link Adaptation#adjust}) and whose completion is recorded: SUCCESS as a success, FAILURE as a
     * failure. Interruptions (stop while running) are not recorded. Together with
     * {@link Cognition#utility}, repeatedly failing strategies lose priority and recover with decay.
     */
    public static Cognition.Choice<Observatory.Agent> learned(String key, ToDoubleFunction<Observatory.Agent> score,
                                                              Cognition.Action<Observatory.Agent> action) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(score);
        Objects.requireNonNull(action);
        Cognition.Action<Observatory.Agent> recorded = new Cognition.Action<>() {
            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var status = action.tick(agent);
                if (status != Cognition.Status.RUNNING) {
                    agent.adaptation().record(key, status == Cognition.Status.SUCCESS, agent.now());
                }
                return status;
            }

            @Override public void stop(Observatory.Agent agent) {
                action.stop(agent);
            }
        };
        return new Cognition.Choice<>(agent -> agent.adaptation().adjust(key, score.applyAsDouble(agent), agent.now()),
                recorded);
    }

    /**
     * A {@link Deliberation} option whose score and outcomes go through the agent's {@link Adaptation}
     * under its name, like {@link #learned} (since 2.3.0-dev): repeated failures lower its score, and
     * after {@link Deliberation.Settings#failures} failures in a row it is set aside for a cooldown.
     */
    public static Deliberation.Option<Observatory.Agent> learnedOption(String name, ToDoubleFunction<Observatory.Agent> score,
                                                                       Cognition.Action<Observatory.Agent> action,
                                                                       boolean urgent) {
        var choice = learned(name, score, action);
        return new Deliberation.Option<>(name, choice.score(), choice.action(), urgent);
    }

    /** A deliberation over the agent's game clock (since 2.3.0-dev). */
    public static Deliberation<Observatory.Agent> deliberate(List<Deliberation.Option<Observatory.Agent>> options,
                                                             Deliberation.Settings settings) {
        return new Deliberation<>(options, settings, Observatory.Agent::now);
    }

    // ---------------------------------------------------------------- learning from harm

    /**
     * Wraps an objective so the agent learns where it gets hurt (since 2.3.0-dev). When its health
     * fraction drops by at least {@code minLoss} between two of its decisions, the block it stands on is
     * remembered as {@link SpatialMemory.Kind#DANGER} with source LEARNED, a certainty that grows with
     * the loss, and {@code lifetime} ticks before it fades. With {@link #avoidRemembered} its routes then
     * avoid that place, and {@link #investigate} and {@link #patrol} already skip remembered danger.
     * Healing and damage taken while the wrapper is not running record nothing.
     */
    public static Cognition.Action<Observatory.Agent> wary(Cognition.Action<Observatory.Agent> objective, double minLoss,
                                                          int lifetime) {
        Objects.requireNonNull(objective);
        if (!Double.isFinite(minLoss) || minLoss <= 0 || minLoss > 1 || lifetime < 1
                || lifetime > SpatialMemory.MAX_LIFETIME) {
            throw new IllegalArgumentException("Invalid wariness");
        }
        return new Cognition.Action<>() {
            private double health = Double.NaN;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                double now = agent.healthFraction();
                double loss = health - now;
                if (loss >= minLoss) {
                    agent.memory().remember(SpatialMemory.Kind.DANGER, agent.level().dimension(),
                            agent.mob().blockPosition(), SpatialMemory.Source.LEARNED,
                            Math.clamp(0.4 + loss * 2, 0.4, 1.0), agent.now(), lifetime);
                }
                health = now;
                return objective.tick(agent);
            }

            @Override public void stop(Observatory.Agent agent) {
                health = Double.NaN;
                objective.stop(agent);
            }
        };
    }

    // ---------------------------------------------------------------- long-range travel

    /**
     * Long-range travel settings (since 2.3.0-dev, prototype).
     *
     * @param direct horizontal distance under which the driver goes straight to the goal (at most 48)
     * @param margin chunks on each side of the straight corridor that the region map covers
     * @param maxReplans failed stretches tolerated before giving up
     * @param blockTicks how long a failed stretch is avoided
     * @param planLimit components the region plan may expand
     */
    public record Travel(double speed, int direct, int margin, int maxReplans, int blockTicks, int planLimit) {
        public static final Travel DEFAULT = new Travel(1.0, 24, 1, 6, 1_200, 2_048);

        public Travel {
            if (!Double.isFinite(speed) || speed <= 0 || speed > 4 || direct < 4 || direct > 48 || margin < 0
                    || margin > 4 || maxReplans < 0 || maxReplans > 64 || blockTicks < 1 || blockTicks > 72_000
                    || planLimit < 1 || planLimit > 65_536) {
                throw new IllegalArgumentException("Invalid travel settings");
            }
        }
    }

    /** Where a {@link Journey} stands. */
    public enum Leg { IDLE, PREPARING, LOCAL, ROUTED, ARRIVED, FAILED }

    /**
     * Travels to a goal that may be far beyond the driver's local planning range (since 2.3.0-dev,
     * prototype). Near the goal it moves there directly. Farther away it builds the {@link RegionMap}
     * corridor over several ticks, plans across regions, and gives the driver one intermediate cell at a
     * time; the driver still plans every stretch exactly. A stretch the driver cannot complete is blocked
     * in the map and the rest is replanned from where the agent stands. Stopping keeps the plan, so a
     * {@link Resumable} wrapper resumes the same journey; a new goal discards it. Unknown (unloaded)
     * terrain is never assumed passable: the journey fails instead.
     */
    public static final class Journey implements Cognition.Action<Observatory.Agent> {
        private static final int INNER_SPACING = 8;
        private final Function<Observatory.Agent, BlockPos> destination;
        private final RegionMap map;
        private final Travel settings;
        private BlockPos goal;
        private RegionMap.Plan plan;
        private int index;
        private int replans;
        private BlockPos target;
        private List<BlockPos> steps;
        private int step;
        private Leg leg = Leg.IDLE;
        private String reason = "";

        Journey(Function<Observatory.Agent, BlockPos> destination, RegionMap map, Travel settings) {
            this.destination = Objects.requireNonNull(destination);
            this.map = Objects.requireNonNull(map);
            this.settings = Objects.requireNonNull(settings);
        }

        public Leg leg() { return leg; }
        public int replans() { return replans; }
        /** Why the journey failed, empty otherwise. */
        public String reason() { return reason; }
        /** The current plan's cells, or an empty list. */
        public List<BlockPos> waypoints() { return plan == null ? List.of() : plan.waypoints(); }
        /** The waypoint the driver is heading for, or null. */
        public BlockPos target() { return target; }

        @Override public Cognition.Status tick(Observatory.Agent agent) {
            var wanted = destination.apply(agent);
            if (wanted == null) {
                return fail(agent, "no destination");
            }
            if (!wanted.equals(goal)) {
                goal = wanted.immutable();
                plan = null;
                replans = 0;
                target = null;
                steps = null;
            }
            var position = agent.mob().blockPosition();
            if (close(position, goal, 1.5)) {
                stop(agent);
                leg = Leg.ARRIVED;
                return Cognition.Status.SUCCESS;
            }
            var driver = agent.movement();
            long now = agent.now();
            if (horizontal(position, goal) <= settings.direct()) {
                leg = Leg.LOCAL;
                return follow(agent, goal, -1);
            }
            if (plan == null) {
                var body = driver.profile() != null ? driver.profile() : NavigationProfile.of(agent.mob());
                if (!Movement.Driver.sameBody(map.profile(), body)) {
                    return fail(agent, "the region map was built for another body");
                }
                var readiness = map.prepare(agent.level(), position, goal, settings.margin(), now);
                if (readiness == RegionMap.Readiness.TOO_LARGE) {
                    return fail(agent, "the corridor needs more regions than the map keeps");
                }
                if (readiness == RegionMap.Readiness.BUILDING) {
                    leg = Leg.PREPARING;
                    return Cognition.Status.RUNNING;
                }
                plan = map.plan(position, goal, now, settings.planLimit());
                if (plan == null) {
                    return fail(agent, "no route through loaded terrain is known");
                }
                index = 0;
                target = null;
                steps = null;
            }
            leg = Leg.ROUTED;
            var cells = plan.waypoints();
            while (index < cells.size() - 1 && close(position, cells.get(index), 1.5)) {
                index++;
                steps = null;
            }
            // Waypoints alternate: walk inside the current region to a crossing's exit (even index),
            // step over the border (odd index), and finally reach the goal. Inside a region the walk
            // follows the region's own cell path, so a bend around a wall becomes short local legs.
            var next = cells.get(index);
            if (index % 2 == 0 || index == cells.size() - 1) {
                if (steps == null) {
                    var walk = map.graph().inner(position, next, INNER_SPACING);
                    steps = walk == null ? List.of() : walk;
                    step = 0;
                }
                if (!steps.isEmpty()) {
                    while (step < steps.size() - 1 && close(position, steps.get(step), 1.5)) {
                        step++;
                    }
                    if (driver.state() == Movement.State.ARRIVED && steps.get(step).equals(target)
                            && step < steps.size() - 1) {
                        step++;
                    }
                    return follow(agent, steps.get(step), index);
                }
            }
            return follow(agent, next, index);
        }

        private Cognition.Status follow(Observatory.Agent agent, BlockPos next, int waypoint) {
            var driver = agent.movement();
            var state = driver.state();
            if (state == Movement.State.BLOCKED && next.equals(target)) {
                if (++replans > settings.maxReplans()) {
                    return fail(agent, "too many failed stretches");
                }
                if (waypoint >= 0 && plan != null && waypoint / 2 < plan.stretches().size()) {
                    map.block(plan.stretches().get(waypoint / 2), agent.now() + settings.blockTicks());
                }
                plan = null;
                target = null;
                steps = null;
                driver.stop();
                return Cognition.Status.RUNNING;
            }
            if (!next.equals(target) || state == Movement.State.IDLE || state == Movement.State.ARRIVED) {
                target = next;
                driver.moveTo(next, RouteSearch.Mode.GROUND, settings.speed());
            }
            return Cognition.Status.RUNNING;
        }

        private Cognition.Status fail(Observatory.Agent agent, String why) {
            stop(agent);
            leg = Leg.FAILED;
            reason = why;
            plan = null;
            return Cognition.Status.FAILURE;
        }

        @Override public void stop(Observatory.Agent agent) {
            if (target != null) {
                agent.movement().stop();
            }
            steps = null;
            target = null;
        }

        private static boolean close(BlockPos a, BlockPos b, double distance) {
            return horizontal(a, b) <= distance && Math.abs(a.getY() - b.getY()) <= 2;
        }

        private static double horizontal(BlockPos a, BlockPos b) {
            double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
            return Math.sqrt(dx * dx + dz * dz);
        }
    }

    /** A long-range {@link Journey} over a region map, which agents of the same body may share. */
    public static Journey travel(Function<Observatory.Agent, BlockPos> destination, RegionMap map, Travel settings) {
        return new Journey(destination, map, settings);
    }

    // ---------------------------------------------------------------- group positions

    /**
     * The position of {@code slot} out of {@code slots} on a circle of {@code radius} around a target
     * (since 2.3.0-dev). Slot 0 lies toward {@code reference} (for example the squad's leader), the
     * others are spread evenly, so members with distinct {@link Squad.Member#slot slots} surround or
     * flank the target without exchanging positions.
     */
    public static Vec3 ringPoint(Vec3 target, Vec3 reference, int slot, int slots, double radius) {
        if (slots < 1 || slot < 0 || slot >= slots || !Double.isFinite(radius) || radius <= 0) {
            throw new IllegalArgumentException("Invalid ring slot");
        }
        double base = Math.atan2(reference.z - target.z, reference.x - target.x);
        if (!Double.isFinite(base)) {
            base = 0;
        }
        double angle = base + 2 * Math.PI * slot / slots;
        return new Vec3(target.x + Math.cos(angle) * radius, target.y, target.z + Math.sin(angle) * radius);
    }

    /** Shapes for {@link #formationPoint} (since 2.3.0-dev). */
    public enum Formation { LINE, COLUMN, WEDGE }

    /**
     * Where member {@code slot} (1 and up; 0 is the leader's own place) stands in a formation behind or
     * beside a leader moving along {@code heading}, {@code spacing} blocks apart (since 2.3.0-dev).
     * Opt-in: nothing uses formations unless the consumer moves members to these points.
     */
    public static Vec3 formationPoint(Vec3 leader, Vec3 heading, int slot, double spacing, Formation shape) {
        Objects.requireNonNull(shape);
        if (slot < 0 || slot > 64 || !Double.isFinite(spacing) || spacing <= 0) {
            throw new IllegalArgumentException("Invalid formation slot");
        }
        var flat = new Vec3(heading.x, 0, heading.z);
        var forward = flat.lengthSqr() < 1e-6 ? new Vec3(0, 0, 1) : flat.normalize();
        var right = new Vec3(-forward.z, 0, forward.x);
        if (slot == 0) {
            return leader;
        }
        int rank = (slot + 1) / 2;
        double side = slot % 2 == 1 ? 1 : -1;
        return switch (shape) {
            case LINE -> leader.add(right.scale(side * rank * spacing));
            case COLUMN -> leader.subtract(forward.scale(slot * spacing));
            case WEDGE -> leader.add(right.scale(side * rank * spacing)).subtract(forward.scale(rank * spacing));
        };
    }

    /**
     * Regroups with the squad (since 2.3.0-dev): moves to the leader's rally point when one is set,
     * otherwise to the leader. SUCCESS within {@code radius}; FAILURE without a leader or when this
     * member is the leader and no rally point is set.
     */
    public static Cognition.Action<Observatory.Agent> regroup(Squad.Member member, double speed, double radius) {
        Objects.requireNonNull(member);
        if (!Double.isFinite(speed) || speed <= 0 || speed > 4 || !Double.isFinite(radius) || radius < 1) {
            throw new IllegalArgumentException("Invalid regroup settings");
        }
        return new Cognition.Action<>() {
            private BlockPos goal;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                var rally = member.rally(agent.now());
                Vec3 point = rally != null ? Vec3.atBottomCenterOf(rally)
                        : member.isLeader() ? null : member.leaderPosition();
                if (point == null || !member.active()) {
                    stop(agent);
                    return Cognition.Status.FAILURE;
                }
                if (horizontal(agent.mob().position(), point) <= radius) {
                    stop(agent);
                    return Cognition.Status.SUCCESS;
                }
                var next = block(point);
                var state = agent.movement().state();
                if (goal == null || !goal.closerThan(next, 2.5) || state == Movement.State.IDLE
                        || state == Movement.State.ARRIVED || state == Movement.State.BLOCKED) {
                    goal = next;
                    agent.movement().moveTo(goal, mode(agent), speed);
                }
                return Cognition.Status.RUNNING;
            }

            @Override public void stop(Observatory.Agent agent) {
                if (goal != null) agent.movement().stop();
                goal = null;
            }
        };
    }

    // ---------------------------------------------------------------- trails

    /**
     * Wraps an objective so the agent leaves itself a temporary trail (since 2.3.0-dev): every
     * {@code interval} ticks of decisions it remembers where it stands as {@link SpatialMemory.Kind#VISITED}
     * (source PERCEIVED) for {@code lifetime} ticks. {@link SpatialMemory#clusters} over VISITED then
     * shows the creature's own territory and usual paths, built only from where it has been.
     * A creature that stays put reinforces one entry; one that walks leaves a point every few blocks.
     */
    public static Cognition.Action<Observatory.Agent> trail(Cognition.Action<Observatory.Agent> objective, int interval,
                                                           int lifetime) {
        Objects.requireNonNull(objective);
        if (interval < 1 || interval > 1_200 || lifetime < 1 || lifetime > SpatialMemory.MAX_LIFETIME) {
            throw new IllegalArgumentException("Invalid trail settings");
        }
        return new Cognition.Action<>() {
            private long next = Long.MIN_VALUE;
            private BlockPos anchor;
            private Object anchorDimension;

            @Override public Cognition.Status tick(Observatory.Agent agent) {
                long now = agent.now();
                if (now >= next) {
                    next = now + interval;
                    // Stay on the last trail point while within its merge radius, so a walking creature
                    // leaves a chain of points instead of dragging one entry along its path.
                    var dimension = agent.level().dimension();
                    var pos = agent.mob().blockPosition();
                    if (anchor == null || dimension != anchorDimension || anchor.distManhattan(pos) > 2) {
                        anchor = pos;
                        anchorDimension = dimension;
                    }
                    agent.memory().remember(SpatialMemory.Kind.VISITED, dimension, anchor,
                            SpatialMemory.Source.PERCEIVED, 0.5, now, lifetime);
                }
                return objective.tick(agent);
            }

            @Override public void stop(Observatory.Agent agent) {
                objective.stop(agent);
            }
        };
    }
}
