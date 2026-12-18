package dev.chunkobservatory.api;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Permission for a {@link Movement.Driver} to change terrain on its way to a goal (since 2.4.0-dev).
 *
 * <p>Off by default: a driver changes no block until a mod passes an access to
 * {@link Movement.Driver#terrain(TerrainAccess)}. The driver first plans as before; only when no walking
 * route exists does it search for one that breaks, digs or places a few blocks, and then performs those
 * changes as it reaches them. Every change is checked again when it is made, in this order: the
 * server-wide switch and limits ({@link #limits(Limits)}), the {@code mobGriefing} rule, loaded chunks,
 * world border and build height, blocks that are never changed (unbreakable blocks, every block with a
 * block entity such as chests and furnaces, the {@code chunkobservatory:never_modify} tag), fluids next to
 * the block and falling blocks above it, the access's own permission, every registered {@link Guard}, and
 * the NeoForge break or place event. A refusal turns terrain changes off for that driver for 200 ticks and
 * is reported by {@link Movement.Driver#terrainRefusal()}.
 *
 * <p>Only bodies one block wide and at most three blocks tall change terrain (zombies, skeletons,
 * villagers, endermen); other bodies plan as if no access were set.
 *
 * <p>All predicates run on the server thread, also while planning, and must be cheap and must not touch
 * the world.
 */
public final class TerrainAccess {
    /** Most changes one planned route may contain. */
    public static final int MAX_CHANGES = 32;

    /** What a change does. */
    public enum Change { BREAK, PLACE }

    /** Why the last change was refused; NONE after a change succeeds. */
    public enum Refusal { NONE, DISABLED, GRIEFING, FORBIDDEN, UNSAFE, PERMISSION, GUARD, EVENT, NO_MATERIAL }

    /**
     * A server-wide veto, for protection mods and servers (claims, spawn protection, arenas). Runs on the
     * server thread just before each change and must not change the world.
     */
    @FunctionalInterface
    public interface Guard {
        boolean allows(ServerLevel level, Mob mob, BlockPos pos, Change change);
    }

    /**
     * Where placed blocks come from. {@link #peek} is asked while planning and again just before placing;
     * {@link #take} is called once for each block placed, after every check passed.
     */
    public interface BlockSupply {
        /** The block that would be placed now, or null when nothing is left. */
        BlockState peek(Mob mob);

        /** Uses one block; false when it is no longer available, and then nothing is placed. */
        boolean take(Mob mob);

        /**
         * An endless supply of one block. Use it only when the mod means its mob to have unlimited
         * material, as a boss in a built arena might.
         */
        static BlockSupply infinite(BlockState state) {
            Objects.requireNonNull(state);
            return new BlockSupply() {
                @Override public BlockState peek(Mob mob) { return state; }
                @Override public boolean take(Mob mob) { return true; }
            };
        }

        /** {@code count} blocks of one kind, shared by every mob that uses this supply. */
        static BlockSupply counted(BlockState state, int count) {
            Objects.requireNonNull(state);
            if (count < 0) {
                throw new IllegalArgumentException("Invalid block count");
            }
            return new BlockSupply() {
                private int left = count;
                @Override public BlockState peek(Mob mob) { return left > 0 ? state : null; }
                @Override public boolean take(Mob mob) {
                    if (left <= 0) return false;
                    left--;
                    return true;
                }
            };
        }
    }

    /**
     * Server-wide limits. {@code enabled} false refuses every change; {@code changesPerTick} caps the
     * changes in one level per server tick, and {@code agentCooldownTicks} is the shortest gap between two
     * changes by one mob.
     */
    public record Limits(boolean enabled, int changesPerTick, int agentCooldownTicks) {
        public static final Limits DEFAULT = new Limits(true, 8, 10);

        public Limits {
            if (changesPerTick < 1 || changesPerTick > 256 || agentCooldownTicks < 0 || agentCooldownTicks > 1200) {
                throw new IllegalArgumentException("Invalid terrain limits");
            }
        }
    }

    private static final List<Guard> GUARDS = new CopyOnWriteArrayList<>();
    private static volatile Limits limits = Limits.DEFAULT;

    final Predicate<BlockState> breakable;
    final boolean digging;
    final BlockSupply supply;
    final BiPredicate<Mob, BlockPos> permission;
    final boolean drops;
    final double speed;
    final int maxChanges;

    private TerrainAccess(Predicate<BlockState> breakable, boolean digging, BlockSupply supply,
                          BiPredicate<Mob, BlockPos> permission, boolean drops, double speed, int maxChanges) {
        if (!Double.isFinite(speed) || speed < 0.05 || speed > 20 || maxChanges < 1 || maxChanges > MAX_CHANGES) {
            throw new IllegalArgumentException("Invalid terrain access");
        }
        this.breakable = breakable;
        this.digging = digging;
        this.supply = supply;
        this.permission = Objects.requireNonNull(permission);
        this.drops = drops;
        this.speed = speed;
        this.maxChanges = maxChanges;
    }

    /**
     * Breaks blocks in the way that {@code breakable} accepts, dropping their items. Breaking a block takes
     * {@code hardness × 20 / speed} ticks (30 for stone at speed 1).
     */
    public static TerrainAccess breaking(Predicate<BlockState> breakable) {
        return new TerrainAccess(Objects.requireNonNull(breakable), false, null, (mob, pos) -> true, true, 1, 8);
    }

    /** Places blocks from {@code supply} to bridge gaps, build steps and pillar up; breaks nothing. */
    public static TerrainAccess placing(BlockSupply supply) {
        return new TerrainAccess(null, false, Objects.requireNonNull(supply), (mob, pos) -> true, true, 1, 8);
    }

    /** Also digs straight down through breakable blocks, only onto solid ground. Needs breaking. */
    public TerrainAccess withDigging(boolean digging) {
        if (digging && breakable == null) {
            throw new IllegalStateException("Digging needs breaking");
        }
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, maxChanges);
    }

    /** Adds or, with null, removes block placing. */
    public TerrainAccess withPlacing(BlockSupply supply) {
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, maxChanges);
    }

    /** Adds or, with null, removes block breaking (and digging). */
    public TerrainAccess withBreaking(Predicate<BlockState> breakable) {
        return new TerrainAccess(breakable, breakable != null && digging, supply, permission, drops, speed, maxChanges);
    }

    /** The mod's own check for each position, while planning and before each change. */
    public TerrainAccess withPermission(BiPredicate<Mob, BlockPos> permission) {
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, maxChanges);
    }

    /** Whether broken blocks drop their items (default true). */
    public TerrainAccess withDrops(boolean drops) {
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, maxChanges);
    }

    /** Breaking speed multiplier, 0.05 to 20 (default 1). */
    public TerrainAccess withSpeed(double speed) {
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, maxChanges);
    }

    /** Most changes in one planned route, 1 to {@link #MAX_CHANGES} (default 8). */
    public TerrainAccess withMaxChanges(int changes) {
        return new TerrainAccess(breakable, digging, supply, permission, drops, speed, changes);
    }

    public boolean breaks() {
        return breakable != null;
    }

    public boolean digs() {
        return digging;
    }

    public boolean places() {
        return supply != null;
    }

    public int maxChanges() {
        return maxChanges;
    }

    /** Registers a server-wide guard; it applies to every driver until removed. */
    public static void addGuard(Guard guard) {
        GUARDS.add(Objects.requireNonNull(guard));
    }

    public static void removeGuard(Guard guard) {
        GUARDS.remove(guard);
    }

    static List<Guard> guards() {
        return GUARDS;
    }

    /** Replaces the server-wide limits; the mod's config applies its values when a server starts. */
    public static void limits(Limits value) {
        limits = Objects.requireNonNull(value);
    }

    public static Limits limits() {
        return limits;
    }
}
