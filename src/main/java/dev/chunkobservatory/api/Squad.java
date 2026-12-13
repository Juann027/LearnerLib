package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Opt-in coordination board for agents of one group in one dimension (since 2.2.0).
 *
 * <p>Every structure is bounded: at most 16 sightings, 32 reservations, 8 roles and 8 shared routes
 * are retained, and each call scans only those. A member receives a sighting only while it is
 * within the board's range of the member that reported it, so information does not travel across
 * the world for free. Entries expire. Nothing here touches the world, and boards are confined to
 * the owning server thread. Obtain a member handle with {@link Observatory.Agent#squad}.
 */
public final class Squad {
    /** What members exchange: nothing, sightings only, or sightings plus reservations, roles and routes. */
    public enum Sharing { NONE, SIGHTINGS, FULL }

    /**
     * @param range      blocks between reporter and receiver for a sighting to be delivered, 1 to 128
     * @param maxMembers members accepted, 1 to 64; further joins are refused
     * @param sharing    sharing policy
     */
    public record Settings(int range, int maxMembers, Sharing sharing) {
        public static final Settings DEFAULT = new Settings(32, 16, Sharing.FULL);

        public Settings {
            Objects.requireNonNull(sharing);
            if (range < 1 || range > 128 || maxMembers < 1 || maxMembers > 64) {
                throw new IllegalArgumentException("Invalid squad settings");
            }
        }
    }

    /**
     * How members reuse each other's routes under {@link Sharing#FULL} (since 2.2.0). {@code EXACT_SHARED}
     * (the default) reuses a route that starts next to the member and ends on its exact goal.
     * {@code TRUNK_SHARED} is experimental: it also reuses the middle of a route that passes next to
     * the member and ends near its goal; the member walks that trunk, then searches the short rest
     * alone; at most two members join one route this way. {@code INDEPENDENT} shares no routes. Every
     * reused waypoint is revalidated against the
     * receiving body, which falls back to its own search when one fails.
     */
    public enum RouteSharing { INDEPENDENT, EXACT_SHARED, TRUNK_SHARED }

    /** Message counters, to verify that coordination stays bounded. */
    public record Traffic(long shared, long delivered, long reservations, long conflicts, long routesShared, long routesReused) {}

    static final int SIGHTINGS = 16;
    static final int RESERVATIONS = 32;
    static final int ROLES = 8;
    static final int ROUTES = 8;

    private record Sighting(Evidence.Estimate estimate, UUID reporter, Vec3 from, long tick, int lifetime) {}
    private record Reservation(BlockPos pos, int radius, UUID owner, long until) {}
    private record Claim(UUID owner, long until) {}
    /** {@code trunkUses[0]} counts members that joined this route as a trunk. */
    private record Route(BlockPos start, BlockPos goal, List<BlockPos> nodes, long tick, int[] trunkUses) {}

    private Settings settings;
    private final LinkedHashMap<UUID, Member> members = new LinkedHashMap<>();
    private final ArrayList<Sighting> sightings = new ArrayList<>();
    private final ArrayList<Reservation> reservations = new ArrayList<>();
    private final HashMap<String, ArrayList<Claim>> roles = new HashMap<>();
    private final ArrayList<Route> routes = new ArrayList<>();
    private long shared, delivered, reserved, conflicts, routesShared, routesReused, trunksReused;
    private RouteSharing routeSharing = RouteSharing.EXACT_SHARED;
    /** Blocks between a member and a route node it may join, and between a route's end and the member's goal. */
    static final int TRUNK_JOIN = 3, TRUNK_GOAL = 8, TRUNK_MIN = 4;
    /** Members that may join one route as a trunk: more would walk one line in single file. */
    static final int TRUNK_USES = 2;

    public Squad(Settings settings) {
        this.settings = Objects.requireNonNull(settings);
    }

    public Settings settings() {
        return settings;
    }

    public void settings(Settings settings) {
        this.settings = Objects.requireNonNull(settings);
        while (members.size() > settings.maxMembers()) {
            members.pollLastEntry().getValue().active = false;
        }
    }

    public int members() {
        return members.size();
    }

    public RouteSharing routeSharing() {
        return routeSharing;
    }

    /** Sets how members reuse routes; existing entries stay and are read under the new mode (since 2.2.0). */
    public void routeSharing(RouteSharing routeSharing) {
        this.routeSharing = Objects.requireNonNull(routeSharing);
    }

    /** Routes reused as a partial trunk under {@link RouteSharing#TRUNK_SHARED}, also counted in {@code routesReused}. */
    public long trunksReused() {
        return trunksReused;
    }

    public Traffic traffic() {
        return new Traffic(shared, delivered, reserved, conflicts, routesShared, routesReused);
    }

    /** Joins, or returns the existing handle. Returns null when the squad is full. */
    public Member join(UUID id, Supplier<Vec3> position) {
        var existing = members.get(id);
        if (existing != null) {
            return existing;
        }
        if (members.size() >= settings.maxMembers()) {
            return null;
        }
        var member = new Member(id, Objects.requireNonNull(position));
        members.put(id, member);
        return member;
    }

    public boolean isEmpty() {
        return members.isEmpty();
    }

    private void expire(long now) {
        sightings.removeIf(item -> now - item.tick() >= item.lifetime() || now < item.tick());
        reservations.removeIf(item -> now >= item.until());
        roles.values().forEach(list -> list.removeIf(claim -> now >= claim.until()));
        roles.values().removeIf(List::isEmpty);
        routes.removeIf(route -> now - route.tick() > 200);
    }

    /** A member's view of the board. Calls are ignored once the member has left. */
    public final class Member implements Movement.RouteShare {
        private final UUID id;
        private final Supplier<Vec3> position;
        private boolean active = true;

        private Member(UUID id, Supplier<Vec3> position) {
            this.id = id;
            this.position = position;
        }

        public UUID id() {
            return id;
        }

        public boolean active() {
            return active;
        }

        public Squad squad() {
            return Squad.this;
        }

        /** Reports a belief to the group. Only one sighting per subject is kept: the newest. */
        public void share(Evidence.Estimate estimate, long now, int lifetime) {
            Objects.requireNonNull(estimate);
            if (!active || settings.sharing() == Sharing.NONE || lifetime < 1 || lifetime > 1200) {
                return;
            }
            expire(now);
            shared++;
            sightings.removeIf(item -> item.estimate().subject().equals(estimate.subject()) && item.tick() <= now);
            if (sightings.size() >= SIGHTINGS) {
                sightings.removeFirst();
            }
            sightings.add(new Sighting(estimate, id, position.get(), now, lifetime));
        }

        /**
         * Sightings reported by other members within range of this member, as SHARED observations
         * with confidence scaled to 80% and decaying over the sighting's lifetime.
         */
        public List<Evidence.Observation> received(long now) {
            if (!active || settings.sharing() == Sharing.NONE) {
                return List.of();
            }
            expire(now);
            var here = position.get();
            double range = settings.range() * (double) settings.range();
            var result = new ArrayList<Evidence.Observation>();
            for (var item : sightings) {
                if (item.reporter().equals(id) || item.from().distanceToSqr(here) > range) {
                    continue;
                }
                double certainty = item.estimate().confidence() * 0.8;
                if (certainty <= 0) {
                    continue;
                }
                result.add(new Evidence.Observation(item.estimate().subject(), Evidence.Sense.SHARED,
                        item.estimate().observed(), Vec3.ZERO, item.tick(), item.lifetime(), Math.min(1, certainty)));
                delivered++;
            }
            return result;
        }

        /**
         * Reserves a tactical position for this member. Fails when another member holds a
         * reservation within the combined radii. A member holds at most one reservation.
         */
        public boolean reserve(BlockPos pos, int radius, long now, int ticks) {
            if (!active || settings.sharing() != Sharing.FULL || radius < 0 || radius > 16 || ticks < 1 || ticks > 1200) {
                return false;
            }
            expire(now);
            for (var item : reservations) {
                if (!item.owner().equals(id) && item.pos().distManhattan(pos) <= item.radius() + radius) {
                    conflicts++;
                    return false;
                }
            }
            release();
            if (reservations.size() >= RESERVATIONS) {
                return false;
            }
            reservations.add(new Reservation(pos.immutable(), radius, id, now + ticks));
            reserved++;
            return true;
        }

        /** Whether another member reserved a position within the radius. */
        public boolean reservedByOther(BlockPos pos, int radius, long now) {
            expire(now);
            for (var item : reservations) {
                if (!item.owner().equals(id) && item.pos().distManhattan(pos) <= item.radius() + radius) {
                    return true;
                }
            }
            return false;
        }

        public void release() {
            reservations.removeIf(item -> item.owner().equals(id));
        }

        /**
         * Claims one of at most {@code max} slots of a role, such as "flanker", for some ticks.
         * Renews an existing claim. Fails when the role is full or the role table is full.
         */
        public boolean claim(String role, int max, long now, int ticks) {
            Objects.requireNonNull(role);
            if (!active || settings.sharing() != Sharing.FULL || max < 1 || max > 64 || ticks < 1 || ticks > 1200) {
                return false;
            }
            expire(now);
            var claims = roles.get(role);
            if (claims == null) {
                if (roles.size() >= ROLES) {
                    return false;
                }
                claims = new ArrayList<>();
                roles.put(role, claims);
            }
            claims.removeIf(claim -> claim.owner().equals(id));
            if (claims.size() >= max) {
                if (claims.isEmpty()) {
                    roles.remove(role);
                }
                return false;
            }
            claims.add(new Claim(id, now + ticks));
            return true;
        }

        public boolean holds(String role, long now) {
            expire(now);
            var claims = roles.get(role);
            return claims != null && claims.stream().anyMatch(claim -> claim.owner().equals(id));
        }

        public void unclaim(String role) {
            var claims = roles.get(role);
            if (claims != null) {
                claims.removeIf(claim -> claim.owner().equals(id));
            }
        }

        @Override public List<BlockPos> find(BlockPos start, BlockPos goal, long now) {
            if (!active || settings.sharing() != Sharing.FULL || routeSharing == RouteSharing.INDEPENDENT) {
                return null;
            }
            expire(now);
            for (var route : routes) {
                if (route.goal().equals(goal) && route.start().getY() == start.getY()
                        && Math.abs(route.start().getX() - start.getX()) <= 1
                        && Math.abs(route.start().getZ() - start.getZ()) <= 1) {
                    routesReused++;
                    return route.nodes();
                }
            }
            if (routeSharing != RouteSharing.TRUNK_SHARED) {
                return null;
            }
            List<BlockPos> best = null;
            Route source = null;
            for (var route : routes) {
                if (route.trunkUses()[0] >= TRUNK_USES) {
                    continue;
                }
                var trunk = trunk(route.nodes(), start, goal);
                if (trunk != null && (best == null || trunk.size() > best.size())) {
                    best = trunk;
                    source = route;
                }
            }
            if (best != null) {
                source.trunkUses()[0]++;
                routesReused++;
                trunksReused++;
            }
            return best;
        }

        /**
         * The part of {@code nodes} from the node next to {@code start} to the node nearest
         * {@code goal}, or null when the route does not pass next to the start, does not end near the
         * goal or would not bring the member clearly closer.
         */
        private static List<BlockPos> trunk(List<BlockPos> nodes, BlockPos start, BlockPos goal) {
            var end = nodes.getLast();
            if (Math.abs(end.getY() - goal.getY()) > 1 || chebyshev(end, goal) > TRUNK_GOAL) {
                return null;
            }
            int join = -1, joinDistance = Integer.MAX_VALUE;
            for (int i = 0; i < nodes.size(); i++) {
                var node = nodes.get(i);
                int d = chebyshev(node, start);
                if (node.getY() == start.getY() && d <= TRUNK_JOIN && d <= joinDistance) {
                    join = i;
                    joinDistance = d;
                }
            }
            if (join < 0) {
                return null;
            }
            int exit = -1, exitDistance = Integer.MAX_VALUE;
            for (int i = join; i < nodes.size(); i++) {
                int d = chebyshev(nodes.get(i), goal);
                if (d <= exitDistance) {
                    exit = i;
                    exitDistance = d;
                }
            }
            if (exit - join + 1 < TRUNK_MIN || exitDistance + TRUNK_MIN > chebyshev(start, goal)) {
                return null;
            }
            return nodes.subList(join, exit + 1);
        }

        private static int chebyshev(BlockPos a, BlockPos b) {
            return Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getZ() - b.getZ()));
        }

        @Override public void offer(BlockPos start, BlockPos goal, List<BlockPos> path, long now) {
            if (!active || settings.sharing() != Sharing.FULL || routeSharing == RouteSharing.INDEPENDENT
                    || path.isEmpty() || path.size() > 512) {
                return;
            }
            expire(now);
            routes.removeIf(route -> route.goal().equals(goal) && route.start().equals(start));
            if (routes.size() >= ROUTES) {
                routes.removeFirst();
            }
            routes.add(new Route(start.immutable(), goal.immutable(), List.copyOf(path), now, new int[1]));
            routesShared++;
        }

        /** Leaves the squad and drops this member's reservations and claims. */
        public void leave() {
            if (!active) {
                return;
            }
            active = false;
            release();
            roles.values().forEach(list -> list.removeIf(claim -> claim.owner().equals(id)));
            members.remove(id);
        }
    }
}
