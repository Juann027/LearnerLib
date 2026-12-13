package dev.chunkobservatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.material.FluidState;

/** Collision-geometry terrain rules, evaluated against an in-memory loaded volume. */
class TerrainModelTest {
    static final NavigationProfile PIG = new NavigationProfile(0.9, 0.9, 0.6, TerrainModel.VANILLA_JUMP, true, 3, null);
    static final NavigationProfile HUMANOID = new NavigationProfile(0.6, 1.95, 0.6, TerrainModel.VANILLA_JUMP, true, 3, null);
    static final NavigationProfile SMALL = new NavigationProfile(0.4, 0.7, 0.6, TerrainModel.VANILLA_JUMP, true, 3, null);
    static final NavigationProfile WIDE = new NavigationProfile(1.95, 2.2, 1.0, TerrainModel.VANILLA_JUMP, true, 3, null);
    static final NavigationProfile SPIDER = new NavigationProfile(1.4, 0.9, 0.6, TerrainModel.VANILLA_JUMP, true, 3, null);

    /** Stone up to y=63 inside x,z in [-16, 47]; everything outside is unloaded. */
    static final class FakeVolume implements TerrainModel.Volume, BlockGetter {
        final HashMap<Long, BlockState> blocks = new HashMap<>();
        int minLoaded = -16;
        int maxLoaded = 47;

        FakeVolume set(int x, int y, int z, BlockState state) {
            blocks.put(BlockPos.asLong(x, y, z), state);
            return this;
        }

        @Override public boolean available(int x, int z) {
            return x >= minLoaded && x <= maxLoaded && z >= minLoaded && z <= maxLoaded;
        }

        @Override public BlockState state(BlockPos.MutableBlockPos pos) {
            return getBlockState(pos);
        }

        @Override public BlockGetter getter() { return this; }
        @Override public int minY() { return 0; }
        @Override public int maxY() { return 256; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        @Override public BlockState getBlockState(BlockPos pos) {
            var state = blocks.get(pos.asLong());
            if (state != null) {
                return state;
            }
            return pos.getY() <= 63 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 256; }
        @Override public int getMinBuildHeight() { return 0; }
    }

    static TerrainModel ground(FakeVolume world, NavigationProfile profile) {
        return new TerrainModel(world, RouteSearch.Mode.GROUND, profile, null);
    }

    static BlockState stair(Direction facing, StairsShape shape) {
        return Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.SHAPE, shape);
    }

    /** One-wide corridor along +X at z=0 with stone walls at z=-1 and z=1, three blocks tall. */
    static FakeVolume corridor() {
        var world = new FakeVolume();
        for (int x = -4; x <= 24; x++) {
            for (int y = 64; y < 70; y++) {
                world.set(x, y, -1, Blocks.STONE.defaultBlockState());
                world.set(x, y, 1, Blocks.STONE.defaultBlockState());
            }
        }
        for (int y = 64; y < 70; y++) {
            world.set(-4, y, 0, Blocks.STONE.defaultBlockState()).set(24, y, 0, Blocks.STONE.defaultBlockState());
        }
        return world;
    }

    @Test void flatGroundAndSolidCells() {
        var model = ground(new FakeVolume(), PIG);
        assertEquals(64.0, model.floor(0, 64, 0), 1e-6);
        assertTrue(Double.isNaN(model.floor(0, 65, 0)), "no support in mid air");
        assertTrue(Double.isNaN(model.floor(0, 63, 0)), "inside stone");
        assertTrue(model.edge(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
    }

    @Test void partialFloors() {
        var world = new FakeVolume()
                .set(1, 64, 0, Blocks.STONE_SLAB.defaultBlockState())
                .set(2, 64, 0, Blocks.WHITE_CARPET.defaultBlockState())
                .set(3, 64, 0, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4))
                .set(4, 64, 0, Blocks.SNOW.defaultBlockState())
                .set(5, 64, 0, Blocks.OAK_TRAPDOOR.defaultBlockState())
                .set(6, 64, 0, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
        var model = ground(world, PIG);
        assertEquals(64.5, model.floor(1, 64, 0), 1e-3);
        assertEquals(64.0625, model.floor(2, 64, 0), 1e-3);
        assertEquals(64.375, model.floor(3, 64, 0), 1e-3);
        assertEquals(64.0, model.floor(4, 64, 0), 1e-3, "one snow layer has no collision");
        assertEquals(64.1875, model.floor(5, 64, 0), 1e-3);
        assertTrue(Double.isNaN(model.floor(6, 64, 0)), "an upper slab is a full-height obstacle");
        assertEquals(65.0, model.floor(6, 65, 0), 1e-3);
        for (int x = 0; x < 5; x++) {
            assertTrue(model.edge(new BlockPos(x, 64, 0), new BlockPos(x + 1, 64, 0)), "partial floor step " + x);
        }
        assertTrue(model.edge(new BlockPos(5, 64, 0), new BlockPos(6, 65, 0)), "jump onto an upper slab");
    }

    @Test void stairsInEveryOrientationAndShape() {
        for (var facing : Direction.Plane.HORIZONTAL) {
            for (var shape : StairsShape.values()) {
                var world = new FakeVolume().set(1, 64, 0, stair(facing, shape));
                var model = ground(world, PIG);
                assertTrue(Double.isNaN(model.floor(1, 64, 0)), facing + " " + shape + " occupies the lower cell");
                assertEquals(65.0, model.floor(1, 65, 0), 1e-3, facing + " " + shape + " top is a floor");
                for (var from : List.of(new BlockPos(0, 64, 0), new BlockPos(2, 64, 0), new BlockPos(1, 64, 1),
                        new BlockPos(1, 64, -1))) {
                    assertTrue(model.edge(from, new BlockPos(1, 65, 0)), facing + " " + shape + " from " + from);
                    assertTrue(model.edge(new BlockPos(1, 65, 0), from), facing + " " + shape + " down to " + from);
                }
                var noJump = ground(world, PIG.withJump(false, 0));
                assertFalse(noJump.edge(new BlockPos(0, 64, 0), new BlockPos(1, 65, 0)), "a step height of 0.6 cannot climb a full rise");
            }
        }
    }

    @Test void upsideDownStairsAreFullTopObstacles() {
        var world = new FakeVolume().set(1, 64, 0, stair(Direction.EAST, StairsShape.STRAIGHT).setValue(StairBlock.HALF, Half.TOP));
        var model = ground(world, PIG);
        assertTrue(Double.isNaN(model.floor(1, 64, 0)));
        assertEquals(65.0, model.floor(1, 65, 0), 1e-3);
    }

    @Test void mixedStairsAndSlabsClimbConsecutiveLevels() {
        // A two-level climb: slab, stair, slab on a block, stair on a block, then the upper floor.
        var world = new FakeVolume()
                .set(1, 64, 0, Blocks.STONE_SLAB.defaultBlockState())
                .set(2, 64, 0, stair(Direction.EAST, StairsShape.STRAIGHT))
                .set(3, 64, 0, Blocks.STONE.defaultBlockState())
                .set(3, 65, 0, Blocks.STONE_SLAB.defaultBlockState())
                .set(4, 64, 0, Blocks.STONE.defaultBlockState())
                .set(4, 65, 0, stair(Direction.EAST, StairsShape.STRAIGHT));
        for (int x = 5; x <= 8; x++) {
            world.set(x, 64, 0, Blocks.STONE.defaultBlockState()).set(x, 65, 0, Blocks.STONE.defaultBlockState());
        }
        var model = ground(world, PIG);
        var route = search(model, new BlockPos(0, 64, 0), new BlockPos(8, 66, 0), true);
        assertEquals(RouteSearch.Status.FOUND, route.advance(1000));
        assertEquals(new BlockPos(8, 66, 0), route.path().getLast());
        double previous = 64;
        for (var node : route.path()) {
            double floor = model.floor(node);
            assertTrue(floor - previous <= TerrainModel.VANILLA_JUMP + 1e-6, "rise at " + node);
            previous = floor;
        }
    }

    @Test void fencesAndWallsAreObstacles() {
        var world = corridor()
                .set(4, 64, 0, Blocks.OAK_FENCE.defaultBlockState())
                .set(8, 64, 0, Blocks.COBBLESTONE_WALL.defaultBlockState());
        var model = ground(world, SMALL);
        assertTrue(Double.isNaN(model.floor(4, 64, 0)));
        assertEquals(65.5, model.floor(4, 65, 0), 1e-3, "standing on a fence post is physically possible");
        assertFalse(model.edge(new BlockPos(3, 64, 0), new BlockPos(4, 65, 0)), "1.5 blocks is above the jump limit");
        assertTrue(Double.isNaN(model.floor(8, 64, 0)));
        assertFalse(model.edge(new BlockPos(7, 64, 0), new BlockPos(8, 65, 0)));
        var route = search(model, new BlockPos(0, 64, 0), new BlockPos(12, 64, 0), true);
        assertEquals(RouteSearch.Status.UNREACHABLE, route.advance(5000));
    }

    @Test void doorsDependOnBodyWidthAndPermission() {
        var open = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST).setValue(DoorBlock.OPEN, true);
        var closed = open.setValue(DoorBlock.OPEN, false);
        var openWorld = corridor().set(5, 64, 0, open).set(5, 65, 0, open.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        var closedWorld = corridor().set(5, 64, 0, closed).set(5, 65, 0, closed.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        var a = new BlockPos(4, 64, 0);
        var b = new BlockPos(5, 64, 0);
        var c = new BlockPos(6, 64, 0);
        assertFalse(ground(openWorld, PIG).edge(a, b), "a 0.9 body collides with the open door leaf");
        assertTrue(ground(openWorld, HUMANOID).edge(a, b) && ground(openWorld, HUMANOID).edge(b, c), "a 0.6 body fits");
        assertFalse(ground(closedWorld, HUMANOID).edge(a, b), "closed doors are walls");
        var opener = ground(closedWorld, HUMANOID.withDoors(pos -> true));
        assertTrue(opener.edge(a, b) && opener.edge(b, c), "permitted doors are planned through");
        var found = new java.util.ArrayList<BlockPos>();
        opener.doorsOn(a, b, found::add);
        assertEquals(List.of(b, b.above()), found);
        var ironDoor = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
        var iron = corridor().set(5, 64, 0, ironDoor).set(5, 65, 0, ironDoor.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        assertFalse(ground(iron, HUMANOID.withDoors(pos -> true)).edge(a, b), "iron doors need redstone");
    }

    @Test void fenceGatesAndTrapdoors() {
        var gate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.EAST);
        var a = new BlockPos(4, 64, 0);
        var b = new BlockPos(5, 64, 0);
        assertFalse(ground(corridor().set(5, 64, 0, gate), PIG).edge(a, b));
        assertTrue(ground(corridor().set(5, 64, 0, gate.setValue(FenceGateBlock.OPEN, true)), PIG).edge(a, b));
        var ceiling = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP);
        var low = corridor().set(5, 65, 0, ceiling);
        assertFalse(ground(low, HUMANOID).edge(a, b), "a closed top trapdoor blocks a 1.95 body");
        assertTrue(ground(low, PIG).edge(a, b), "and leaves room for a 0.9 body");
        var raised = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true)
                .setValue(TrapDoorBlock.FACING, Direction.NORTH);
        assertTrue(ground(corridor().set(5, 64, 0, raised), SMALL).edge(a, b), "an open trapdoor hugs one side");
    }

    @Test void fluidsAndHazards() {
        var wet = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true);
        var world = new FakeVolume().set(1, 64, 0, wet).set(2, 63, 0, Blocks.MAGMA_BLOCK.defaultBlockState())
                .set(3, 64, 0, Blocks.FIRE.defaultBlockState()).set(4, 64, 0, Blocks.SWEET_BERRY_BUSH.defaultBlockState());
        var model = ground(world, PIG);
        assertEquals(0, model.cost(1, 64, 0), "waterlogged cells are not ground");
        assertEquals(0, model.cost(2, 64, 0), "magma floors are forbidden");
        assertEquals(0, model.cost(3, 64, 0), "fire is forbidden");
        assertEquals(0, model.cost(4, 64, 0), "damaging plants are forbidden by default");
    }

    @Test void headroomDependsOnHeight() {
        var world = corridor().set(5, 65, 0, Blocks.STONE.defaultBlockState());
        assertEquals(0, ground(world, HUMANOID).cost(5, 64, 0));
        assertTrue(ground(world, PIG).cost(5, 64, 0) > 0);
    }

    @Test void safeDropLimits() {
        var world = new FakeVolume();
        for (int y = 64; y <= 66; y++) {
            world.set(0, y, 0, Blocks.STONE.defaultBlockState());
        }
        var top = new BlockPos(0, 67, 0);
        var bottom = new BlockPos(1, 64, 0);
        assertTrue(ground(world, PIG).edge(top, bottom), "three blocks is within the safe drop");
        assertFalse(ground(world, PIG.withSafeDrop(2)).edge(top, bottom));
        var route = search(ground(world, PIG), top, new BlockPos(4, 64, 0), true);
        assertEquals(RouteSearch.Status.FOUND, route.advance(500));
        var cautious = search(ground(world, PIG.withSafeDrop(2)), top, new BlockPos(4, 64, 0), true);
        assertEquals(RouteSearch.Status.UNREACHABLE, cautious.advance(500));
    }

    @Test void wideBodiesNeedWideCorridors() {
        var two = new FakeVolume();
        var three = new FakeVolume();
        for (int x = -4; x <= 24; x++) {
            for (int y = 64; y < 68; y++) {
                two.set(x, y, -1, Blocks.STONE.defaultBlockState()).set(x, y, 2, Blocks.STONE.defaultBlockState());
                three.set(x, y, -2, Blocks.STONE.defaultBlockState()).set(x, y, 2, Blocks.STONE.defaultBlockState());
            }
        }
        var one = corridor();
        assertEquals(0.5, ground(two, SPIDER).offset, "two-column bodies use corner-centered nodes");
        assertTrue(ground(two, SPIDER).cost(5, 64, 0) > 0, "a 1.4 body fits a two-wide corridor between columns");
        assertTrue(ground(two, WIDE).cost(5, 64, 0) > 0, "a 1.95 body fits two columns exactly");
        assertEquals(0, ground(one, SPIDER).cost(5, 64, 0), "but not a one-wide corridor");
        assertEquals(0, ground(one, SPIDER).cost(5, 64, -1));
        assertTrue(ground(three, SPIDER).cost(5, 64, 0) > 0);
        var route2 = search(ground(two, SPIDER), new BlockPos(0, 64, 0), new BlockPos(20, 64, 0), true);
        assertEquals(RouteSearch.Status.FOUND, route2.advance(2000));
        assertTrue(ground(three, WIDE).cost(5, 64, 0) > 0);
        var route = search(ground(three, WIDE), new BlockPos(0, 64, 0), new BlockPos(20, 64, 0), true);
        assertEquals(RouteSearch.Status.FOUND, route.advance(2000));
    }

    @Test void unloadedTerrainIsNeverSafe() {
        var world = new FakeVolume();
        world.maxLoaded = 10;
        var model = ground(world, PIG);
        assertTrue(model.cost(10, 64, 0) > 0);
        assertEquals(0, model.cost(11, 64, 0));
        assertFalse(model.edge(new BlockPos(10, 64, 0), new BlockPos(11, 64, 0)));
        assertEquals(0, ground(world, WIDE).cost(10, 64, 0), "a body overlapping unloaded columns is rejected");
    }

    @Test void swimmingAndFlyingVolumes() {
        var world = new FakeVolume();
        for (int x = 0; x < 4; x++) {
            world.set(x, 64, 0, Blocks.WATER.defaultBlockState());
        }
        var swim = new TerrainModel(world, RouteSearch.Mode.SWIM, SMALL, null);
        assertTrue(swim.cost(1, 64, 0) > 0);
        assertEquals(0, swim.cost(1, 65, 0), "air is not water");
        var fly = new TerrainModel(world, RouteSearch.Mode.FLY, SMALL, null);
        assertTrue(fly.cost(1, 66, 0) > 0);
        assertEquals(0, fly.cost(1, 64, 0), "flying bodies avoid fluids");
    }

    @Test void cachingReflectsChangesOnlyAfterClear() {
        var world = new FakeVolume();
        var model = ground(world, PIG);
        assertTrue(model.cost(3, 64, 0) > 0);
        world.set(3, 64, 0, Blocks.STONE.defaultBlockState());
        assertTrue(model.cost(3, 64, 0) > 0, "planning cache");
        model.caching(false);
        assertEquals(0, model.cost(3, 64, 0), "live revalidation sees the new block");
    }

    @Test void climbingProfilesScaleGrippableWalls() {
        var world = new FakeVolume();
        for (int y = 64; y <= 67; y++) {
            world.set(1, y, 0, Blocks.STONE.defaultBlockState());
        }
        var floor = new BlockPos(0, 64, 0);
        var top = new BlockPos(1, 68, 0);
        var climber = PIG.withClimbing(NavigationProfile.Climbing.of(6));
        assertTrue(ground(world, climber).edge(floor, top), "four blocks up a stone face");
        assertFalse(ground(world, PIG).edge(floor, top), "profiles without climbing never scale walls");
        assertFalse(ground(world, PIG.withClimbing(NavigationProfile.Climbing.of(3))).edge(floor, top), "height limit");
        var slippery = climber.withClimbing(climber.climbing().withGrip(state -> !state.is(Blocks.STONE)));
        assertFalse(ground(world, slippery).edge(floor, top), "the face must pass the grip test");
        assertFalse(ground(world, climber).edge(top, new BlockPos(2, 64, 0)), "four blocks down is past the safe drop");
        var descender = climber.withClimbing(climber.climbing().withDescent(6));
        assertTrue(ground(world, descender).edge(top, new BlockPos(2, 64, 0)), "controlled descent along the face");

        var route = new RouteSearch(RouteSearch.Mode.GROUND, new BlockPos(-3, 64, 0), top,
                pos -> ground(world, climber).cost(pos.getX(), pos.getY(), pos.getZ()), ground(world, climber)::edge,
                2048, true, false, 3, 6);
        assertEquals(RouteSearch.Status.FOUND, route.advance(500));
        var walker = search(ground(world, PIG), new BlockPos(-3, 64, 0), top, false);
        assertNotEquals(RouteSearch.Status.FOUND, walker.advance(500), "walkers cannot reach the pillar top");

        world.set(1, 66, 0, Blocks.AIR.defaultBlockState());
        assertFalse(ground(world, climber).edge(floor, top), "a gap in the face breaks the climb");
    }

    @Test void climbingStopsAtLostGripObstaclesAndUnknownTerrain() {
        var floor = new BlockPos(0, 64, 0);
        var top = new BlockPos(1, 68, 0);
        var climber = PIG.withClimbing(NavigationProfile.Climbing.of(6)
                .withGrip(state -> !state.is(Blocks.GLASS)));
        java.util.function.Supplier<FakeVolume> pillar = () -> {
            var world = new FakeVolume();
            for (int y = 64; y <= 67; y++) {
                world.set(1, y, 0, Blocks.STONE.defaultBlockState());
            }
            return world;
        };
        assertTrue(ground(pillar.get(), climber).edge(floor, top), "reference climb");
        // Grip lost halfway up: one layer of the face does not pass the grip test.
        assertFalse(ground(pillar.get().set(1, 66, 0, Blocks.GLASS.defaultBlockState()), climber).edge(floor, top),
                "a non-grippable layer breaks the climb");
        // A fluid in the face has no collision shape to hold on to.
        assertFalse(ground(pillar.get().set(1, 65, 0, Blocks.WATER.defaultBlockState()), climber).edge(floor, top),
                "water in the face breaks the climb");
        // An overhang above the climber's column blocks the way up.
        assertFalse(ground(pillar.get().set(0, 66, 0, Blocks.STONE.defaultBlockState()), climber).edge(floor, top),
                "no headroom above the source column");
        // A face in unloaded terrain is never assumed climbable.
        var unknown = pillar.get();
        unknown.maxLoaded = 0;
        assertFalse(ground(unknown, climber).edge(floor, top), "unloaded face");
        // Profiles without climbing keep their 2.2.0 limits: a three-block fall is still a safe drop.
        var ledge = new FakeVolume();
        for (int y = 64; y <= 66; y++) {
            ledge.set(0, y, 0, Blocks.STONE.defaultBlockState());
        }
        assertTrue(ground(ledge, PIG).edge(new BlockPos(0, 67, 0), new BlockPos(1, 64, 0)), "safe drop unchanged");
        assertFalse(ground(ledge, PIG).edge(new BlockPos(1, 64, 0), new BlockPos(0, 67, 0)), "no climbing unchanged");
    }

    @Test void legacyConstructorHasNoClimbing() {
        assertEquals(null, PIG.climbing());
        assertEquals(PIG.safeDrop(), PIG.descentLimit());
        assertEquals(PIG, PIG.withClimbing(null));
    }

    static RouteSearch search(TerrainModel model, BlockPos start, BlockPos goal, boolean diagonal) {
        return new RouteSearch(RouteSearch.Mode.GROUND, start, goal, pos -> model.cost(pos.getX(), pos.getY(), pos.getZ()),
                model::edge, 2048, true, diagonal, Math.max(1, model.maxDrop));
    }
}
