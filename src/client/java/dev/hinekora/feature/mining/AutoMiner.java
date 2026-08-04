package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Keys;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;

/**
 * Basic auto-miner ported from V5's mining loop: rotation, strafing and mining
 * only, no pathfinding or route waypoints. Arms on the block type under the
 * crosshair, then repeatedly picks the nearest block of that type in reach,
 * smooth-rotates to it, and digs. When nothing is in reach it falls back to
 * V5's approach targets: the nearest matching block within a wider radius,
 * walked toward until it comes into reach. A block that is aimed at but
 * occluded gets one attempt to sidestep somewhere with line of sight before
 * being skipped.
 */
public class AutoMiner extends Feature {
	/** Ticks to stare at an aimed-but-occluded block before trying to sidestep. */
	private static final int BLOCKED_GRACE_TICKS = 10;
	/** Give up on a sidestep that hasn't arrived in this long; sneaking is slow. */
	private static final int STRAFE_TIMEOUT_TICKS = 60;
	/** Horizontal search radius, in blocks, for somewhere with line of sight. */
	private static final int STRAFE_RADIUS = 4;
	/** Give up on an approach walk that hasn't gotten the block in reach by then. */
	private static final int APPROACH_TIMEOUT_TICKS = 100;

	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns toward the next block", 400, 180, 540, 20, "°/s");
	private final Setting.Bool approachWalk = boolSetting("Approach walk",
			"Walk toward matching blocks that are out of reach", true);
	/** V5's approachScanReach: how far past reach to look for a block worth walking toward. */
	private final Setting.Num approachRadius = numSetting("Approach radius",
			"How far away a block can be and still be walked to", 8, 5, 12, 1, "blocks");

	private final Rotations rotations = new Rotations(() -> rotationSpeed.get());
	private final StrafeWalker walker = new StrafeWalker();
	/** Owns only the attack key, so a release can never clear the player's own click. */
	private final Keys attackKey = new Keys();
	/** Blocks we aimed at and still couldn't hit after sidestepping. */
	// ponytail: sticky until retoggle; expire entries if long unattended runs drift
	private final Set<BlockPos> unreachable = new HashSet<>();
	private Block targetType;
	private BlockPos target;
	private int blockedTicks;
	private int strafeTicks;
	private int approachTicks;
	/** True while the walker is being used to close distance, not to sidestep. */
	private boolean approaching;

	public AutoMiner() {
		super("AutoMine", Category.MINING, "Digs every block of the armed type around you", GLFW.GLFW_KEY_I);
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (mc.screen != null) {
			idle(mc);
			return;
		}
		if (targetType == null && !armFromCrosshair(mc)) {
			return;
		}

		if (target == null || !mc.level.getBlockState(target).is(targetType)) {
			nextTarget(mc);
			if (target == null) {
				idle(mc);
				return;
			}
		}

		rotations.tick(player);

		double reach = player.blockInteractionRange();
		if (Vec3.atCenterOf(target).distanceToSqr(player.getEyePosition()) > reach * reach) {
			approach(mc, player);
			return;
		}
		if (approaching) {
			// the walk brought it into reach; stop before the mining logic takes over
			approaching = false;
			approachTicks = 0;
			walker.release(mc.options);
		}

		BlockHitResult hit = crosshairOn(mc, target);

		if (hit != null) {
			if (walker.walking()) {
				walker.release(mc.options); // sidestep worked, we can see it now
			}
			blockedTicks = 0;
			// Hold the attack key and let vanilla do the digging rather than calling
			// continueDestroyBlock ourselves. Vanilla runs continueAttack every tick from
			// the key state: with the key up it calls stopDestroyBlock (costing the first
			// tick of every block), and with anything else holding the key our extra call
			// would land a second time in the same tick and break blocks at twice the
			// legal rate. Owning the key is the only way to get exactly one dig per tick.
			attackKey.set(mc.options.keyAttack, true);
			return;
		}
		attackKey.set(mc.options.keyAttack, false);

		if (walker.walking()) {
			walker.tick(player, mc.options);
			if (walker.arrived(player) || ++strafeTicks > STRAFE_TIMEOUT_TICKS) {
				walker.release(mc.options);
				abandonTarget(); // walked over and it's still occluded
			}
			return;
		}

		if (rotations.done(player) && ++blockedTicks > BLOCKED_GRACE_TICKS) {
			mc.gameMode.stopDestroyBlock();
			Vec3 spot = findStrafeSpot(mc, target);
			if (spot == null) {
				abandonTarget();
			} else {
				walker.walkTo(spot);
				strafeTicks = 0;
			}
		}
	}

	@Override
	protected void onToggle() {
		targetType = null;
		target = null;
		blockedTicks = 0;
		strafeTicks = 0;
		approachTicks = 0;
		approaching = false;
		unreachable.clear();
		rotations.stop();
		Minecraft mc = Minecraft.getInstance();
		attackKey.release(mc.options);
		walker.release(mc.options);
		if (mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
	}

	/** Stop digging and let go of every key, without forgetting what we're mining. */
	private void idle(Minecraft mc) {
		attackKey.set(mc.options.keyAttack, false);
		mc.gameMode.stopDestroyBlock();
		walker.release(mc.options);
	}

	private void abandonTarget() {
		unreachable.add(target);
		target = null;
	}

	/** V5's vein movement: keep walking toward an out-of-reach target while aiming at it. */
	// ponytail: no jump over 1-block obstacles like V5 has; add when flat terrain stops being enough
	private void approach(Minecraft mc, LocalPlayer player) {
		attackKey.set(mc.options.keyAttack, false); // nothing in reach to be digging at
		mc.gameMode.stopDestroyBlock();
		approaching = true;
		walker.walkTo(Vec3.atCenterOf(target), false);
		walker.tick(player, mc.options);
		if (++approachTicks > APPROACH_TIMEOUT_TICKS) {
			walker.release(mc.options);
			approaching = false;
			approachTicks = 0;
			abandonTarget();
		}
	}

	/** The hit result if the crosshair is currently on {@code block}, else null. */
	private static BlockHitResult crosshairOn(Minecraft mc, BlockPos block) {
		return mc.hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				&& hit.getBlockPos().equals(block) ? hit : null;
	}

	/** The block under the crosshair when armed becomes the type to mine. */
	private boolean armFromCrosshair(Minecraft mc) {
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return false;
		}
		targetType = mc.level.getBlockState(hit.getBlockPos()).getBlock();
		mc.player.sendOverlayMessage(
				Component.literal("Hinekora ▸ AutoMine: " + targetType.getName().getString()));
		return true;
	}

	private void nextTarget(Minecraft mc) {
		LocalPlayer player = mc.player;
		Vec3 eye = player.getEyePosition();
		BlockPos best = nearest(mc, eye, player.blockInteractionRange());
		if (best == null && approachWalk.get()) {
			best = nearest(mc, eye, approachRadius.get()); // out of reach; walk into range of it
		}

		target = best;
		blockedTicks = 0;
		approachTicks = 0;
		approaching = false;
		if (best != null) {
			rotations.start(Vec3.atCenterOf(best));
		} else {
			rotations.stop();
		}
	}

	/** Nearest block of the armed type within {@code radius} of the eye, or null. */
	private BlockPos nearest(Minecraft mc, Vec3 eye, double radius) {
		int r = (int) Math.ceil(radius);
		BlockPos base = BlockPos.containing(eye);

		BlockPos best = null;
		double bestDistSq = radius * radius;
		for (BlockPos pos : BlockPos.betweenClosed(base.offset(-r, -r, -r), base.offset(r, r, r))) {
			if (!mc.level.getBlockState(pos).is(targetType) || unreachable.contains(pos)) {
				continue;
			}
			double distSq = Vec3.atCenterOf(pos).distanceToSqr(eye);
			if (distSq <= bestDistSq) {
				bestDistSq = distSq;
				best = pos.immutable();
			}
		}
		return best;
	}

	/**
	 * Nearest standable spot within {@link #STRAFE_RADIUS} that can actually see
	 * {@code block}, or null if there isn't one.
	 */
	// ponytail: brute-force scan, but it only runs when a block turns out to be occluded
	private Vec3 findStrafeSpot(Minecraft mc, BlockPos block) {
		LocalPlayer player = mc.player;
		double reach = player.blockInteractionRange();
		Vec3 blockCenter = Vec3.atCenterOf(block);
		BlockPos base = player.blockPosition();

		Vec3 best = null;
		double bestDistSq = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(
				base.offset(-STRAFE_RADIUS, -1, -STRAFE_RADIUS),
				base.offset(STRAFE_RADIUS, 1, STRAFE_RADIUS))) {
			if (!standable(mc, pos)) {
				continue;
			}
			Vec3 stand = Vec3.atBottomCenterOf(pos);
			Vec3 eye = stand.add(0, player.getEyeHeight(), 0);
			double distSq = stand.distanceToSqr(player.position());
			if (distSq >= bestDistSq
					|| eye.distanceToSqr(blockCenter) > reach * reach
					|| !hasLineOfSight(mc, eye, blockCenter, block)) {
				continue;
			}
			bestDistSq = distSq;
			best = stand;
		}
		return best;
	}

	private static boolean standable(Minecraft mc, BlockPos pos) {
		BlockPos below = pos.below();
		BlockPos above = pos.above();
		return mc.level.getBlockState(below).isFaceSturdy(mc.level, below, Direction.UP)
				&& mc.level.getBlockState(pos).getCollisionShape(mc.level, pos).isEmpty()
				&& mc.level.getBlockState(above).getCollisionShape(mc.level, above).isEmpty();
	}

	private static boolean hasLineOfSight(Minecraft mc, Vec3 eye, Vec3 blockCenter, BlockPos block) {
		BlockHitResult hit = mc.level.clip(new ClipContext(
				eye, blockCenter, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(block);
	}
}
