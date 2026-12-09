package dev.chunkobservatory.api;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.event.EventHooks;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Loaded-only spatial queries. Call server-side and use the result as local evidence. */
public final class Environment {
    private Environment() {}

    public enum Feature { UNKNOWN, OTHER, ENTRANCE, WINDOW, BED, ARTIFICIAL }
    public enum Visibility { NONE, OCCLUDED, PERIPHERAL, DIRECT }

    public static Feature inspect(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos) || level.isOutsideBuildHeight(pos)) {
            return Feature.UNKNOWN;
        }
        var state = level.getBlockState(pos);
        var block = state.getBlock();
        if (block instanceof DoorBlock || block instanceof TrapDoorBlock || block instanceof FenceGateBlock) {
            return Feature.ENTRANCE;
        }
        if (block instanceof BedBlock) {
            return Feature.BED;
        }
        if (state.is(Blocks.GLASS)
                || block instanceof net.minecraft.world.level.block.StainedGlassBlock
                || block instanceof net.minecraft.world.level.block.StainedGlassPaneBlock
                || block == Blocks.GLASS_PANE) {
            return Feature.WINDOW;
        }
        return state.is(BlockTags.PLANKS) || state.is(BlockTags.WOOL) ? Feature.ARTIFICIAL : Feature.OTHER;
    }

    /** Changes a nearby wooden door only when the caller's protection hook and mob griefing permit it. */
    public static boolean setWoodenDoor(ServerLevel level, Mob mob, BlockPos pos, boolean open,
                                        java.util.function.Predicate<BlockPos> allowed) {
        if (mob.level() != level || !pos.closerToCenterThan(mob.position(), 3)
                || !level.getWorldBorder().isWithinBounds(pos) || level.isOutsideBuildHeight(pos) || !level.hasChunkAt(pos)) {
            return false;
        }
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof DoorBlock door) || !state.is(BlockTags.WOODEN_DOORS)) {
            return false;
        }
        var other = state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
        if (level.isOutsideBuildHeight(other) || !allowed.test(pos) || !allowed.test(other)
                || !EventHooks.canEntityGrief(level, mob)) {
            return false;
        }
        door.setOpen(mob, level, state, pos, open);
        return true;
    }

    public static boolean sheltered(ServerLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.hasChunkAt(pos) && !level.canSeeSky(pos);
    }

    public static boolean visible(ServerLevel level, LivingEntity observer, Vec3 end) {
        Vec3 start = observer.getEyePosition();
        if (start.distanceToSqr(end) > 64 * 64 || !loadedLine(level, start, end)) {
            return false;
        }
        return level.clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, observer))
                .getType() == HitResult.Type.MISS;
    }

    public static Visibility visibility(ServerLevel level, LivingEntity observer, Vec3 target, int range) {
        Vec3 delta = target.subtract(observer.getEyePosition());
        if (delta.lengthSqr() > range * (double) range) {
            return Visibility.NONE;
        }
        double dot = observer.getLookAngle().dot(delta.normalize());
        if (dot < -0.17) {
            return Visibility.NONE;
        }
        if (!visible(level, observer, target)) {
            return Visibility.OCCLUDED;
        }
        return dot >= 0.55 ? Visibility.DIRECT : Visibility.PERIPHERAL;
    }

    private static boolean loadedLine(ServerLevel level, Vec3 start, Vec3 end) {
        var a = BlockPos.containing(start);
        var b = BlockPos.containing(end);
        for (int z = Math.min(a.getZ(), b.getZ()) >> 4; z <= Math.max(a.getZ(), b.getZ()) >> 4; z++) {
            for (int x = Math.min(a.getX(), b.getX()) >> 4; x <= Math.max(a.getX(), b.getX()) >> 4; x++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }
        return true;
    }
}
