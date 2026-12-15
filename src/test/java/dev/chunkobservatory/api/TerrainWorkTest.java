package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

/** Terrain-changing routes on a block grid (since 2.4.0-dev). */
class TerrainWorkTest {
    static final NavigationProfile ZOMBIE = new NavigationProfile(0.6, 1.95, 0.6, TerrainModel.VANILLA_JUMP, true, 3, null);
    static final BlockState STONE = Blocks.STONE.defaultBlockState();
    static final BlockState DIRT = Blocks.DIRT.defaultBlockState();

    static TerrainAccess breakStone() {
        return TerrainAccess.breaking(state -> state.is(Blocks.STONE) || state.is(Blocks.DIRT));
    }

    static TerrainWork.Search search(TerrainModelTest.FakeVolume world, TerrainAccess access, BlockPos from, BlockPos to) {
        var search = new TerrainWork.Search(new TerrainWork.Rules(world, access, null, ZOMBIE), from, to, null,
                TerrainWork.NODE_LIMIT);
        var status = search.advance(TerrainWork.NODE_LIMIT + 1);
        return status == TerrainWork.Search.Status.FOUND ? search : null;
    }

    /** A one-cell room at (0,64,0), two blocks tall, walled with {@code wall} and roofed. */
    static TerrainModelTest.FakeVolume room(BlockState wall) {
        var world = new TerrainModelTest.FakeVolume();
        for (int y = 64; y <= 65; y++) {
            world.set(1, y, 0, wall).set(-1, y, 0, wall).set(0, y, 1, wall).set(0, y, -1, wall);
        }
        world.set(0, 66, 0, wall);
        return world;
    }

    @Test void breaksOutOfASealedRoom() {
        var found = search(room(STONE), breakStone(), new BlockPos(0, 64, 0), new BlockPos(5, 64, 0));
        assertNotNull(found);
        assertEquals(new BlockPos(5, 64, 0), found.path().getLast());
        assertEquals(2, found.changes());
    }

    @Test void respectsTheModsPredicate() {
        var access = TerrainAccess.breaking(state -> state.is(Blocks.DIRT));
        assertNull(search(room(STONE), access, new BlockPos(0, 64, 0), new BlockPos(5, 64, 0)));
        assertNotNull(search(room(DIRT), access, new BlockPos(0, 64, 0), new BlockPos(5, 64, 0)));
    }

    @Test void respectsThePermission() {
        var access = breakStone().withPermission((mob, pos) -> pos.getX() != 1);
        var found = search(room(STONE), access, new BlockPos(0, 64, 0), new BlockPos(5, 64, 0));
        assertNotNull(found); // Out through another wall.
        assertTrue(found.path().stream().noneMatch(p -> p.getX() == 1 && p.getZ() == 0 && p.getY() == 64));
    }

    @Test void neverBreaksForbiddenBlocks() {
        assertNull(search(room(Blocks.BEDROCK.defaultBlockState()), TerrainAccess.breaking(state -> true),
                new BlockPos(0, 64, 0), new BlockPos(5, 64, 0)));
        assertTrue(TerrainWork.forbidden(Blocks.CHEST.defaultBlockState()));
        assertTrue(TerrainWork.forbidden(Blocks.FURNACE.defaultBlockState()));
        assertTrue(TerrainWork.forbidden(Blocks.SPAWNER.defaultBlockState()));
        assertFalse(TerrainWork.forbidden(STONE));
    }

    @Test void leavesBlocksThatHoldBackWaterOrSand() {
        var world = room(STONE);
        // Every wall touches water or holds up sand, so nothing may be broken.
        world.set(2, 64, 0, Blocks.WATER.defaultBlockState()).set(2, 65, 0, Blocks.WATER.defaultBlockState());
        world.set(-2, 64, 0, Blocks.WATER.defaultBlockState()).set(-2, 65, 0, Blocks.WATER.defaultBlockState());
        world.set(0, 64, 2, Blocks.WATER.defaultBlockState()).set(0, 65, 2, Blocks.WATER.defaultBlockState());
        world.set(0, 64, -2, Blocks.WATER.defaultBlockState()).set(0, 65, -2, Blocks.WATER.defaultBlockState());
        world.set(0, 67, 0, Blocks.SAND.defaultBlockState());
        assertNull(search(world, breakStone(), new BlockPos(0, 64, 0), new BlockPos(5, 64, 0)));
    }

    @Test void keepsToTheChangeLimit() {
        var world = new TerrainModelTest.FakeVolume();
        world.minLoaded = -4;
        world.maxLoaded = 12;
        for (int x = 1; x <= 6; x++) {
            for (int z = -4; z <= 12; z++) {
                world.set(x, 64, z, STONE).set(x, 65, z, STONE).set(x, 66, z, STONE);
            }
        }
        var from = new BlockPos(0, 64, 0);
        var to = new BlockPos(7, 64, 0);
        // The cheapest way is a staircase over the wall: three breaks.
        assertNull(search(world, breakStone().withMaxChanges(2), from, to));
        var found = search(world, breakStone().withMaxChanges(3), from, to);
        assertNotNull(found);
        assertEquals(3, found.changes());
        assertEquals(to, found.path().getLast());
    }

    @Test void bridgesAGap() {
        var world = new TerrainModelTest.FakeVolume();
        for (int x = 1; x <= 3; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = 40; y <= 63; y++) {
                    world.set(x, y, z, Blocks.AIR.defaultBlockState());
                }
            }
        }
        var access = TerrainAccess.placing(TerrainAccess.BlockSupply.infinite(Blocks.COBBLESTONE.defaultBlockState()));
        var found = search(world, access, new BlockPos(0, 64, 0), new BlockPos(4, 64, 0));
        assertNotNull(found);
        assertEquals(3, found.changes());
        assertEquals(List.of(new BlockPos(1, 64, 0), new BlockPos(2, 64, 0), new BlockPos(3, 64, 0),
                new BlockPos(4, 64, 0)), found.path());
    }

    @Test void pillarsUpOntoALedge() {
        var world = new TerrainModelTest.FakeVolume();
        for (int z = -8; z <= 8; z++) {
            for (int y = 64; y <= 67; y++) {
                world.set(3, y, z, STONE).set(4, y, z, STONE);
            }
        }
        var access = TerrainAccess.placing(TerrainAccess.BlockSupply.infinite(Blocks.COBBLESTONE.defaultBlockState()));
        var found = search(world, access, new BlockPos(0, 64, 0), new BlockPos(4, 68, 0));
        assertNotNull(found);
        assertEquals(new BlockPos(4, 68, 0), found.path().getLast());
        assertTrue(found.changes() >= 3 && found.changes() <= 4, "changes " + found.changes());
    }

    @Test void digsDownOnlyOntoSolidGround() {
        var world = new TerrainModelTest.FakeVolume();
        var access = breakStone().withDigging(true);
        var found = search(world, access, new BlockPos(0, 64, 0), new BlockPos(0, 61, 0));
        assertNotNull(found);
        assertEquals(3, found.changes());
        var rules = new TerrainWork.Rules(world, access, null, ZOMBIE);
        // A shallow pocket under the floor: the dig lands on its bottom, within the safe drop.
        world.set(0, 59, 0, Blocks.AIR.defaultBlockState()).set(0, 58, 0, Blocks.AIR.defaultBlockState());
        assertEquals(new BlockPos(0, 58, 0), rules.dig(new BlockPos(0, 61, 0)).target());
        // A deep cave: digging into it would be a fall, so it is not planned.
        for (int y = 52; y <= 57; y++) world.set(0, y, 0, Blocks.AIR.defaultBlockState());
        assertNull(rules.dig(new BlockPos(0, 61, 0)));
        assertThrows(IllegalStateException.class,
                () -> TerrainAccess.placing(TerrainAccess.BlockSupply.infinite(STONE)).withDigging(true));
    }

    @Test void checksMovesAgainstTheCurrentWorld() {
        var world = room(STONE);
        var rules = new TerrainWork.Rules(world, breakStone(), null, ZOMBIE);
        var step = rules.move(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0));
        assertNotNull(step);
        assertEquals(2, step.breaks().size());
        world.set(1, 65, 0, Blocks.AIR.defaultBlockState());
        assertEquals(List.of(new BlockPos(1, 64, 0)), rules.move(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)).breaks());
        world.set(1, 65, 0, Blocks.OBSIDIAN.defaultBlockState());
        assertNull(rules.move(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
    }

    @Test void onlySmallBodiesChangeTerrain() {
        assertTrue(TerrainWork.Rules.supports(ZOMBIE));
        assertFalse(TerrainWork.Rules.supports(TerrainModelTest.SPIDER));
    }

    @Test void breakTimesFollowHardness() {
        assertEquals(30, TerrainWork.breakTicks(1.5f, 1));
        assertEquals(15, TerrainWork.breakTicks(1.5f, 2));
        assertEquals(1, TerrainWork.breakTicks(0, 1));
    }

    @Test void countedSupplyRunsOut() {
        var supply = TerrainAccess.BlockSupply.counted(STONE, 1);
        assertNotNull(supply.peek(null));
        assertTrue(supply.take(null));
        assertNull(supply.peek(null));
        assertFalse(supply.take(null));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAccess.Limits(true, 0, 10));
    }
}
