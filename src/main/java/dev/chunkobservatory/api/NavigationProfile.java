package dev.chunkobservatory.api;

import java.util.Objects;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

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
 * @param climbing      null for a body that cannot climb walls (the default, also for spiders), otherwise
 *                      how far it may climb; see {@link Climbing} (since 2.3.0-dev)
 */
public record NavigationProfile(double width, double height, double stepHeight, double jumpHeight, boolean canJump,
                                int safeDrop, Predicate<BlockPos> doorPermission, Climbing climbing) {
    /**
     * Wall climbing, opt-in per profile (since 2.3.0-dev). The planner then accepts a rise above the
     * jump height, up to {@code height} blocks, when the face being climbed is solid and grippable along
     * the whole rise, and a descent down to {@code descent} blocks along such a face.
     *
     * <p>The driver only plans and steers: the body must climb by its own physics. Vanilla spiders and
     * cave spiders do, by pressing against a wall ({@code onClimbable()} while colliding horizontally); a
     * mod's climber needs the same. A profile with climbing on a body that cannot climb fails at the
     * wall and falls back to its own repair and replanning. Vanilla spider physics has no slow descent
     * along a wall, so for spiders keep {@code descent} at or below the safe drop.
     *
     * @param height  highest wall climbed in one move, 2 to 16 blocks
     * @param descent deepest descent along a grippable face, 0 to 16 blocks; below the safe drop it has no effect
     * @param grip    which blocks can be gripped; must be cheap and side-effect free (server thread)
     */
    public record Climbing(int height, int descent, Predicate<BlockState> grip) {
        public Climbing {
            if (height < 2 || height > 16 || descent < 0 || descent > 16) {
                throw new IllegalArgumentException("Invalid climbing profile");
            }
            Objects.requireNonNull(grip);
        }

        /** Climbs up to {@code height} blocks on any block with a collision shape and no fluid. */
        public static Climbing of(int height) {
            return new Climbing(height, 0, state -> state.getFluidState().isEmpty());
        }

        public Climbing withDescent(int blocks) {
            return new Climbing(height, blocks, grip);
        }

        public Climbing withGrip(Predicate<BlockState> grip) {
            return new Climbing(height, descent, grip);
        }
    }

    /** A profile without climbing, as before 2.3.0-dev. */
    public NavigationProfile(double width, double height, double stepHeight, double jumpHeight, boolean canJump,
                             int safeDrop, Predicate<BlockPos> doorPermission) {
        this(width, height, stepHeight, jumpHeight, canJump, safeDrop, doorPermission, null);
    }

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
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, safeDrop, doorPermission, climbing);
    }

    public NavigationProfile withSafeDrop(int blocks) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, blocks, doorPermission, climbing);
    }

    public NavigationProfile withJump(boolean enabled, double rise) {
        return new NavigationProfile(width, height, stepHeight, rise, enabled, safeDrop, doorPermission, climbing);
    }

    public NavigationProfile withStepHeight(double rise) {
        return new NavigationProfile(width, height, rise, jumpHeight, canJump, safeDrop, doorPermission, climbing);
    }

    /**
     * Allows the driver to plan through closed wooden doors at permitted positions and open them
     * on arrival. Pass null to forbid. The predicate runs on the server thread.
     */
    public NavigationProfile withDoors(Predicate<BlockPos> permission) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, safeDrop, permission, climbing);
    }

    /**
     * Enables or, with null, disables wall climbing (since 2.3.0-dev). Mob-derived profiles never climb,
     * even for spiders: climbing is always the consumer's choice.
     */
    public NavigationProfile withClimbing(Climbing climbing) {
        return new NavigationProfile(width, height, stepHeight, jumpHeight, canJump, safeDrop, doorPermission, climbing);
    }

    /** The deepest descent the planner accepts: the safe drop, or a deeper descent along a grippable face. */
    public int descentLimit() {
        return climbing == null ? safeDrop : Math.max(safeDrop, climbing.descent());
    }

    private static boolean finite(double value) {
        return Double.isFinite(value);
    }
}
