package dev.chunkobservatory.api;

import java.util.Objects;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;

/**
 * Entity-dependent movement capabilities used by {@link Movement.Driver} (since 2.2.0).
 *
 * <p>Without an explicit profile the driver derives one from the mob each time it plans
 * ({@link #of(Mob)}), so size changes such as a baby growing up are honored. Set a profile only to
 * restrict or extend what the mob may physically do. Door opening is disabled unless a permission
 * predicate is supplied; mob griefing rules still apply when the driver opens a door.
 *
 * @param width         collision width in blocks, 0.1 to 2.98
 * @param height        collision height in blocks, 0.1 to 4
 * @param stepHeight    rise climbed without jumping, as {@link Mob#maxUpStep()}
 * @param jumpHeight    largest rise accepted when {@code canJump}, at most 1.5 blocks
 * @param canJump       whether rises above {@code stepHeight} are attempted
 * @param safeDrop      deepest descent in whole blocks accepted by the planner, 0 to 16
 * @param doorPermission null to treat closed doors as walls, otherwise the positions the mob may open
 */
public record NavigationProfile(double width, double height, double stepHeight, double jumpHeight, boolean canJump,
                                int safeDrop, Predicate<BlockPos> doorPermission) {
    public NavigationProfile {
        if (!finite(width) || width < 0.1 || width > 2.98 || !finite(height) || height < 0.1 || height > 4
                || !finite(stepHeight) || stepHeight < 0 || stepHeight > 1.5 || !finite(jumpHeight)
                || jumpHeight < 0 || jumpHeight > 1.5 || safeDrop < 0 || safeDrop > 16) {
            throw new IllegalArgumentException("Invalid navigation profile");
        }
    }

    /**
     * The mob's current body, step height and vanilla comfortable fall distance, jumping up to the
     * vanilla walk-node limit and treating doors as walls.
     */
    public static NavigationProfile of(Mob mob) {
        Objects.requireNonNull(mob);
        return new NavigationProfile(Math.clamp(mob.getBbWidth(), 0.1, 2.98), Math.clamp(mob.getBbHeight(), 0.1, 4),
                Math.clamp(mob.maxUpStep(), 0, 1.5), TerrainModel.VANILLA_JUMP, true,
                Math.clamp(mob.getMaxFallDistance(), 0, 16), null);
    }

    /** Whether the driver supports this body for ground navigation. */
    public static boolean supports(Mob mob) {
        return mob.getBbWidth() <= 2.98 && mob.getBbHeight() <= 4;
    }

    public NavigationProfile withBody(double width, double height) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, safeDrop, doorPermission);
    }

    public NavigationProfile withSafeDrop(int blocks) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, blocks, doorPermission);
    }

    public NavigationProfile withJump(boolean enabled, double rise) {
        return new NavigationProfile(width, height, stepHeight, rise, enabled, safeDrop, doorPermission);
    }

    public NavigationProfile withStepHeight(double rise) {
        return new NavigationProfile(width, height, rise, jumpHeight, canJump, safeDrop, doorPermission);
    }

    /**
     * Allows the driver to plan through closed wooden doors at permitted positions and open them
     * on arrival. Pass null to forbid. The predicate runs on the server thread.
     */
    public NavigationProfile withDoors(Predicate<BlockPos> permission) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, safeDrop, permission);
    }

    private static boolean finite(double value) {
        return Double.isFinite(value);
    }
}
