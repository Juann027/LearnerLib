package dev.chunkobservatory.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

/**
 * Terrain-changing routes for {@link TerrainAccess} (since 2.4.0-dev): the block-grid search used when no
 * walking route exists, the per-move check that execution repeats against the current world, and the
 * server-wide ledger of limits and reservations.
 *
 * <p>The grid is deliberately simple: one column, feet at a block position, cardinal moves only. A cell is
 * open when it has no collision and no fluid, and support when its top face is sturdy. Only routes the
 * walking planner could not find come here, so the coarse model never replaces the precise one.
 */
final class TerrainWork {
    private TerrainWork() {}

    static final TagKey<Block> NEVER_MODIFY = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath("chunkobservatory", "never_modify"));
    static final int NODE_LIMIT = 2048;
    /** Changes the driver turns off for after a refusal, like refused doors. */
    static final int REFUSAL_TICKS = 200;
    private static final int WALK = 10;

    static long totalSearches, totalFound, totalBroken, totalPlaced, totalRefused;

    /** One move: where the feet end up, the blocks to break first, then the block to place, if any. */
    record Step(BlockPos target, List<BlockPos> breaks, BlockPos place, boolean pillar, int cost) {
        int changes() {
            return breaks.size() + (place == null ? 0 : 1);
        }
    }

    /** Changes already planned on the way to a node, newest first, so later moves see them. */
    record Mark(long pos, boolean placed, Mark next) {
        static Mark add(Mark marks, Step step) {
            for (var pos : step.breaks()) {
                marks = new Mark(pos.asLong(), false, marks);
            }
            return step.place() == null ? marks : new Mark(step.place().asLong(), true, marks);
        }
    }

    /** Body and access as the grid sees them. */
    static final class Rules {
        final TerrainModel.Volume volume;
        final TerrainAccess access;
        final Mob mob;
        final int height;
        final boolean jump;
        final int safeDrop;
        final BlockState material;
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        /** Planned changes the search treats as done; null when checking against the world alone. */
        Mark overlay;

        Rules(TerrainModel.Volume volume, TerrainAccess access, Mob mob, NavigationProfile body) {
            this.volume = volume;
            this.access = access;
            this.mob = mob;
            this.height = Math.max(1, (int) Math.ceil(body.height() - TerrainModel.EPSILON));
            this.jump = body.stepHeight() >= 1 || body.canJump() && body.jumpHeight() >= 1;
            this.safeDrop = Math.max(1, body.safeDrop());
            var placed = access.supply == null ? null : access.supply.peek(mob);
            this.material = placed != null && sturdy(placed, BlockPos.ZERO) ? placed : null;
        }

        /** Whether bodies of this shape change terrain at all. */
        static boolean supports(NavigationProfile body) {
            return body.width() <= 1.0 && body.height() <= 3;
        }

        BlockState state(int x, int y, int z) {
            if (y < volume.minY() || y >= volume.maxY() || !volume.available(x, z)) {
                return null;
            }
            cursor.set(x, y, z);
            if (overlay != null) {
                long key = cursor.asLong();
                for (var mark = overlay; mark != null; mark = mark.next()) {
                    if (mark.pos() == key) {
                        return mark.placed() ? material : Blocks.AIR.defaultBlockState();
                    }
                }
            }
            return volume.state(cursor);
        }

        boolean open(int x, int y, int z) {
            var state = state(x, y, z);
            return state != null && open(state, cursor);
        }

        boolean open(BlockState state, BlockPos pos) {
            return state.getFluidState().isEmpty() && !hazard(state)
                    && state.getCollisionShape(volume.getter(), pos).isEmpty();
        }

        boolean support(int x, int y, int z) {
            var state = state(x, y, z);
            return state != null && state.getFluidState().isEmpty() && !hazard(state) && sturdy(state, cursor);
        }

        private boolean sturdy(BlockState state, BlockPos pos) {
            return state.isFaceSturdy(volume.getter(), pos, Direction.UP);
        }

        /** Open now, or breakable; -1 when neither, else the break cost (0 when open). */
        int clearCost(int x, int y, int z) {
            var state = state(x, y, z);
            if (state == null) {
                return -1;
            }
            if (open(state, cursor)) {
                return 0;
            }
            return breakCost(state, x, y, z);
        }

        int breakCost(BlockState state, int x, int y, int z) {
            if (access.breakable == null || forbidden(state) || state.getBlock() instanceof DoorBlock
                    || !access.breakable.test(state)) {
                return -1;
            }
            float hardness = state.getDestroySpeed(volume.getter(), cursor.set(x, y, z));
            if (hardness < 0 || unsafeToBreak(x, y, z) || !access.permission.test(mob, new BlockPos(x, y, z))) {
                return -1;
            }
            return 20 + breakTicks(hardness, access.speed);
        }

        /** Fluid on any side, or a falling block above, would move once this block is gone. */
        boolean unsafeToBreak(int x, int y, int z) {
            for (var direction : Direction.values()) {
                var near = state(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ());
                if (near == null || !near.getFluidState().isEmpty()) {
                    return true;
                }
                if (direction == Direction.UP && near.getBlock() instanceof FallingBlock) {
                    return true;
                }
            }
            return false;
        }

        /** Whether a block could be placed here; the cell must be replaceable, dry and loaded. */
        boolean placeable(int x, int y, int z) {
            if (material == null) {
                return false;
            }
            var state = state(x, y, z);
            return state != null && state.canBeReplaced() && state.getFluidState().isEmpty()
                    && access.permission.test(mob, new BlockPos(x, y, z));
        }

        /**
         * The move from {@code from} to {@code to} against the world as it is now, or null when it is
         * impossible. Changes already made are not repeated.
         */
        Step move(BlockPos from, BlockPos to) {
            int x = from.getX(), y = from.getY(), z = from.getZ();
            int dx = to.getX() - x, dy = to.getY() - y, dz = to.getZ() - z;
            if (dx == 0 && dz == 0) {
                if (dy == 1) return pillar(x, y, z);
                if (dy < 0) {
                    var dig = dig(from);
                    return dig != null && dig.target().equals(to) ? dig : null;
                }
                return null;
            }
            if (Math.abs(dx) + Math.abs(dz) != 1) {
                return null;
            }
            if (dy == 0) return level(x, y, z, to.getX(), to.getZ());
            if (dy == 1) return up(x, y, z, to.getX(), to.getZ());
            if (dy < 0 && -dy <= safeDrop) return down(x, y, z, to.getX(), to.getZ(), -dy);
            return null;
        }

        private Step level(int x, int y, int z, int nx, int nz) {
            var breaks = new ArrayList<BlockPos>(height);
            int cost = WALK;
            for (int i = height - 1; i >= 0; i--) {
                int c = clearCost(nx, y + i, nz);
                if (c < 0) return null;
                if (c > 0) {
                    breaks.add(new BlockPos(nx, y + i, nz));
                    cost += c;
                }
            }
            BlockPos place = null;
            if (!support(nx, y - 1, nz)) {
                // A bridge: only over a gap that is not simply a short drop onto ground.
                if (!placeable(nx, y - 1, nz)) return null;
                place = new BlockPos(nx, y - 1, nz);
                cost += 30;
            }
            return new Step(new BlockPos(nx, y, nz), breaks, place, false, cost);
        }

        private Step up(int x, int y, int z, int nx, int nz) {
            if (!jump) return null;
            var breaks = new ArrayList<BlockPos>(height + 1);
            int cost = WALK * 2;
            int head = clearCost(x, y + height, z);
            if (head < 0) return null;
            if (head > 0) {
                breaks.add(new BlockPos(x, y + height, z));
                cost += head;
            }
            for (int i = height; i >= 1; i--) {
                int c = clearCost(nx, y + i, nz);
                if (c < 0) return null;
                if (c > 0) {
                    breaks.add(new BlockPos(nx, y + i, nz));
                    cost += c;
                }
            }
            BlockPos place = null;
            if (!support(nx, y, nz)) {
                if (!placeable(nx, y, nz) || !support(nx, y - 1, nz) && !support(x, y - 1, z)) return null;
                place = new BlockPos(nx, y, nz);
                cost += 30;
            }
            return new Step(new BlockPos(nx, y + 1, nz), breaks, place, false, cost);
        }

        private Step down(int x, int y, int z, int nx, int nz, int drop) {
            if (!support(nx, y - drop - 1, nz)) return null;
            var breaks = new ArrayList<BlockPos>(height + 1);
            int cost = WALK + WALK * drop;
            for (int i = height - 1; i >= -drop; i--) {
                int c = clearCost(nx, y + i, nz);
                if (c < 0 || c > 0 && drop > 1) return null; // Breaks only for a one-block step down.
                if (c > 0) {
                    breaks.add(new BlockPos(nx, y + i, nz));
                    cost += c;
                }
            }
            return new Step(new BlockPos(nx, y - drop, nz), breaks, null, false, cost);
        }

        private Step pillar(int x, int y, int z) {
            if (!jump || material == null) return null;
            var breaks = new ArrayList<BlockPos>(1);
            int cost = WALK * 2 + 40;
            int head = clearCost(x, y + height, z);
            if (head < 0) return null;
            if (head > 0) {
                breaks.add(new BlockPos(x, y + height, z));
                cost += head;
            }
            BlockPos place = null;
            if (!support(x, y, z)) {
                if (!placeable(x, y, z) || !support(x, y - 1, z)) return null;
                place = new BlockPos(x, y, z);
            }
            return new Step(new BlockPos(x, y + 1, z), breaks, place, true, cost);
        }

        /**
         * Breaks the block under the feet and lands on the first support below it, within the safe drop;
         * null when there is none, so a dig never opens a fall into a cave, fluid or unloaded terrain.
         */
        Step dig(BlockPos from) {
            int x = from.getX(), y = from.getY(), z = from.getZ();
            if (!access.digging) return null;
            var floor = state(x, y - 1, z);
            if (floor == null || open(floor, cursor)) {
                return null; // Not a dig: plain falls come through the side moves.
            }
            int c = breakCost(floor, x, y - 1, z);
            if (c < 0) return null;
            for (int drop = 1; drop <= safeDrop; drop++) {
                int below = y - drop - 1;
                if (support(x, below, z)) {
                    return new Step(new BlockPos(x, y - drop, z), List.of(new BlockPos(x, y - 1, z)), null, false,
                            WALK * drop + c + 10);
                }
                if (!open(x, below, z)) {
                    return null;
                }
            }
            return null;
        }
    }

    /** Ticks needed to break a block of this hardness: {@code hardness × 20 / speed}, at least one. */
    static int breakTicks(float hardness, double speed) {
        return Math.max(1, (int) Math.ceil(hardness * 20 / speed));
    }

    /** Blocks no access may ever change, whatever the mod's predicate says. */
    static boolean forbidden(BlockState state) {
        var block = state.getBlock();
        return state.hasBlockEntity() || tagged(state, NEVER_MODIFY) || block == Blocks.BEDROCK || block == Blocks.BARRIER
                || block == Blocks.COMMAND_BLOCK || block == Blocks.CHAIN_COMMAND_BLOCK
                || block == Blocks.REPEATING_COMMAND_BLOCK || block == Blocks.STRUCTURE_BLOCK
                || block == Blocks.STRUCTURE_VOID || block == Blocks.JIGSAW || block == Blocks.SPAWNER
                || block == Blocks.END_PORTAL_FRAME || block == Blocks.END_PORTAL || block == Blocks.NETHER_PORTAL
                || block == Blocks.REINFORCED_DEEPSLATE || block == Blocks.LIGHT;
    }

    /** Tag membership, false where tags are not bound (unit tests run without them). */
    static boolean tagged(BlockState state, TagKey<Block> tag) {
        try {
            return state.is(tag);
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    /** Blocks the grid treats as neither open nor support: they hurt or trap. */
    static boolean hazard(BlockState state) {
        var block = state.getBlock();
        return block instanceof net.minecraft.world.level.block.BaseFireBlock || block == Blocks.COBWEB || block == Blocks.SWEET_BERRY_BUSH
                || block == Blocks.POWDER_SNOW || block == Blocks.WITHER_ROSE || block == Blocks.MAGMA_BLOCK
                || block == Blocks.CACTUS || block == Blocks.LAVA || block == Blocks.CAMPFIRE
                || block == Blocks.SOUL_CAMPFIRE;
    }

    /**
     * Incremental A* over the block grid. Each unit of work expands one node. Positions are closed on first
     * expansion, so a cheaper route that needs more changes than the limit may be missed; the search is a
     * fallback, not an optimum.
     */
    static final class Search {
        enum Status { SEARCHING, FOUND, UNREACHABLE, LIMIT }

        private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        private final Rules rules;
        private final BlockPos goal;
        private final ToIntFunction<BlockPos> penalty;
        private final int limit;
        private final List<Node> nodes = new ArrayList<>();
        private final Map<Long, Node> best = new HashMap<>();
        private final PriorityQueue<Node> open = new PriorityQueue<>((a, b) ->
                a.f != b.f ? Integer.compare(a.f, b.f) : Integer.compare(a.order, b.order));
        private Node found;
        int expanded;

        private static final class Node {
            final BlockPos pos;
            final Node parent;
            final Step step;
            final int g, f, changes, order;
            final Mark marks;
            boolean closed;

            Node(BlockPos pos, Node parent, Step step, int g, int f, int changes, int order, Mark marks) {
                this.marks = marks;
                this.pos = pos;
                this.parent = parent;
                this.step = step;
                this.g = g;
                this.f = f;
                this.changes = changes;
                this.order = order;
            }
        }

        Search(Rules rules, BlockPos start, BlockPos goal, ToIntFunction<BlockPos> penalty, int limit) {
            this.rules = rules;
            this.goal = goal.immutable();
            this.penalty = penalty;
            this.limit = Math.min(limit, NODE_LIMIT);
            totalSearches++;
            push(start.immutable(), null, null, 0, 0);
        }

        private void push(BlockPos pos, Node parent, Step step, int g, int changes) {
            var key = pos.asLong();
            var known = best.get(key);
            if (known != null && (known.closed || known.g <= g)) {
                return;
            }
            var marks = step == null ? parent == null ? null : parent.marks : Mark.add(parent.marks, step);
            var node = new Node(pos, parent, step, g, g + heuristic(pos), changes, nodes.size(), marks);
            nodes.add(node);
            best.put(key, node);
            open.add(node);
        }

        private int heuristic(BlockPos pos) {
            return WALK * (Math.abs(pos.getX() - goal.getX()) + Math.abs(pos.getY() - goal.getY())
                    + Math.abs(pos.getZ() - goal.getZ()));
        }

        Status advance(int work) {
            if (found != null) {
                return Status.FOUND;
            }
            for (int i = 0; i < work; i++) {
                if (open.isEmpty()) {
                    return Status.UNREACHABLE;
                }
                if (nodes.size() >= limit) {
                    return Status.LIMIT;
                }
                var node = open.poll();
                if (node.closed || best.get(node.pos.asLong()) != node) {
                    continue;
                }
                node.closed = true;
                expanded++;
                if (node.pos.equals(goal)) {
                    found = node;
                    totalFound++;
                    return Status.FOUND;
                }
                expand(node);
            }
            return Status.SEARCHING;
        }

        private void expand(Node node) {
            rules.overlay = node.marks;
            try {
                expandFrom(node);
            } finally {
                rules.overlay = null;
            }
        }

        private void expandFrom(Node node) {
            var at = node.pos;
            for (var side : SIDES) {
                var to = at.offset(side[0], 0, side[1]);
                offer(node, rules.move(at, to));
                offer(node, rules.move(at, to.above()));
                for (int drop = 1; drop <= rules.safeDrop; drop++) {
                    if (drop > 1 && !rules.open(to.getX(), at.getY() - drop + 1, to.getZ())) {
                        break;
                    }
                    offer(node, rules.move(at, to.below(drop)));
                }
            }
            offer(node, rules.move(at, at.above()));
            offer(node, rules.dig(at));
        }

        private void offer(Node from, Step step) {
            if (step == null) {
                return;
            }
            int changes = from.changes + step.changes();
            if (changes > rules.access.maxChanges) {
                return;
            }
            int extra = penalty == null ? 0 : Math.clamp(penalty.applyAsInt(step.target()), 0, 64);
            push(step.target(), from, step, from.g + step.cost() + extra, changes);
        }

        /** The waypoints after the start, in order; empty unless found. */
        List<BlockPos> path() {
            if (found == null) {
                return List.of();
            }
            var out = new ArrayList<BlockPos>();
            for (var node = found; node.parent != null; node = node.parent) {
                out.add(node.pos);
            }
            java.util.Collections.reverse(out);
            return List.copyOf(out);
        }

        /** Changes the found route makes. */
        int changes() {
            return found == null ? 0 : found.changes;
        }
    }

    // --- Server-wide ledger: limits per level and tick, cooldown per mob, reservations per block. ---

    private static final Map<ServerLevel, long[]> SPENT = new java.util.WeakHashMap<>();
    private static final Map<ServerLevel, Map<Long, long[]>> RESERVED = new java.util.WeakHashMap<>();

    /** Whether one more change fits this level's budget for the current tick; counts it when it does. */
    static boolean spend(ServerLevel level) {
        long now = level.getGameTime();
        var spent = SPENT.computeIfAbsent(level, key -> new long[]{now, 0});
        if (spent[0] != now) {
            spent[0] = now;
            spent[1] = 0;
        }
        if (spent[1] >= TerrainAccess.limits().changesPerTick()) {
            return false;
        }
        spent[1]++;
        return true;
    }

    /** Claims a block for one mob for a while; false when another mob holds it. */
    static boolean reserve(ServerLevel level, BlockPos pos, Mob mob, int ticks) {
        long now = level.getGameTime();
        var map = RESERVED.computeIfAbsent(level, key -> new HashMap<>());
        if (map.size() > 512) {
            map.values().removeIf(entry -> entry[1] < now);
        }
        var held = map.get(pos.asLong());
        if (held != null && held[1] >= now && held[0] != mob.getId()) {
            return false;
        }
        map.put(pos.asLong(), new long[]{mob.getId(), now + ticks});
        return true;
    }

    static void release(ServerLevel level, BlockPos pos, Mob mob) {
        var map = RESERVED.get(level);
        if (map != null) {
            var held = map.get(pos.asLong());
            if (held != null && held[0] == mob.getId()) {
                map.remove(pos.asLong());
            }
        }
    }

    /** Drops every limit and reservation, as when a server stops. */
    static void reset() {
        SPENT.clear();
        RESERVED.clear();
    }

    /** Checks done just before a change, after the planning checks; NONE when it may go ahead. */
    static TerrainAccess.Refusal check(ServerLevel level, Mob mob, TerrainAccess access, BlockPos pos,
                                       TerrainAccess.Change change) {
        if (!TerrainAccess.limits().enabled()) {
            return TerrainAccess.Refusal.DISABLED;
        }
        if (!EventHooks.canEntityGrief(level, mob)) {
            return TerrainAccess.Refusal.GRIEFING;
        }
        if (!level.hasChunkAt(pos) || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return TerrainAccess.Refusal.UNSAFE;
        }
        var state = level.getBlockState(pos);
        if (change == TerrainAccess.Change.BREAK) {
            if (forbidden(state) || state.getBlock() instanceof DoorBlock || state.getDestroySpeed(level, pos) < 0
                    || access.breakable == null || !access.breakable.test(state)) {
                return TerrainAccess.Refusal.FORBIDDEN;
            }
            for (var direction : Direction.values()) {
                var near = pos.relative(direction);
                if (!level.hasChunkAt(near)) {
                    return TerrainAccess.Refusal.UNSAFE;
                }
                var other = level.getBlockState(near);
                if (!other.getFluidState().isEmpty()
                        || direction == Direction.UP && other.getBlock() instanceof FallingBlock) {
                    return TerrainAccess.Refusal.UNSAFE;
                }
            }
        } else if (!state.canBeReplaced() || !state.getFluidState().isEmpty()) {
            return TerrainAccess.Refusal.UNSAFE;
        }
        if (!access.permission.test(mob, pos)) {
            return TerrainAccess.Refusal.PERMISSION;
        }
        for (var guard : TerrainAccess.guards()) {
            if (!guard.allows(level, mob, pos, change)) {
                return TerrainAccess.Refusal.GUARD;
            }
        }
        return TerrainAccess.Refusal.NONE;
    }

    /** Breaks the block after every check; NONE when it was broken. */
    static TerrainAccess.Refusal breakBlock(ServerLevel level, Mob mob, TerrainAccess access, BlockPos pos) {
        var refusal = check(level, mob, access, pos, TerrainAccess.Change.BREAK);
        if (refusal != TerrainAccess.Refusal.NONE) {
            return refusal;
        }
        var state = level.getBlockState(pos);
        if (!EventHooks.onEntityDestroyBlock(mob, pos, state)) {
            return TerrainAccess.Refusal.EVENT;
        }
        level.destroyBlock(pos, access.drops, mob);
        totalBroken++;
        return TerrainAccess.Refusal.NONE;
    }

    /** Places one block from the access's supply after every check; NONE when it was placed. */
    static TerrainAccess.Refusal placeBlock(ServerLevel level, Mob mob, TerrainAccess access, BlockPos pos) {
        var refusal = check(level, mob, access, pos, TerrainAccess.Change.PLACE);
        if (refusal != TerrainAccess.Refusal.NONE) {
            return refusal;
        }
        var material = access.supply == null ? null : access.supply.peek(mob);
        if (material == null || !material.canSurvive(level, pos)) {
            return TerrainAccess.Refusal.NO_MATERIAL;
        }
        if (!level.isUnobstructed(material, pos, CollisionContext.empty())) {
            return TerrainAccess.Refusal.UNSAFE;
        }
        // As vanilla endermen do under NeoForge: ask before setting the block, with a snapshot of the cell.
        if (EventHooks.onBlockPlace(mob, BlockSnapshot.create(level.dimension(), level, pos), Direction.UP)) {
            return TerrainAccess.Refusal.EVENT;
        }
        if (!access.supply.take(mob)) {
            return TerrainAccess.Refusal.NO_MATERIAL;
        }
        level.setBlock(pos, material, Block.UPDATE_ALL);
        level.gameEvent(GameEvent.BLOCK_PLACE, pos, GameEvent.Context.of(mob, material));
        var sound = material.getSoundType(level, pos, mob);
        level.playSound(null, pos, sound.getPlaceSound(), net.minecraft.sounds.SoundSource.HOSTILE,
                (sound.getVolume() + 1) / 2, sound.getPitch() * 0.8f);
        totalPlaced++;
        return TerrainAccess.Refusal.NONE;
    }
}
