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
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Walks a crop lane with attack held, turns at the end of it, repeats. V5 ships
 * twelve farming macros — S-shape, W/S rows, A/D rows, cocoa, cane, melon — that
 * are one loop with different keys, so they live here as a Layout index instead:
 *
 * <ul>
 * <li>0 S-shape: strafe a row, step forward one row, strafe back the other way.</li>
 * <li>1 Row shuttle: run forward to the end, run backward to the other end.</li>
 * <li>2 Side shuttle: strafe left to the end, strafe right back.</li>
 * <li>3 Forward S: run a lane, side-step one lane, run the next one backward.</li>
 * </ul>
 *
 * <p>The end of a lane is found by stall detection rather than by counting
 * blocks or ticks: the player wedges against the plot wall and stops moving,
 * which is what a human notices too. Every lane change waits a fresh randomized
 * millisecond delay, so no two turns take the same time and the loop never
 * settles onto a tick-multiple cadence.
 */
public class AutoFarmer extends Feature {
	private enum Move { FORWARD, BACK, LEFT, RIGHT, NONE }

	/** Per layout: {lane, opposite lane, the move that carries us into the next lane}. */
	private static final Move[][] LAYOUTS = {
			{ Move.LEFT, Move.RIGHT, Move.FORWARD },
			{ Move.FORWARD, Move.BACK, Move.NONE },
			{ Move.LEFT, Move.RIGHT, Move.NONE },
			// ponytail: side-step is always left; a mirrored farm just starts from the other side
			{ Move.FORWARD, Move.BACK, Move.LEFT },
	};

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

	private final Setting.Num layout = numSetting("Layout",
			"0 S-shape, 1 row shuttle (W/S), 2 side shuttle (A/D), 3 forward S", 0, 0, 3, 1, "");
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
	/** True only while we hold attack ourselves, so we never clear the player's own click. */
	private boolean attacking;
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
			// crop plots are axis-aligned; a few degrees off and the player slides along the
			// end wall instead of wedging into it, so the lane never registers as finished
			laneYaw = Math.round(player.getYRot() / 90f) * 90f;
		}
		// while another feature is steering, holding an absolute angle would just fight it
		if (lockYaw.get() && !otherFeatureRotating()) {
			// a farm lane is a fixed angle, not a target to seek, so this is a hold and not a rotation
			player.setYRot(laneYaw);
			player.setXRot(pitch.get().floatValue());
		}
		attack(options, true);

		Move[] plan = LAYOUTS[(int) Math.round(layout.get())];
		if (turning) {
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
		turnStart = player.position();
		turnDeadline = System.currentTimeMillis() + TURN_TIMEOUT_MS;
		gate.schedule(TURN_MIN_MS, TURN_MAX_MS);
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
	 * whole of the digging. Releasing a key we never pressed would clear the latch
	 * of a player holding the button themselves, so only ever undo our own press.
	 */
	private void attack(Options options, boolean down) {
		if (!down && !attacking) {
			return;
		}
		attacking = down;
		options.keyAttack.setDown(down);
	}
}
