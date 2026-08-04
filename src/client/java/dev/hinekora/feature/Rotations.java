package dev.hinekora.feature;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Smooth rotation toward a point, ported from V5's rotation controller:
 * fixed degrees-per-second speed, damping near the target, and a faint
 * sine-curve offset so the path bows instead of tracking a straight line.
 */
public final class Rotations {
	private static final double DAMPING_DIST = 60; // start slowing inside this many degrees
	private static final double DONE_EPSILON = 0.5;
	private static final double TICK_SECONDS = 0.05;
	private static final double CURVE_STRENGTH = 0.18;

	/** Degrees per second; read live so the menu setting applies mid-rotation. */
	private final DoubleSupplier speed;
	private Vec3 target;
	private double initialDistance;
	private double curveSeed;

	public Rotations(DoubleSupplier speed) {
		this.speed = speed;
	}

	public void start(Vec3 point) {
		target = point;
		initialDistance = 0;
		curveSeed = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
	}

	public void stop() {
		target = null;
	}

	public boolean done(LocalPlayer player) {
		return target != null && distance(deltas(player)) <= DONE_EPSILON;
	}

	/** Step the player's view toward the target; call once per tick. */
	public void tick(LocalPlayer player) {
		if (target == null) {
			return;
		}
		double[] d = deltas(player);
		double distance = distance(d);
		if (distance <= DONE_EPSILON) {
			return;
		}
		if (distance > initialDistance) {
			initialDistance = distance;
		}
		double damping = Math.sqrt(Math.min(distance / DAMPING_DIST, 1));
		double step = (speed.getAsDouble() * damping + 10) * TICK_SECONDS;
		double ratio = Math.min(distance, step) / distance;
		double progress = 1 - distance / initialDistance;
		double strength = initialDistance * CURVE_STRENGTH * Math.sin(progress * Math.PI) * (1 - progress);
		double gcd = gcd();
		double yawStep = Math.round((d[0] + Math.cos(curveSeed) * strength) * ratio / gcd) * gcd;
		double pitchStep = Math.round((d[1] + Math.sin(curveSeed) * strength) * ratio / gcd) * gcd;
		player.setYRot((float) (player.getYRot() + yawStep));
		// vanilla clamps pitch off-grid at the poles too, so plain clamp stays legit
		player.setXRot((float) Mth.clamp(player.getXRot() + pitchStep, -90, 90));
	}

	/**
	 * The smallest view change a real mouse can make at the current sensitivity
	 * (vanilla turns the cursor delta into f³·8 · 0.15 degrees, f = sens·0.6+0.2).
	 * Snapping every step to a multiple of it makes the path indistinguishable
	 * from mouse input; a delta on no multiple of the GCD is a rotation tell.
	 */
	private static double gcd() {
		double f = Minecraft.getInstance().options.sensitivity().get() * 0.6 + 0.2;
		return f * f * f * 1.2;
	}

	/** {yawDelta, pitchDelta} from the player's current view to the target. */
	private double[] deltas(LocalPlayer player) {
		double dx = target.x - player.getX();
		double dy = target.y - player.getEyePosition().y;
		double dz = target.z - player.getZ();
		double yaw = Math.toDegrees(Math.atan2(-dx, dz));
		double pitch = Math.toDegrees(Math.atan2(-dy, Math.hypot(dx, dz)));
		return new double[] { Mth.wrapDegrees(yaw - player.getYRot()), pitch - player.getXRot() };
	}

	private static double distance(double[] deltas) {
		return Math.hypot(deltas[0], deltas[1]);
	}
}
