package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Targets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;

/**
 * Basic auto-miner ported from V5's mining loop: rotation, strafing and mining
 * only, no pathfinding or route waypoints. Repeatedly picks a block from the
 * "Blocks" filter, smooth-rotates to it and digs. When nothing is in reach it
 * falls back to V5's approach targets: a matching block within a wider radius,
 * walked toward until it comes into reach. A block that is aimed at but
 * occluded gets one attempt to sidestep somewhere with line of sight before
 * being skipped.
 * <p>
 * Three rules keep the digging from stalling: the aim point is tracked every
 * tick a target is held rather than only while the crosshair is off the block
 * (vanilla throws away all accumulated dig progress the tick the crosshair
 * leaves the block, and a camera parked at a fixed world point slides off it as
 * soon as the player drifts), reach is measured to the block's box the way the
 * server measures it so a target never flickers in and out of range while the
 * player stands still, and no target is held forever — every one of them is on
 * a clock.
 */
public class AutoMiner extends Feature {
	/** Ticks staring at a block we can't hit before re-picking the point we aim at. */
	private static final int REAIM_TICKS = 10;
	/** Ticks staring at an aimed-but-occluded block before trying to sidestep. */
	private static final int BLOCKED_GRACE_TICKS = 25;
	/** Give up on a sidestep that hasn't arrived in this long; sneaking is slow. */
	private static final int STRAFE_TIMEOUT_TICKS = 60;
	/** Horizontal search radius, in blocks, for somewhere with line of sight. */
	private static final int STRAFE_RADIUS = 4;
	/** Give up on an approach walk that hasn't gotten the block in reach by then. */
	private static final int APPROACH_TIMEOUT_TICKS = 100;
	/**
	 * How long one target may live before it is dropped whatever it is doing.
	 * Nothing else abandons a block the crosshair is sitting on, so a block that
	 * cannot break — wrong tool, a server that refuses it, dig progress the server
	 * keeps resetting — used to hold the miner forever. Long enough that a legit
	 * slow block (obsidian with a diamond pickaxe is ~190 ticks) still finishes.
	 */
	private static final int TARGET_TIMEOUT_TICKS = 300;
	/**
	 * How long a block stays skipped. Permanent skips accumulate until the miner
	 * has blacklisted a whole vein it could have finished; the world moves (blocks
	 * break, the player shifts), so a skip is only ever a guess about right now.
	 */
	private static final long UNREACHABLE_TTL_MS = 30_000;

	private final Setting.Blocks blocks = blockSetting("Blocks",
			"Which blocks to mine; empty adds whatever you look at first");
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
	/** Blocks we aimed at and still couldn't hit, mapped to when they stop being skipped. */
	private final Map<BlockPos, Long> unreachable = new HashMap<>();
	private BlockPos target;
	/** Ticks the current target has been held, whatever it is doing. */
	private int targetTicks;
	private int blockedTicks;
	private int strafeTicks;
	private int approachTicks;
	/** True while the walker is being used to close distance, not to sidestep. */
	private boolean approaching;

	public AutoMiner() {
		super("AutoMine", Category.MINING, "Digs every block on the filter list around you", GLFW.GLFW_KEY_I);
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
		if (blocks.get().isEmpty() && !seedFilterFromCrosshair(mc)) {
			idle(mc);
			return;
		}

		expireUnreachable();

		if (target == null || !matches(mc, target)) {
			nextTarget(mc);
			if (target == null) {
				idle(mc);
				return;
			}
		}
		if (++targetTicks > TARGET_TIMEOUT_TICKS) {
			idle(mc);
			abandonTarget();
			return;
		}

		if (!Targets.inReach(player, target)) {
			if (approachWalk.get()) {
				approach(mc, player);
			} else {
				// Walking is off, so closing the distance is not ours to do: drop the
				// target and take something already in reach instead of walking anyway.
				idle(mc);
				target = null;
				rotations.stop();
			}
			return;
		}
		if (approaching) {
			// the walk brought it into reach; stop before the mining logic takes over
			approaching = false;
			approachTicks = 0;
			walker.release(mc.options);
		}

		// Keep tracking the aim point even while the block is breaking. Vanilla's
		// continueAttack calls stopDestroyBlock — wiping all accumulated dig
		// progress — on any tick the crosshair is not on the block, so what matters
		// is that it never leaves: a camera parked on a fixed world point slides
		// off the block as soon as the player drifts (mob push, the walker, a
		// server position correction), and the miner then ping-pongs on/off target
		// and never finishes a block. The controller steps toward a point on the
		// block's own face and cannot overshoot, so a step can only keep the
		// crosshair there, and its deadzone means a settled aim emits nothing at
		// all rather than demanding a pixel-perfect match every tick.
		rotations.tick(player);

		if (crosshairOn(mc, target)) {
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

		// Counted from every tick the crosshair is off the block, not from the
		// rotation reporting itself finished: a target whose aim point keeps moving
		// under a walking player never reports done, and the miner used to stare at
		// such a block forever instead of sidestepping or skipping it.
		if (++blockedTicks == REAIM_TICKS) {
			mc.gameMode.stopDestroyBlock();
			rotations.start(MinerTargeting.aimPoint(mc, target)); // whatever hid it may have moved
		} else if (blockedTicks > BLOCKED_GRACE_TICKS) {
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
		target = null;
		targetTicks = 0;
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

	/** Stop digging and let go of every key we hold, without forgetting the target. */
	private void idle(Minecraft mc) {
		attackKey.set(mc.options.keyAttack, false);
		mc.gameMode.stopDestroyBlock();
		walker.release(mc.options);
	}

	/** Skip this block for a while and take another; every caller is a dead end. */
	private void abandonTarget() {
		unreachable.put(target, System.currentTimeMillis() + UNREACHABLE_TTL_MS);
		target = null;
		approaching = false;
		rotations.stop();
	}

	private void expireUnreachable() {
		long now = System.currentTimeMillis();
		unreachable.values().removeIf(expiry -> expiry <= now);
	}

	private boolean matches(Minecraft mc, BlockPos pos) {
		return blocks.contains(mc.level.getBlockState(pos).getBlock());
	}

	/** V5's vein movement: keep walking toward an out-of-reach target while aiming at it. */
	// ponytail: no jump over 1-block obstacles like V5 has; add when flat terrain stops being enough
	private void approach(Minecraft mc, LocalPlayer player) {
		attackKey.set(mc.options.keyAttack, false); // nothing in reach to be digging at
		mc.gameMode.stopDestroyBlock();
		approaching = true;
		rotations.tick(player);
		walker.walkTo(Vec3.atCenterOf(target), false);
		walker.tick(player, mc.options);
		if (++approachTicks > APPROACH_TIMEOUT_TICKS) {
			walker.release(mc.options);
			approaching = false;
			approachTicks = 0;
			abandonTarget();
		}
	}

	/** True if the crosshair is currently on {@code block}. */
	private static boolean crosshairOn(Minecraft mc, BlockPos block) {
		return mc.hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				&& hit.getBlockPos().equals(block);
	}

	/**
	 * With an empty filter, put the block under the crosshair on it so the feature
	 * works the moment it is switched on. It goes into the setting rather than a
	 * hidden field, so the user can see it in the menu, remove it, and add more.
	 */
	private boolean seedFilterFromCrosshair(Minecraft mc) {
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return false;
		}
		Block block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
		blocks.get().add(block);
		mc.player.sendOverlayMessage(Component.literal(
				"Hinekora ▸ AutoMine: added " + block.getName().getString() + " to Blocks"));
		return true;
	}

	private void nextTarget(Minecraft mc) {
		BlockPos best = bestInRadius(mc, mc.player.blockInteractionRange());
		if (best == null && approachWalk.get()) {
			best = bestInRadius(mc, approachRadius.get()); // out of reach; walk into range of it
		}

		target = best;
		targetTicks = 0;
		blockedTicks = 0;
		approachTicks = 0;
		approaching = false;
		if (best != null) {
			rotations.start(MinerTargeting.aimPoint(mc, best));
		} else {
			rotations.stop();
		}
	}

	/** Cheapest block of any filtered type within {@code radius} of the eye, or null. */
	// ponytail: one scan per filtered type; filters hold a handful of ores, not the registry
	private BlockPos bestInRadius(Minecraft mc, double radius) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getLookAngle();

		BlockPos best = null;
		double bestCost = Double.MAX_VALUE;
		for (Block type : blocks.get()) {
			BlockPos pos = MinerTargeting.best(mc, type, radius, unreachable.keySet());
			if (pos == null) {
				continue;
			}
			double cost = Targets.cost(eye, look, Vec3.atCenterOf(pos), 0);
			if (cost < bestCost) {
				bestCost = cost;
				best = pos;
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
					|| Targets.reachDistanceSq(eye, block) > reach * reach
					|| !Targets.canSee(mc, eye, blockCenter, block)) {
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
}
