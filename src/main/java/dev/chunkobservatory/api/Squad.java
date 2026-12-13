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
 * <p>Every structure is bounded: at most 16 sightings, 32 reservations, 8 roles, 8 shared routes,
 * 16 calls for help and one rally point are retained, and each call scans only those. A member receives a sighting only while it is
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
     * (the default, unchanged behaviour) reuses a route that starts next to the member and ends on its
     * exact goal; every reused waypoint is revalidated against the receiving body, which falls back to
     * its own search when one fails. {@code INDEPENDENT} shares no routes: each member plans alone.
     */
    public enum RouteSharing { INDEPENDENT, EXACT_SHARED }

    /** Message counters, to verify that coordination stays bounded. */
    /** A member's call for help as another member sees it (since 2.3.0-dev). */
    public record Call(UUID from, Vec3 where, UUID threat, double urgency, long tick) {}

    public record Traffic(long shared, long delivered, long reservations, long conflicts, long routesShared, long routesReused) {}

    static final int SIGHTINGS = 16;
    static final int RESERVATIONS = 32;
    static final int ROLES = 8;
    static final int ROUTES = 8;
    static final int DISTRESS = 16;

    private record Sighting(Evidence.Estimate estimate, UUID reporter, Vec3 from, long tick, int lifetime) {}
    private record Reservation(BlockPos pos, int radius, UUID owner, long until) {}
    private record Claim(UUID owner, long until, int slot) {}
    private record Rally(BlockPos pos, long until) {}
    private record Distress(UUID from, Vec3 where, UUID threat, double severity, long tick, int lifetime) {}
    private record Route(BlockPos start, BlockPos goal, List<BlockPos> nodes, long tick) {}

    private Settings settings;
    private final LinkedHashMap<UUID, Member> members = new LinkedHashMap<>();
    private final ArrayList<Sighting> sightings = new ArrayList<>();
    private final ArrayList<Reservation> reservations = new ArrayList<>();
    private final HashMap<String, ArrayList<Claim>> roles = new HashMap<>();
    private final ArrayList<Route> routes = new ArrayList<>();
    private final ArrayList<Distress> distress = new ArrayList<>();
    private Rally rally;
    private long shared, delivered, reserved, conflicts, routesShared, routesReused;
    private RouteSharing routeSharing = RouteSharing.EXACT_SHARED;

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

    /** Sets how members reuse routes; stored routes stay and are read under the new mode (since 2.2.0). */
    public void routeSharing(RouteSharing routeSharing) {
        this.routeSharing = Objects.requireNonNull(routeSharing);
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
        distress.removeIf(item -> now - item.tick() >= item.lifetime() || now < item.tick());
        if (rally != null && now >= rally.until()) {
            rally = null;
        }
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
            int previous = -1;
            for (var claim : claims) {
                if (claim.owner().equals(id)) {
                    previous = claim.slot();
                }
            }
            claims.removeIf(claim -> claim.owner().equals(id));
            if (claims.size() >= max) {
                if (claims.isEmpty()) {
                    roles.remove(role);
                }
                return false;
            }
            int kept = previous;
            int slot = kept >= 0 && kept < max && claims.stream().noneMatch(c -> c.slot() == kept) ? kept : -1;
            for (int candidate = 0; slot < 0 && candidate < max; candidate++) {
                int taken = candidate;
                if (claims.stream().noneMatch(c -> c.slot() == taken)) {
                    slot = candidate;
                }
            }
            claims.add(new Claim(id, now + ticks, slot));
            return true;
        }

        /**
         * This member's slot in a role, from 0 to the role's maximum minus one, or -1 without a claim
         * (since 2.3.0-dev). A member keeps its slot when it renews the claim, so positions derived from
         * slots, such as {@link Tactics#ringPoint}, stay stable; a freed slot goes to the next claimant.
         */
        public int slot(String role, long now) {
            expire(now);
            var claims = roles.get(role);
            if (claims != null) {
                for (var claim : claims) {
                    if (claim.owner().equals(id)) {
                        return claim.slot();
                    }
                }
            }
            return -1;
        }

        /**
         * The squad's leader (since 2.3.0-dev): the longest-serving active member. When it leaves, the
         * next one takes over at once, so leadership needs no messages and no election.
         */
        public UUID leader() {
            return members.isEmpty() ? null : members.firstEntry().getKey();
        }

        public boolean isLeader() {
            return active && id.equals(leader());
        }

        /** The leader's current position, or null. */
        public Vec3 leaderPosition() {
            var first = members.isEmpty() ? null : members.firstEntry().getValue();
            return first == null ? null : first.position.get();
        }

        /**
         * Sets the squad's rally point for some ticks (since 2.3.0-dev). Only the leader may set it, so
         * members never receive conflicting orders; null clears it, and so does the leader leaving.
         * Requires {@link Sharing#FULL}.
         */
        public boolean rally(BlockPos pos, long now, int ticks) {
            if (!isLeader() || settings.sharing() != Sharing.FULL || ticks < 1 || ticks > 6_000) {
                return false;
            }
            rally = pos == null ? null : new Rally(pos.immutable(), now + ticks);
            return true;
        }

        /** The current rally point, or null. */
        public BlockPos rally(long now) {
            if (!active || settings.sharing() != Sharing.FULL) {
                return null;
            }
            expire(now);
            return rally == null ? null : rally.pos();
        }

        /**
         * Calls for help (since 2.3.0-dev): this member is in trouble at {@code where}, optionally from a
         * known threat, with a severity in (0, 1]. A member keeps one call, its newest; the board keeps
         * at most 16. Requires {@link Sharing#FULL}.
         */
        public void distress(Vec3 where, UUID threat, double severity, long now, int lifetime) {
            Objects.requireNonNull(where);
            if (!active || settings.sharing() != Sharing.FULL || !Double.isFinite(severity) || severity <= 0
                    || severity > 1 || lifetime < 1 || lifetime > 1_200) {
                return;
            }
            expire(now);
            distress.removeIf(item -> item.from().equals(id));
            if (distress.size() >= DISTRESS) {
                distress.removeFirst();
            }
            distress.add(new Distress(id, where, threat, severity, now, lifetime));
        }

        /** Withdraws this member's call for help. */
        public void calm() {
            distress.removeIf(item -> item.from().equals(id));
        }

        /**
         * Other members' calls within the board's range of this member, most urgent first (severity
         * times the call's remaining fraction of its lifetime) (since 2.3.0-dev).
         */
        public List<Call> calls(long now) {
            if (!active || settings.sharing() != Sharing.FULL) {
                return List.of();
            }
            expire(now);
            var here = position.get();
            double range = settings.range() * (double) settings.range();
            var result = new ArrayList<Call>();
            for (var item : distress) {
                if (item.from().equals(id) || item.where().distanceToSqr(here) > range) {
                    continue;
                }
                double urgency = item.severity() * (1 - (now - item.tick()) / (double) item.lifetime());
                result.add(new Call(item.from(), item.where(), item.threat(), urgency, item.tick()));
            }
            result.sort((a, b) -> Double.compare(b.urgency(), a.urgency()));
            return result;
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
            return null;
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
            routes.add(new Route(start.immutable(), goal.immutable(), List.copyOf(path), now));
            routesShared++;
        }

        /** Leaves the squad and drops this member's reservations and claims. */
        public void leave() {
            if (!active) {
                return;
            }
            active = false;
            release();
            calm();
            roles.values().forEach(list -> list.removeIf(claim -> claim.owner().equals(id)));
            boolean leading = id.equals(leader());
            members.remove(id);
            if (leading) {
                rally = null;
            }
        }
    }
}
