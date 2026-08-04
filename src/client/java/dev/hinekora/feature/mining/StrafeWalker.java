package dev.hinekora.feature.mining;

import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Holds the movement keys to shuffle the player toward a ground position,
 * ported from V5's MINE_STRAFE state. Sneaks the whole way so a mis-aimed walk
 * can't step off a ledge. The keys are relative to the player's yaw, which the
 * rotation controller keeps turning, so they are recomputed every tick.
 */
final class StrafeWalker {
	/** Close enough to stop; any tighter and the keys chatter on and off. */
	private static final double ARRIVED = 0.35;
	/** Ignore a direction whose component is smaller than this, in blocks. */
	private static final double DEADZONE = 0.15;
	/** Sneak inside this distance; V5 unsneaks only for large moves (its 5.5 threshold). */
	private static final double SNEAK_WITHIN = 5.5;

	private Vec3 target;
	private boolean sneakAll;
	/** True only while our own key presses are active, so release() can't eat the player's. */
	private boolean holding;

	void walkTo(Vec3 destination) {
		walkTo(destination, true);
	}

	void walkTo(Vec3 destination, boolean sneakWholeWay) {
		target = destination;
		sneakAll = sneakWholeWay;
	}

	boolean walking() {
		return target != null;
	}

	boolean arrived(LocalPlayer player) {
		return target == null || Math.hypot(target.x - player.getX(), target.z - player.getZ()) <= ARRIVED;
	}

	void tick(LocalPlayer player, Options options) {
		if (arrived(player)) {
			release(options);
			return;
		}
		double dx = target.x - player.getX();
		double dz = target.z - player.getZ();
		double[] move = project(dx, dz, player.getYRot());

		holding = true;
		options.keyUp.setDown(move[0] > DEADZONE);
		options.keyDown.setDown(move[0] < -DEADZONE);
		options.keyRight.setDown(move[1] > DEADZONE);
		options.keyLeft.setDown(move[1] < -DEADZONE);
		options.keyShift.setDown(sneakAll || Math.hypot(dx, dz) <= SNEAK_WITHIN);
	}

	/**
	 * Splits a world-space horizontal delta into {forward, right} relative to a
	 * yaw. Minecraft's yaw 0 faces +Z, so facing is (-sin, cos) and right is that
	 * turned a quarter clockwise, (-cos, -sin).
	 */
	static double[] project(double dx, double dz, float yRot) {
		double yaw = Math.toRadians(yRot);
		return new double[] {
				-dx * Math.sin(yaw) + dz * Math.cos(yaw),
				-dx * Math.cos(yaw) - dz * Math.sin(yaw),
		};
	}

	/** Drop every key we hold. Must run on any exit path or the player walks off on their own. */
	void release(Options options) {
		target = null;
		if (!holding) {
			return; // keys are the player's own right now; clearing them would freeze manual movement
		}
		holding = false;
		options.keyUp.setDown(false);
		options.keyDown.setDown(false);
		options.keyLeft.setDown(false);
		options.keyRight.setDown(false);
		options.keyShift.setDown(false);
	}
}
