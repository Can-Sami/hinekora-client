package dev.hinekora.feature;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Smooth rotation toward a point, stepped once per tick (the camera lerps
 * between ticks by itself, so a per-tick step renders smoothly as long as the
 * step sizes vary smoothly).
 *
 * <p>Motion is a velocity profile rather than a constant turn rate: speed ramps
 * up by a fixed acceleration and is capped by the speed we could still brake
 * from before arriving, which produces the accelerate / coast / decelerate
 * shape of a real flick and settles dead still on arrival. The step is also
 * never longer than the remaining error, so the aim can only ever approach the
 * target — it cannot overshoot, ring, or wobble. That matters beyond looking
 * human: a crosshair that drifts off the block for one tick makes vanilla throw
 * away the dig progress.
 *
 * <p>Two humanizing details survive from V5's controller. Every step is snapped
 * to a multiple of the sensitivity GCD, with the rounding remainder carried
 * into the next step so slow tracking is not quantized away. And a large
 * opening flick has its path bent slightly off the straight line, faded out
 * well before arrival — a curve is only ever applied to a genuine flick, never
 * while tracking a target a couple of degrees away.
 */
public final class Rotations {
	private static final double TICK_SECONDS = 0.05;
	/** Ticks spent ramping to full speed; also sets how hard the arrival brakes. */
	private static final int RAMP_TICKS = 4;
	/** Aimed closely enough to act, in degrees. */
	private static final double DONE_EPSILON = 0.5;
	/** Below this flick size the path stays straight; tracking never qualifies. */
	private static final double BOW_MIN_FLICK = 15;
	/** Peak bend away from the straight line, in degrees. */
	private static final double BOW_MAX = 12;
	/** The bend is back to zero once this fraction of the flick is behind us. */
	private static final double BOW_FADE_AT = 0.6;

	/** Degrees per second; read live so the menu setting applies mid-rotation. */
	private final DoubleSupplier speed;
	private Vec3 target;
	/** Degrees per tick along the current error direction. */
	private double velocity;
	/** Error when the current flick began, or -1 until the first tick after start. */
	private double flick = -1;
	private double bowSign;
	private double yawCarry;
	private double pitchCarry;

	public Rotations(DoubleSupplier speed) {
		this.speed = speed;
	}

	public void start(Vec3 point) {
		target = point;
		flick = -1;
		bowSign = ThreadLocalRandom.current().nextBoolean() ? 1 : -1;
		// velocity deliberately survives: callers re-issue a drifting target every
		// few ticks, and zeroing it there would restart the ramp into a stutter
	}

	public void stop() {
		target = null;
		velocity = 0;
		flick = -1;
		yawCarry = 0;
		pitchCarry = 0;
	}

	public boolean done(LocalPlayer player) {
		if (target == null) {
			return false;
		}
		double[] d = deltas(player);
		return Math.hypot(d[0], d[1]) <= settle(gcd());
	}

	/** Step the player's view toward the target; call once per tick. */
	public void tick(LocalPlayer player) {
		if (target == null) {
			return;
		}
		double[] d = deltas(player);
		double[] step = step(d[0], d[1], gcd());
		player.setYRot((float) (player.getYRot() + step[0]));
		// vanilla clamps pitch off-grid at the poles too, so plain clamp stays legit
		player.setXRot((float) Mth.clamp(player.getXRot() + step[1], -90, 90));
	}

	/**
	 * The {yaw, pitch} degrees to turn this tick for the given error. Pure math on
	 * the controller state, no Minecraft types, so {@link #main} can drive it.
	 */
	private double[] step(double yawError, double pitchError, double gcd) {
		double distance = Math.hypot(yawError, pitchError);
		if (flick < 0) {
			flick = distance;
		}
		if (distance <= settle(gcd)) {
			// inside the deadzone nothing is emitted at all: a residual smaller than
			// one GCD unit could otherwise only be spent by rounding up and stepping
			// back, which is exactly the half-unit wobble we are here to avoid
			velocity = 0;
			yawCarry = 0;
			pitchCarry = 0;
			return new double[2];
		}

		double perTick = Math.max(speed.getAsDouble(), 1) * TICK_SECONDS;
		double accel = perTick / RAMP_TICKS;
		velocity = Math.min(Math.min(velocity + accel, perTick), Math.sqrt(2 * accel * distance));
		double amount = Math.min(velocity, distance);

		double bow = bow(distance);
		double cos = Math.cos(bow);
		double sin = Math.sin(bow);
		double ux = yawError / distance;
		double uy = pitchError / distance;
		double yaw = amount * (ux * cos - uy * sin) + yawCarry;
		double pitch = amount * (ux * sin + uy * cos) + pitchCarry;

		double yawStep = Math.round(yaw / gcd) * gcd;
		double pitchStep = Math.round(pitch / gcd) * gcd;
		yawCarry = yaw - yawStep;
		pitchCarry = pitch - pitchStep;
		return new double[] { yawStep, pitchStep };
	}

	/**
	 * How far to bend the step off the straight line, in radians. Measured against
	 * the error captured when the flick started and never re-captured: the old
	 * controller ratcheted that reference up as the player walked, which swung the
	 * offset around every tick and was the visible jitter.
	 */
	private double bow(double distance) {
		if (flick < BOW_MIN_FLICK) {
			return 0;
		}
		double progress = Math.min(Math.max(1 - distance / flick, 0), 1);
		if (progress >= BOW_FADE_AT) {
			return 0;
		}
		return bowSign * Math.toRadians(BOW_MAX) * Math.sin(progress / BOW_FADE_AT * Math.PI);
	}

	/** Deadzone, never smaller than one GCD unit or the snap could not land in it. */
	private static double settle(double gcd) {
		return Math.max(DONE_EPSILON, gcd);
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

	/** Self-check for the step math: no world, no player, no Minecraft objects. */
	public static void main(String[] args) {
		for (double gcd : new double[] { 0.15, 0.61 }) { // sensitivity 0.5 and 1.0
			Rotations r = new Rotations(() -> 400);
			r.bowSign = 1;

			double yaw = 90;
			double pitch = -25;
			double previous = Math.hypot(yaw, pitch);
			int ticks = 0;
			while (Math.hypot(yaw, pitch) > settle(gcd)) {
				double[] s = r.step(yaw, pitch, gcd);
				yaw -= s[0];
				pitch -= s[1];
				double now = Math.hypot(yaw, pitch);
				check(now < previous, "flick stopped converging at tick " + ticks);
				previous = now;
				check(++ticks < 200, "flick never converged");
			}
			check(ticks > 6, "flick had no ease-in/ease-out, took " + ticks + " ticks");
			check(r.step(yaw, pitch, gcd)[0] == 0, "wobbles after settling");
			check(r.step(yaw, pitch, gcd)[1] == 0, "wobbles after settling");

			// a target drifting like a walking player: tracked, never chased in circles
			Rotations t = new Rotations(() -> 400);
			double error = 0;
			double worst = 0;
			for (int i = 0; i < 200; i++) {
				error += 0.4; // the block slides off the crosshair as the player walks
				error -= t.step(error, 0, gcd)[0];
				if (i > 20) {
					worst = Math.max(worst, error);
					check(error > -gcd, "tracking overshot past the target: " + error);
				}
			}
			check(worst < 3, "tracking error grew to " + worst);
		}
		System.out.println("Rotations self-check ok");
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException(message);
		}
	}
}
