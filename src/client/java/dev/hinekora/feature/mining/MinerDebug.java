package dev.hinekora.feature.mining;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Debug overlay for {@link AutoMiner}: the block it is digging, the block it
 * would take next, and the turn between them. The turn is drawn by interpolating
 * the yaw and pitch ANGLES from the current view to the target's aim point and
 * projecting each sample a fixed distance in front of the eye, so the polyline
 * is the arc the crosshair actually sweeps — interpolating the two world points
 * instead would draw a straight line the camera never travels along.
 * <p>
 * Gizmos.* throws unless a collector is bound to the current frame, so everything
 * is emitted from BEFORE_GIZMOS, the same hook EntityEsp draws from. The next
 * target is a radius scan and cannot change between ticks, so it is refreshed on
 * the tick and only while the setting asks for it; per frame it would run a few
 * hundred times a second.
 */
public final class MinerDebug {
	private static final int CURRENT_COLOR = 0xFFE93955;
	/** Cool and translucent, so the block we are digging is never the ambiguous one. */
	private static final int NEXT_COLOR = 0x9052C4E9;
	private static final int AIM_COLOR = 0xB0FFFFFF;
	private static final int PATH_COLOR = 0xFFFFC24D;
	private static final float STROKE_WIDTH = 1.5f;
	/** Samples along the arc; enough that even a half-turn still reads as a curve. */
	private static final int PATH_SAMPLES = 20;
	/** How far in front of the eye a sample is projected, in blocks. */
	private static final double PATH_REACH = 4.0;
	/** Below this much left to turn the arc collapses to a dot; drawing it is noise. */
	private static final double MIN_TURN_DEGREES = 1.0;

	private final AutoMiner miner;
	/** Written on the tick, read on the frame; both run on the client thread. */
	private BlockPos next;

	private MinerDebug(AutoMiner miner) {
		this.miner = miner;
	}

	public static void attach(AutoMiner miner) {
		MinerDebug debug = new MinerDebug(miner);
		ClientTickEvents.END_CLIENT_TICK.register(debug::tick);
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> debug.draw(Minecraft.getInstance()));
	}

	private void tick(Minecraft mc) {
		next = active(mc) ? miner.preview(mc) : null;
	}

	private boolean active(Minecraft mc) {
		return miner.enabled() && miner.showTargets() && mc.player != null && mc.level != null;
	}

	private void draw(Minecraft mc) {
		BlockPos target = miner.target();
		if (!active(mc) || target == null) {
			return;
		}
		box(target, CURRENT_COLOR);
		if (next != null) {
			box(next, NEXT_COLOR);
		}
		Vec3 eye = mc.player.getEyePosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(false));
		Vec3 aim = MinerTargeting.aimPoint(mc, target);
		line(eye, aim, AIM_COLOR);
		turn(mc, eye, aim);
	}

	/** The arc from where the player is looking now to the aim point on the target. */
	private static void turn(Minecraft mc, Vec3 eye, Vec3 aim) {
		Vec3 delta = aim.subtract(eye);
		float yaw = mc.player.getYRot();
		float pitch = mc.player.getXRot();
		// wrapped, so the arc goes the short way round exactly like the rotation does
		float yawTurn = (float) Mth.wrapDegrees(Math.toDegrees(Math.atan2(-delta.x, delta.z)) - yaw);
		float pitchTurn = (float) (Math.toDegrees(Math.atan2(-delta.y, Math.hypot(delta.x, delta.z))) - pitch);
		if (Math.hypot(yawTurn, pitchTurn) < MIN_TURN_DEGREES) {
			return;
		}
		// ends on the aim point itself whenever the block is within PATH_REACH, which
		// in reach it always is, so the arc joins the aim line instead of floating
		double reach = Math.min(delta.length(), PATH_REACH);

		Vec3 previous = null;
		for (int i = 0; i <= PATH_SAMPLES; i++) {
			float t = (float) i / PATH_SAMPLES;
			Vec3 point = eye.add(
					Vec3.directionFromRotation(pitch + pitchTurn * t, yaw + yawTurn * t).scale(reach));
			if (previous != null) {
				line(previous, point, PATH_COLOR);
			}
			previous = point;
		}
	}

	private static void box(BlockPos pos, int color) {
		Gizmos.cuboid(pos, GizmoStyle.stroke(color, STROKE_WIDTH)).setAlwaysOnTop();
	}

	private static void line(Vec3 from, Vec3 to, int color) {
		Gizmos.line(from, to, color, STROKE_WIDTH).setAlwaysOnTop();
	}
}
