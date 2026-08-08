package dev.hinekora.feature.farming;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.route.Route;
import dev.hinekora.route.RouteWalker;
import dev.hinekora.safety.Watchdog;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Timing;
import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Walks a crop lane with attack held, turns at the end of it, repeats. V5 ships
 * twelve farming macros — S-shape, W/S rows, A/D rows, cocoa, cane, melon — that
 * are one loop with different keys, so they live here as the Layout setting
 * instead. The plot shape is what the player picks; the keys follow from it.
 *
 * <p>The end of a lane is found by stall detection rather than by counting
 * blocks or ticks: the player wedges against the plot wall and stops moving,
 * which is what a human notices too. Every lane change waits a fresh randomized
 * millisecond delay, so no two turns take the same time and the loop never
 * settles onto a tick-multiple cadence.
 */
public class AutoFarmer extends Feature {
	private enum Move { FORWARD, BACK, LEFT, RIGHT, NONE }

	private static final String S_SHAPE = "S-shape";
	private static final String ROW_SHUTTLE = "Row shuttle";
	private static final String SIDE_SHUTTLE = "Side shuttle";
	private static final String FORWARD_S = "Forward S";
	private static final String TWO_ANGLE = "Two-angle";

	/** Per layout, in the order they are offered: {lane, opposite lane, turn}. */
	private static final Move[][] LAYOUTS = {
			{ Move.LEFT, Move.RIGHT, Move.FORWARD },
			{ Move.FORWARD, Move.BACK, Move.NONE },
			{ Move.LEFT, Move.RIGHT, Move.NONE },
			// ponytail: side-step is always left; a mirrored farm just starts from the other side
			{ Move.FORWARD, Move.BACK, Move.LEFT },
			// two-angle: the lane never changes key, only where the player faces
			{ Move.FORWARD, Move.FORWARD, Move.NONE },
	};

	/** Below this the correction is finer than the aim jitter, so it stops. */
	private static final double SETTLE_EPSILON = 0.4;
	/** A hand takes two or three goes at an angle — never one, never a dozen. */
	private static final int MIN_CORRECTIONS = 2;
	private static final int MAX_CORRECTIONS = 3;
	/** One client tick, in seconds, so a per-second turn rate can be stepped per tick. */
	private static final double TICK_SECONDS = 0.05;
	/** Consecutive wedged ticks before the lane counts as over; a crop stem can stall one tick. */
	private static final int STALL_TICKS = 2;
	/** How far the side-step carries us into the next lane. One row, one block. */
	private static final double ROW_STEP = 1.0;
	/** Never hold the step longer than this, in case the way into the next row is blocked. */
	private static final long TURN_TIMEOUT_MS = 900;
	private static final long TURN_MIN_MS = 120;
	private static final long TURN_MAX_MS = 320;
	/** After a turn the player is still peeling off the wall, so stall checks stay off this long. */
	private static final long SETTLE_MIN_MS = 200;
	private static final long SETTLE_MAX_MS = 380;
	/** Route replayed to get from the warp back to the plot; record it as this name. */
	private static final String RETURN_ROUTE = "farm";
	/** Noticing the plot has run out, and reaching for the keyboard, takes a moment. */
	private static final long LEAVE_MIN_MS = 500;
	private static final long LEAVE_MAX_MS = 2600;
	/** A server switch takes a second or two, and the ground has to load in. */
	private static final long WARP_SETTLE_MIN_MS = 2000;
	private static final long WARP_SETTLE_MAX_MS = 3600;
	private static final long RESUME_MIN_MS = 300;
	private static final long RESUME_MAX_MS = 1100;

	/** Where the macro is in the lap: farming the plot, or on its way back to the start. */
	private enum Trip { FARMING, LEAVING, WARPING, RETURNING }

	private final Setting.Choice layout = choiceSetting("Layout",
			"The shape of the plot you are standing in", List.of(
					new Setting.Choice.Option(S_SHAPE,
							"Strafe a row, step forward one row, strafe back the other way"),
					new Setting.Choice.Option(ROW_SHUTTLE,
							"Run forward to the end of one row and back again, no lane change"),
					new Setting.Choice.Option(SIDE_SHUTTLE,
							"Strafe left to the end of one row and right back again"),
					new Setting.Choice.Option(FORWARD_S,
							"Run a lane forward, side-step one lane, run the next one backward"),
					new Setting.Choice.Option(TWO_ANGLE,
							"Always forward, alternating between the two angles below")));
	private final Setting.Num angleA = numSetting("Angle A",
			"First heading for the two-angle layout", 60, -180, 180, 5, "°");
	private final Setting.Num angleB = numSetting("Angle B",
			"Second heading for the two-angle layout", 120, -180, 180, 5, "°");
	private final Setting.Num turnSpeed = numSetting("Turn speed",
			"How fast the camera swings between headings", 200, 60, 540, 20, "°/s");
	private final Setting.Num aimJitter = numSetting("Aim jitter",
			"How far off the exact heading each lane may sit", 1.0, 0, 5, 0.1, "°");
	private final Setting.Num driftJitter = numSetting("Walk drift",
			"How much the aim wanders while walking a lane", 0.4, 0, 3, 0.1, "°");
	private final Setting.Num driftEvery = numSetting("Drift interval",
			"Seconds between those wanders", 3, 1, 15, 0.5, "s");
	private final Setting.Num overshoot = numSetting("Overshoot",
			"How far past the heading a turn carries before correcting back", 18, 0, 60, 0.5, "°");
	private final Setting.Num overshootDecay = numSetting("Correction damping",
			"How much of the miss each correction leaves behind; lower settles sooner",
			0.3, 0.1, 0.7, 0.05, "");
	private final Setting.Bool walkThroughTurns = boolSetting("Walk through turns",
			"Keep moving while the camera swings, instead of stopping to turn", true);
	private final Setting.Num anticipate = numSetting("Turn early",
			"Start the turn this far before the corner; 0 waits for the bump", 1.0, 0, 3, 0.1, "blocks");
	private final Setting.Num plotLength = numSetting("Plot length",
			"Warp back once the pass has run this far from where it started; 0 never warps",
			0, 0, 200, 5, "blocks");
	private final Setting.Choice warpCommand = choiceSetting("Warp home",
			"Command used to get back to the plot when the pass ends", List.of(
					new Setting.Choice.Option("/warp garden", "The Garden"),
					new Setting.Choice.Option("/warp home", "Your private island"),
					new Setting.Choice.Option("/warp hub", "The hub"),
					new Setting.Choice.Option("/is", "Island, the short way")));
	private final Setting.Bool lockYaw = boolSetting("Lock yaw",
			"Hold the yaw you enabled at, and the pitch below, for the whole run", true);
	private final Setting.Num pitch = numSetting("Pitch",
			"View angle while farming; positive looks down at the crops", 0, -90, 90, 1, "°");

	private final Keys keys = new Keys();
	private final Rotations rotations = new Rotations(() -> turnSpeed.get());
	/** Where this lane is actually aimed: the heading plus its jitter. */
	private float legTarget = Float.NaN;
	/**
	 * Signed degrees the aim is still deliberately off the leg's heading. Set to
	 * the full overshoot when a turn starts, then flipped and shrunk on each
	 * arrival until it is small enough to stop caring about.
	 */
	private float settleError;
	/** Corrections left in the current turn, so a soft damping cannot dither forever. */
	private int settleLeft;
	private final Timing drift = new Timing();
	/** Times the turn itself, then the grace that follows it; only one is ever running. */
	private final Timing gate = new Timing();
	private float laneYaw = Float.NaN;
	private boolean reversed;
	private boolean turning;
	/** Where the current side-step began, so it ends after a row rather than after a timer. */
	private Vec3 turnStart;
	private long turnDeadline;
	private int stallTicks;
	private Trip trip = Trip.FARMING;
	/** Times the leave pause, the warp settle and the resume grace; only one runs at a time. */
	private final Timing trek = new Timing();
	private final RouteWalker walker = new RouteWalker(() -> turnSpeed.get());
	/** Where this pass began, and how far it may run before turning back. */
	private Vec3 passStart;
	private double passLimit;

	public AutoFarmer() {
		super("AutoFarm", Category.FARMING, "Farms a lane and turns at the end of it", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		Options options = mc.options;
		if (mc.screen != null) {
			idle(options);
			// re-armed every tick the GUI is up, so it becomes a resume grace once it closes
			gate.schedule(SETTLE_MIN_MS, SETTLE_MAX_MS);
			return;
		}
		if (trip != Trip.FARMING) {
			roundTrip(mc);
			return;
		}
		if (passStart == null) {
			startPass(player);
		}

		if (Float.isNaN(laneYaw)) {
			// The grid layouts wedge into an axis-aligned wall, and a few degrees off means
			// sliding along it forever instead — so their heading is snapped. The two-angle
			// layout is deliberately off-axis and takes its heading from the settings.
			laneYaw = twoAngle() ? legYaw() : Math.round(player.getYRot() / 90f) * 90f;
		}
		// while another feature is steering, holding an absolute angle would just fight it
		if (lockYaw.get() && !otherFeatureRotating()) {
			aimLane(mc, Float.isNaN(legTarget));
		}
		attack(options, true);

		Move[] plan = LAYOUTS[layout.index()];
		if (turning) {
			if (twoAngle()) {
				// No key change and no side-step: the next lane is the same walk on the
				// other heading, which is what makes this layout one long diagonal loop.
				// Whether to keep walking through the swing is the whole difference
				// between turning like a person and stopping to aim like a turret — and
				// it is safe here because stall detection only runs on the lane branch,
				// so pushing into the corner mid-turn cannot trigger a second turn.
				if (walkThroughTurns.get()) {
					hold(options, plan[0]);
				} else {
					keys.release(options);
				}
				aimLane(mc, false);
				if (!settling() && rotations.done(player) && gate.ready()) {
					turning = false;
					gate.schedule(SETTLE_MIN_MS, SETTLE_MAX_MS);
				}
				return;
			}
			hold(options, plan[2]);
			// the step ends after a row's worth of ground, not after a timer: a random
			// duration would make the row spacing random too, and the drift accumulates
			boolean stepped = plan[2] == Move.NONE
					|| turnStart == null
					|| turnStart.distanceTo(player.position()) >= ROW_STEP
					|| System.currentTimeMillis() > turnDeadline
					|| Keys.stuck(player);
			if (stepped && gate.ready()) {
				turning = false;
				turnStart = null;
				reversed = !reversed;
				gate.schedule(SETTLE_MIN_MS, SETTLE_MAX_MS);
			}
			return;
		}

		hold(options, reversed ? plan[1] : plan[0]);
		if (!gate.ready() || !(Keys.stuck(player) || cornerAhead(mc, player))) {
			stallTicks = 0; // still settling, or still moving: the lane isn't over
			return;
		}
		if (++stallTicks < STALL_TICKS) {
			return;
		}
		stallTicks = 0;
		if (endOfPass(player)) {
			return;
		}
		turning = true;
		if (twoAngle()) {
			reversed = !reversed; // flip first, so the swing already aims at the new leg
			aimLane(mc, true);
		}
		turnStart = player.position();
		turnDeadline = System.currentTimeMillis() + TURN_TIMEOUT_MS;
		gate.schedule(TURN_MIN_MS, TURN_MAX_MS);
	}

	/**
	 * Whether the pass has run its length, and if so, start heading home.
	 *
	 * <p>Called only where a lane ends, never the moment the distance is crossed.
	 * Leaving from a corner is both where a person would stop and the least
	 * repeatable place to do it: the corner already lands somewhere different
	 * every lap, so the warp is never sent twice from the same block.
	 */
	private boolean endOfPass(LocalPlayer player) {
		if (plotLength.get() <= 0 || passStart == null
				|| Math.hypot(player.getX() - passStart.x, player.getZ() - passStart.z) < passLimit) {
			return false;
		}
		trip = Trip.LEAVING;
		trek.schedule(LEAVE_MIN_MS, LEAVE_MAX_MS);
		return true;
	}

	/** Off the plot, warp home, walk back to the start, farm again. */
	private void roundTrip(Minecraft mc) {
		switch (trip) {
			case LEAVING -> {
				idle(mc.options); // hands off the keys, the way they would be to type
				if (trek.ready()) {
					// the teleport this asks for lands seconds later, long after the
					// ordinary command grace would have run out
					Watchdog.grace(Watchdog.COMMAND_GRACE_MS);
					mc.player.connection.sendCommand(warpCommand.get().substring(1));
					trip = Trip.WARPING;
					trek.schedule(WARP_SETTLE_MIN_MS, WARP_SETTLE_MAX_MS);
				}
			}
			case WARPING -> {
				idle(mc.options);
				if (!trek.ready()) {
					return;
				}
				// Most warps drop you where the plot starts, so there is nothing to walk.
				// A route is for the ones that do not — record one only if you need it.
				Route home = Route.find(RETURN_ROUTE);
				if (home == null) {
					trip = Trip.FARMING;
					startPass(mc.player);
					gate.schedule(RESUME_MIN_MS, RESUME_MAX_MS);
					return;
				}
				walker.start(home);
				trip = Trip.RETURNING;
			}
			case RETURNING -> {
				walker.tick(mc);
				if (walker.finished()) {
					walker.stop(mc);
					trip = Trip.FARMING;
					startPass(mc.player);
					gate.schedule(RESUME_MIN_MS, RESUME_MAX_MS);
				}
			}
			default -> {
			}
		}
	}

	/**
	 * Start a fresh pass from here. Its length is drawn anew each lap, so the plot
	 * is not abandoned at the same distance — and therefore not at the same spot —
	 * twice running.
	 */
	private void startPass(LocalPlayer player) {
		passStart = player.position();
		passLimit = plotLength.get() * ThreadLocalRandom.current().nextDouble(0.92, 1.06);
		laneYaw = Float.NaN;
		legTarget = Float.NaN;
		settleError = 0;
		settleLeft = 0;
		reversed = false;
		turning = false;
		turnStart = null;
		stallTicks = 0;
	}

	/**
	 * How far this pass has run, against the length that ends it. With no length
	 * set it is just the distance, which is how you find out what to set: farm to
	 * the far end of the plot once and read the number off.
	 */
	@Override
	public String status() {
		if (trip != Trip.FARMING) {
			return trip == Trip.RETURNING
					? "walking back " + (walker.leg() + 1) + "/" + walker.legs()
					: "warping home";
		}
		LocalPlayer player = Minecraft.getInstance().player;
		if (passStart == null || player == null) {
			return "";
		}
		long run = Math.round(Math.hypot(player.getX() - passStart.x, player.getZ() - passStart.z));
		return plotLength.get() > 0 ? run + "/" + Math.round(plotLength.get()) + " blocks"
				: run + " blocks";
	}

	@Override
	public boolean expectsWorldChange() {
		return trip != Trip.FARMING;
	}

	private void say(LocalPlayer player, String message) {
		player.sendSystemMessage(Component.literal("Hinekora ▸ AutoFarm: " + message));
	}

	/** True while the layout steers by heading rather than by which key is held. */
	private boolean twoAngle() {
		return layout.is(TWO_ANGLE);
	}

	/** The heading the two-angle layout should be on for the current leg. */
	private float legYaw() {
		return (reversed ? angleB : angleA).get().floatValue();
	}

	/**
	 * Whether the corner is close enough to start turning for.
	 *
	 * <p>A person does not walk into a wall and then react; they see it coming and
	 * are already turning as they arrive. Anticipating naively would break this
	 * farm though: the diagonal leg meets the end wall long before the corner, and
	 * turning there would abandon the slide that advances the lane. So the ray
	 * only goes out once the player is ALREADY scrubbing a wall, and it goes along
	 * the direction they are still sliding — which is the corner, and nothing else.
	 */
	private boolean cornerAhead(Minecraft mc, LocalPlayer player) {
		double look = anticipate.get();
		if (look <= 0 || !player.horizontalCollision) {
			return false;
		}
		Vec3 motion = player.getDeltaMovement();
		double speed = Math.hypot(motion.x, motion.z);
		if (speed < 0.01) {
			return false; // already stopped; the ordinary stall test owns this
		}
		Vec3 eye = player.getEyePosition();
		Vec3 ahead = eye.add(motion.x / speed * look, 0, motion.z / speed * look);
		return mc.level.clip(new ClipContext(
				eye, ahead, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
				.getType() == HitResult.Type.BLOCK;
	}

	/** A heading with a little error on it, because nobody lands on a round number. */
	private float jittered(float heading) {
		double margin = aimJitter.get();
		return (float) Mth.wrapDegrees(heading
				+ ThreadLocalRandom.current().nextDouble(-margin, margin + 1.0E-9));
	}

	/**
	 * Aim the lane. The turn is deliberately taken in two moves: past the heading
	 * first, then back onto it. A hand on a mouse does not arrive on an angle, it
	 * arrives near one and corrects, and a turn that lands perfectly every time is
	 * the thing that reads as machinery however smooth the motion in between is.
	 */
	private void aimLane(Minecraft mc, boolean fresh) {
		if (fresh || Float.isNaN(legTarget)) {
			legTarget = jittered(legYaw());
			// carry past on the side the turn is already travelling, so it reads as
			// going too far rather than as a wobble
			float toward = (float) Mth.wrapDegrees(legTarget - mc.player.getYRot());
			settleError = (float) Math.copySign(overshoot.get(), toward == 0 ? 1 : toward);
			settleLeft = ThreadLocalRandom.current().nextInt(MIN_CORRECTIONS, MAX_CORRECTIONS + 1);
			aimAt(legTarget + settleError);
			drift.schedule(driftSeconds(), driftSeconds());
			return;
		}
		if (settling() && rotations.done(mc.player)) {
			// Each correction goes past the other way and is a fraction of the last, so
			// the aim closes in over a few smaller and smaller moves — 140, 115, 121,
			// then done. One clean snap onto the heading is the thing that gives a macro
			// away; a hand always takes a couple of goes at it.
			settleError = (float) (-settleError * overshootDecay.get());
			if (--settleLeft <= 0 || Math.abs(settleError) < SETTLE_EPSILON) {
				settleError = 0;
			}
			aimAt(legTarget + settleError);
			return;
		}
		if (!settling() && drift.ready()) {
			// a hand never holds an angle perfectly still; it wanders and is pulled back
			double wander = driftJitter.get();
			aimAt(legTarget + (float) ThreadLocalRandom.current().nextDouble(-wander, wander + 1.0E-9),
					(float) (pitch.get() + ThreadLocalRandom.current().nextDouble(-wander, wander) / 2));
			drift.schedule(driftSeconds(), driftSeconds());
		}
	}

	/** True while the turn is still working its way onto the heading. */
	private boolean settling() {
		return settleError != 0;
	}

	private void aimAt(double yaw) {
		aimAt(yaw, pitch.get().floatValue());
	}

	private void aimAt(double yaw, float atPitch) {
		rotations.startAngles((float) Mth.wrapDegrees(yaw), atPitch);
	}

	private long driftSeconds() {
		double seconds = driftEvery.get();
		return (long) (seconds * 1000 * ThreadLocalRandom.current().nextDouble(0.7, 1.3));
	}

	/** Another feature aiming the same camera would only fight the yaw lock. */
	private boolean otherFeatureRotating() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature != this && feature.enabled() && feature.drivesView()) {
				return true;
			}
		}
		return false;
	}

	@Override
	protected void onToggle() {
		trip = Trip.FARMING;
		trek.clear();
		walker.stop(Minecraft.getInstance());
		passStart = null; // the next tick starts a pass from wherever we are standing
		laneYaw = Float.NaN;
		legTarget = Float.NaN;
		settleError = 0;
		settleLeft = 0;
		reversed = false;
		turning = false;
		turnStart = null;
		stallTicks = 0;
		rotations.stop();
		drift.clear();
		// on enable this doubles as a grace period, so enabling while already against a wall
		// doesn't immediately count as the end of a lane
		gate.schedule(SETTLE_MIN_MS, SETTLE_MAX_MS);
		idle(Minecraft.getInstance().options);
	}

	/** Let go of everything we hold, without forgetting which way the lane runs. */
	private void idle(Options options) {
		keys.release(options);
		attack(options, false);
		stallTicks = 0;
	}

	private void hold(Options options, Move move) {
		keys.hold(options, move == Move.FORWARD, move == Move.BACK,
				move == Move.RIGHT, move == Move.LEFT);
	}

	/**
	 * Vanilla breaks blocks for as long as keyAttack is down, so holding it is the
	 * whole of the digging. Keys tracks that we own the press, so releasing can
	 * never clear the latch of a player holding the button themselves.
	 */
	private void attack(Options options, boolean down) {
		keys.set(options.keyAttack, down);
	}
}
