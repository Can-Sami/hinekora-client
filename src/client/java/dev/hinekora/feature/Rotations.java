package dev.hinekora.feature;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Smooth rotation toward a point, stepped once per rendered frame off the real
 * frame delta. A hand on a mouse moves continuously, not in twenty jumps a
 * second, and a per-tick step only ever looked smooth because the camera lerped
 * over it; driving the profile at render rate makes the motion genuinely
 * frame-rate independent — the same flick takes the same wall-clock time at 60
 * and at 240 FPS.
 *
 * <p>Motion is a velocity profile rather than a constant turn rate: speed ramps
 * up by a fixed acceleration (deg/s²) and is capped by the speed we could still
 * brake from before arriving, which produces the accelerate / coast / decelerate
 * shape of a real flick and settles dead still on arrival. The step is also
 * never longer than the remaining error, so the aim can only ever approach the
 * target — it cannot overshoot, ring, or wobble. That matters beyond looking
 * human: a crosshair that drifts off the block for one tick makes vanilla throw
 * away the dig progress.
 *
 * <p>Two humanizing details survive from V5's controller. Every step is snapped
 * to a multiple of the sensitivity GCD, with the rounding remainder carried
 * into the next step. And a large opening flick has its path bent slightly off
 * the straight line, faded out well before arrival — a curve is only ever
 * applied to a genuine flick, never while tracking a target a couple of degrees
 * away.
 */
public final class Rotations {
	/** Seconds spent ramping to full speed; also sets how hard the arrival brakes. */
	private static final double RAMP_SECONDS = 0.2;
	/**
	 * Longest frame the profile will integrate over. An alt-tab, a chunk load or a
	 * GC pause hands us a delta of seconds, and velocity·dt over that is a teleport
	 * of the camera; capping it costs a little lag on a stutter and nothing else.
	 */
	private static final double MAX_FRAME_SECONDS = 0.1;
	/** Aimed closely enough to act, in degrees. */
	private static final double DONE_EPSILON = 0.5;
	/** Below this flick size the path stays straight; tracking never qualifies. */
	private static final double BOW_MIN_FLICK = 15;
	/** Peak bend away from the straight line, in degrees. */
	private static final double BOW_MAX = 12;
	/** The bend is back to zero once this fraction of the flick is behind us. */
	private static final double BOW_FADE_AT = 0.6;

	/** Controllers holding a target; all stepped by the one per-frame callback. */
	private static final Set<Rotations> ACTIVE = new HashSet<>();
	private static long lastFrameNanos;

	/** Degrees per second; read live so the menu setting applies mid-rotation. */
	private final DoubleSupplier speed;
	private Vec3 target;
	/** Heading target, used instead of {@link #target} when it is set. */
	private Float targetYaw;
	private float targetPitch;
	/** Degrees per second along the current error direction. */
	private double velocity;
	/** Error when the current flick began, or -1 until the first step after start. */
	private double flick = -1;
	private double bowSign;
	private double yawCarry;
	private double pitchCarry;

	public Rotations(DoubleSupplier speed) {
		this.speed = speed;
	}

	/**
	 * Step every live controller once per rendered frame. END_EXTRACTION is the
	 * earliest per-frame hook fabric-rendering-v1 offers that fires unconditionally
	 * with a level loaded: it sits at the tail of the level extraction pass, before
	 * anything is drawn. The two hooks ahead of it in the frame are conditional —
	 * AFTER_BLOCK_OUTLINE_EXTRACTION only fires when there is a block outline to
	 * extract — and every remaining one is further down the render. Registered
	 * once, from the mod initializer.
	 */
	public static void driveOnFrames() {
		LevelRenderEvents.END_EXTRACTION.register(context -> {
			long now = System.nanoTime();
			double dt = Math.min((now - lastFrameNanos) * 1e-9, MAX_FRAME_SECONDS);
			lastFrameNanos = now;
			Minecraft mc = Minecraft.getInstance();
			if (dt <= 0 || mc.player == null || mc.level == null) {
				return;
			}
			double gcd = gcd();
			for (Rotations rotations : ACTIVE) {
				rotations.frame(mc.player, gcd, dt);
			}
		});
	}

	/**
	 * Aim at a heading rather than at a place. A point target drifts as the player
	 * walks — the angle to somewhere fixed changes with every step — so anything
	 * holding a direction while moving, like a farm lane, has to say so.
	 */
	public void startAngles(float yaw, float pitch) {
		targetYaw = yaw;
		targetPitch = pitch;
		target = null;
		begin();
	}

	public void start(Vec3 point) {
		target = point;
		targetYaw = null;
		begin();
	}

	private void begin() {
		flick = -1;
		bowSign = ThreadLocalRandom.current().nextBoolean() ? 1 : -1;
		ACTIVE.add(this);
		// velocity deliberately survives: callers re-issue a drifting target every
		// few ticks, and zeroing it there would restart the ramp into a stutter
	}

	public void stop() {
		ACTIVE.remove(this);
		target = null;
		targetYaw = null;
		velocity = 0;
		flick = -1;
		yawCarry = 0;
		pitchCarry = 0;
	}

	/** Whether either kind of target is set. */
	public boolean aiming() {
		return target != null || targetYaw != null;
	}

	public boolean done(LocalPlayer player) {
		if (!aiming()) {
			return false;
		}
		double[] d = deltas(player);
		return Math.hypot(d[0], d[1]) <= settle(gcd());
	}

	/** Step the view for one rendered frame; {@code dt} is that frame's real length. */
	private void frame(LocalPlayer player, double gcd, double dt) {
		if (!aiming()) {
			return;
		}
		double[] d = deltas(player);
		double[] step = step(d[0], d[1], gcd, dt);
		if (step[0] == 0 && step[1] == 0) {
			// settled, or this frame's motion was too small to snap to a GCD unit yet:
			// touch nothing at all, so a parked crosshair is bit-for-bit still
			return;
		}
		player.setYRot((float) (player.getYRot() + step[0]));
		// vanilla clamps pitch off-grid at the poles too, so plain clamp stays legit
		player.setXRot((float) Mth.clamp(player.getXRot() + step[1], -90, 90));
		// Camera.setup aims with getViewYRot(partialTick) = rotLerp(partialTick,
		// yRotO, getYRot()). yRotO is snapshotted at the start of the tick, so once we
		// move yRot mid-tick the camera spends the rest of that tick interpolating
		// toward a rotation we have already left — a visible rubber-band on top of our
		// own motion. Back-filling it collapses the lerp onto the value we just set.
		// Both fields are public on Entity, so no accessor mixin is needed.
		player.yRotO = player.getYRot();
		player.xRotO = player.getXRot();
		// Nothing else needs this: Player.aiStep copies yRot into yHeadRot once a tick
		// and the body eases toward the head from there, so the model can only trail by
		// a tick — it cannot jitter.
	}

	/**
	 * The {yaw, pitch} degrees to turn over {@code dt} seconds for the given error.
	 * Pure math on the controller state, no Minecraft types, so {@link #main} can
	 * drive it.
	 */
	private double[] step(double yawError, double pitchError, double gcd, double dt) {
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

		double top = Math.max(speed.getAsDouble(), 1);
		double accel = top / RAMP_SECONDS;
		velocity = Math.min(Math.min(velocity + accel * dt, top), Math.sqrt(2 * accel * distance));
		double amount = Math.min(velocity * dt, distance);

		double bow = bow(distance);
		double cos = Math.cos(bow);
		double sin = Math.sin(bow);
		double ux = yawError / distance;
		double uy = pitchError / distance;
		double yaw = amount * (ux * cos - uy * sin) + yawCarry;
		double pitch = amount * (ux * sin + uy * cos) + pitchCarry;

		// The carry is what makes this work at render rate at all: at 200 FPS a single
		// frame of a slow turn is a fraction of one GCD unit, so every frame would
		// round to zero and the rotation would stall dead instead of moving. Carrying
		// the remainder lets those sub-unit frames add up until they spend a real unit.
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
		if (targetYaw != null) {
			return new double[] {
					Mth.wrapDegrees(targetYaw - player.getYRot()),
					targetPitch - player.getXRot() };
		}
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
			// the same flick at 30 and at 240 FPS: many small steps must take the same
			// wall-clock time as few large ones, or the motion is still tick-shaped.
			// Tolerance is a tenth plus one frame of the slow rate, which is the
			// resolution the coarse run can even be measured at
			double slowFrame = 1 / 30.0;
			double slow = flick(gcd, slowFrame);
			double fast = flick(gcd, 1 / 240.0);
			check(Math.abs(slow - fast) <= 0.1 * slow + slowFrame,
					"flick is frame-rate dependent: " + slow + "s at 30 FPS vs " + fast + "s at 240 FPS");

			// a target drifting like a walking player: tracked, never chased in circles
			double dt = 1 / 144.0;
			Rotations t = new Rotations(() -> 400);
			double error = 0;
			double worst = 0;
			for (int i = 0; i < 10 / dt; i++) {
				error += 8 * dt; // the block slides off the crosshair as the player walks
				error -= t.step(error, 0, gcd, dt)[0];
				if (i > 1 / dt) {
					worst = Math.max(worst, error);
					check(error > -gcd, "tracking overshot past the target: " + error);
				}
			}
			check(worst < 3, "tracking error grew to " + worst);
		}
		System.out.println("Rotations self-check ok");
	}

	/** Seconds a fixed flick takes when stepped at a fixed frame length. */
	private static double flick(double gcd, double dt) {
		Rotations r = new Rotations(() -> 400);
		r.bowSign = 1;

		double yaw = 90;
		double pitch = -25;
		double previous = Math.hypot(yaw, pitch);
		int frames = 0;
		while (Math.hypot(yaw, pitch) > settle(gcd)) {
			double[] s = r.step(yaw, pitch, gcd, dt);
			yaw -= s[0];
			pitch -= s[1];
			double now = Math.hypot(yaw, pitch);
			// non-strict: at a high frame rate a frame's motion is smaller than one GCD
			// unit and legitimately emits nothing, which is what the carry is for
			check(now <= previous + 1e-9, "flick moved away from the target after " + frames + " frames");
			// no overshoot: the move is never longer than the error it is closing,
			// give or take the half-unit the GCD snap is allowed to round by
			check(Math.hypot(s[0], s[1]) <= previous + gcd, "flick overshot the target");
			previous = now;
			check(++frames * dt < 10, "flick never converged");
		}
		check(frames * dt > 0.3, "flick had no ease-in/ease-out, took " + frames * dt + "s");
		check(r.step(yaw, pitch, gcd, dt)[0] == 0, "wobbles after settling");
		check(r.step(yaw, pitch, gcd, dt)[1] == 0, "wobbles after settling");
		return frames * dt;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException(message);
		}
	}
}
