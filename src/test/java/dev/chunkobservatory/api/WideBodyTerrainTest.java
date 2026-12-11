package dev.chunkobservatory.api;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

/** A 1.95-wide body crosses an uneven three-wide lane in every orientation via corner-centred nodes. */
class WideBodyTerrainTest {
    @Test void unevenLaneInEveryOrientation() {
        var ravager = new NavigationProfile(1.95, 2.2, 1.0, TerrainModel.VANILLA_JUMP, true, 3, null);
        int[] heights = {0, 0, 1, 1, 2, 1, 1, 0, 1, 2, 2, 3, 2, 1, 1, 0, 0, 0, 0, 0};
        for (var forward : Direction.Plane.HORIZONTAL) {
            var world = new TerrainModelTest.FakeVolume();
            var origin = new BlockPos(16, 64, 16).relative(forward.getOpposite(), 8);
            var right = forward.getClockWise();
            java.util.function.BiFunction<Integer, Integer, BlockPos> at = (along, side) -> origin.relative(forward, along).relative(right, side);
            for (int along = -3; along <= 20; along++) for (int up = 0; up < 7; up++) {
                world.set(at.apply(along, -2).getX(), 64 + up, at.apply(along, -2).getZ(), Blocks.STONE.defaultBlockState());
                world.set(at.apply(along, 2).getX(), 64 + up, at.apply(along, 2).getZ(), Blocks.STONE.defaultBlockState());
                if (along == -3 || along == 20) for (int side = -1; side <= 1; side++)
                    world.set(at.apply(along, side).getX(), 64 + up, at.apply(along, side).getZ(), Blocks.STONE.defaultBlockState());
            }
            for (int along = 0; along <= 19; along++) {
                int h = heights[Math.min(along, heights.length - 1)];
                for (int side = -1; side <= 1; side++) {
                    int height = Math.max(0, h + (side == 1 && along % 3 == 0 ? 1 : 0));
                    var p = at.apply(along, side);
                    for (int up = 0; up < height; up++) world.set(p.getX(), 64 + up, p.getZ(), Blocks.DIRT.defaultBlockState());
                    if (along % 4 == 2 && height > 0 && side == -1) world.set(p.getX(), 64 + height, p.getZ(), Blocks.STONE_SLAB.defaultBlockState());
                }
            }
            var model = TerrainModelTest.ground(world, ravager);
            var s0 = at.apply(0, 0);
            var g0 = at.apply(18, 0);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) {
                var start = new BlockPos(s0.getX() - (i & 1), 64, s0.getZ() - (i >> 1));
                var goal = new BlockPos(g0.getX() - (j & 1), 64, g0.getZ() - (j >> 1));
                if (model.cost(start.getX(), 64, start.getZ()) <= 0 || model.cost(goal.getX(), 64, goal.getZ()) <= 0) continue;
                var route = TerrainModelTest.search(model, start, goal, true);
                var status = route.advance(8000);
                out.append(" s").append(i).append("g").append(j).append('=').append(status).append('/').append(route.expanded());
            }
            org.junit.jupiter.api.Assertions.assertTrue(out.toString().contains("FOUND"), forward + ":" + out);
        }
    }
}
