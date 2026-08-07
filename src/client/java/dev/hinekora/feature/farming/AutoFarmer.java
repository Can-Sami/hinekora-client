package dev.hinekora.feature.farming;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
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
			"How fast the two-angle layout swings between headings", 200, 60, 540, 20, "°/s");
	private final Setting.Bool lockYaw = boolSetting("Lock yaw",
			"Hold the yaw you enabled at, and the pitch below, for the whole run", true);
	private final Setting.Num pitch = numSetting("Pitch",
			"View angle while farming; positive looks down at the crops", 0, -90, 90, 1, "°");

	private final Keys keys = new Keys();
	/** Times the turn itself, then the grace that follows it; only one is ever running. */
	private final Timing gate = new Timing();
	private float laneYaw = Float.NaN;
	private boolean reversed;
	private boolean turning;
	/** Where the current side-step began, so it ends after a row rather than after a timer. */
	private Vec3 turnStart;
	private long turnDeadline;
	private int stallTicks;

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

		if (Float.isNaN(laneYaw)) {
			// The grid layouts wedge into an axis-aligned wall, and a few degrees off means
			// sliding along it forever instead — so their heading is snapped. The two-angle
			// layout is deliberately off-axis and takes its heading from the settings.
			laneYaw = twoAngle() ? legYaw() : Math.round(player.getYRot() / 90f) * 90f;
		}
		// while another feature is steering, holding an absolute angle would just fight it
		if (lockYaw.get() && !otherFeatureRotating()) {
			// a farm lane is a fixed angle, not a target to seek, so this is a hold and not a rotation
			player.setYRot(laneYaw);
			player.setXRot(pitch.get().floatValue());
		}
		attack(options, true);

		Move[] plan = LAYOUTS[layout.index()];
		if (turning) {
			if (twoAngle()) {
				// no key change and no side-step: the next lane is the same walk on the
				// other heading, which is what makes this layout one long diagonal loop
				keys.release(options);
				if (swingTo(legYaw()) && gate.ready()) {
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
		if (!gate.ready() || !Keys.stuck(player)) {
			stallTicks = 0; // still settling, or still moving: the lane isn't over
			return;
		}
		if (++stallTicks < STALL_TICKS) {
			return;
		}
		stallTicks = 0;
		turning = true;
		if (twoAngle()) {
			reversed = !reversed; // flip first, so the swing already aims at the new leg
		}
		turnStart = player.position();
		turnDeadline = System.currentTimeMillis() + TURN_TIMEOUT_MS;
		gate.schedule(TURN_MIN_MS, TURN_MAX_MS);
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
	 * Swing the held yaw toward the leg's heading and report arrival. Snapping
	 * sixty degrees in one tick is the tell every other rotation in this mod
	 * avoids, so the turn is stepped at a rate like the rest of them.
	 */
	private boolean swingTo(float target) {
		float delta = Mth.wrapDegrees(target - laneYaw);
		float step = (float) (turnSpeed.get() * TICK_SECONDS);
		if (Math.abs(delta) <= step) {
			laneYaw = Mth.wrapDegrees(target);
			return true;
		}
		laneYaw = Mth.wrapDegrees(laneYaw + Math.copySign(step, delta));
		return false;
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
		laneYaw = Float.NaN;
		reversed = false;
		turning = false;
		turnStart = null;
		stallTicks = 0;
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
