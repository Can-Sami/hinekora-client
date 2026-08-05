package dev.hinekora.route;

import dev.hinekora.feature.Rotations;
import dev.hinekora.util.Keys;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.function.DoubleSupplier;

/**
 * Walks a recorded {@link Route} point by point, steering with the shared
 * rotation controller and holding the movement keys through {@link Keys}.
 *
 * <p>The part that matters is not the walking, it is what happens when the
 * walking stops working. V5's recovery ladder is what a confused human does, in
 * the same order: first assume it is a step and jump, then assume the corner is
 * being cut and aim straight at the point instead of past it, then assume the
 * player is wedged in a pocket and back out of it. Only after all three does
 * the point get skipped. Without that, a snag on a fence post is a silent
 * softlock, and pushing into a wall forever is the single most bot-looking
 * thing a macro can do.
 */
public final class RouteWalker {
	/** Close enough to count as arrived, horizontally, in blocks. */
	private static final double ARRIVED = 1.0;
	/** Below this much progress per tick while on the ground, we are stuck. */
	private static final double PROGRESS_EPSILON = 0.02;
	/** Ticks wedged before each rung of the recovery ladder fires. */
	private static final int JUMP_AT = 10;
	private static final int STRAIGHTEN_AT = 22;
	private static final int BACK_OUT_AT = 44;
	private static final int SKIP_AT = 70;
	/** How long the back-out rung holds the reverse key. */
	private static final int BACK_OUT_TICKS = 15;

	private final Keys keys = new Keys();
	private final Rotations rotations;
	private List<Vec3> points = List.of();
	private int index;
	private int stuckTicks;
	private int backingOutUntil;
	private int ticks;
	private double lastDistance = Double.MAX_VALUE;
	private boolean finished = true;

	public RouteWalker(DoubleSupplier rotationSpeed) {
		this.rotations = new Rotations(rotationSpeed);
	}

	public void start(Route route) {
		points = route.points();
		index = 0;
		stuckTicks = 0;
		backingOutUntil = 0;
		lastDistance = Double.MAX_VALUE;
		finished = points.isEmpty();
		aim();
	}

	public void stop(Minecraft mc) {
		finished = true;
		points = List.of();
		rotations.stop();
		keys.release(mc.options);
	}

	public boolean finished() {
		return finished;
	}

	/** Index of the point being walked to, for a status readout. */
	public int leg() {
		return index;
	}

	public int legs() {
		return points.size();
	}

	public Vec3 destination() {
		return finished || index >= points.size() ? null : points.get(index);
	}

	/** Step the walk; call once per client tick while the route should be running. */
	public void tick(Minecraft mc) {
		if (finished) {
			return;
		}
		LocalPlayer player = mc.player;
		Vec3 target = points.get(index);
		double distance = Math.hypot(target.x - player.getX(), target.z - player.getZ());
		ticks++;

		if (distance <= ARRIVED) {
			advance(mc);
			return;
		}

		// Progress, not speed, decides stuck: a player sliding along a wall still has
		// speed but is getting no closer, and that is the case a speed test misses.
		if (lastDistance - distance < PROGRESS_EPSILON && player.onGround()) {
			stuckTicks++;
		} else {
			stuckTicks = 0;
		}
		lastDistance = distance;

		if (stuckTicks > SKIP_AT) {
			advance(mc); // three rungs of recovery and still nowhere; this point is unreachable
			return;
		}

		// Aim past the point on a clear run so the turn stays gentle, and straight at
		// it once stuck, because cutting the corner is one of the things that snags.
		boolean straighten = stuckTicks > STRAIGHTEN_AT;
		rotations.start(new Vec3(target.x, player.getEyePosition().y, target.z));

		if (ticks < backingOutUntil) {
			keys.hold(mc.options, false, true, false, false);
			return;
		}
		if (stuckTicks > BACK_OUT_AT) {
			backingOutUntil = ticks + BACK_OUT_TICKS;
			stuckTicks = STRAIGHTEN_AT; // give the straightened aim another go afterwards
			return;
		}

		keys.hold(mc.options, true, false, false, false);
		keys.sprint(mc.options, !straighten && distance > 4);
		if (stuckTicks > JUMP_AT) {
			keys.jumpIfStuck(player, mc.options);
		}
	}

	private void advance(Minecraft mc) {
		index++;
		stuckTicks = 0;
		backingOutUntil = 0;
		lastDistance = Double.MAX_VALUE;
		if (index >= points.size()) {
			stop(mc);
		} else {
			aim();
		}
	}

	private void aim() {
		if (!finished && index < points.size()) {
			rotations.start(points.get(index));
		}
	}
}
