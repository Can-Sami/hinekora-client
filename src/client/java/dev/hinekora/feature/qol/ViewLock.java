package dev.hinekora.feature.qol;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

/**
 * Freezes the view. While it is on the mouse turns nothing, so the crosshair
 * stays exactly where it was put — for holding a pitch over a crop row, or for
 * keeping an aim while the hands are somewhere other than the mouse.
 *
 * <p>The freeze is a block on the mouse itself rather than an angle written back
 * every tick. Writing it back would let each frame's mouse movement land and
 * then undo it, which shows up as a shake; refusing the input means the view is
 * never moved in the first place and is still to the last bit.
 */
public class ViewLock extends Feature {
	/** The enabled instance, or null. Written on toggle, read on the input path. */
	private static volatile ViewLock active;

	private final Setting.Bool aimFirst = boolSetting("Aim first",
			"Turn to the angles below before locking; off just freezes where you already look", false);
	private final Setting.Num yaw = numSetting("Yaw",
			"Heading to take first, 0 is south and it runs to ±180 going west", 0, -180, 180, 0.5, "°");
	private final Setting.Num pitch = numSetting("Pitch",
			"View angle to take first; positive looks down", 0, -90, 90, 0.5, "°");
	private final Setting.Num turnSpeed = numSetting("Turn speed",
			"How fast the camera swings onto those angles", 180, 60, 540, 20, "°/s");

	private final Rotations rotations = new Rotations(() -> turnSpeed.get());

	public ViewLock() {
		super("ViewLock", Category.QOL, "Holds the view still until you turn it off",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	/** True while the mouse must not turn the view. Called from the input path. */
	public static boolean holding() {
		ViewLock lock = active;
		return lock != null && lock.enabled();
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		// the mouse block holds the angle by itself once we are on it, so let the
		// controller go rather than leaving it re-deciding a settled aim every frame
		if (rotations.aiming() && rotations.done(mc.player)) {
			rotations.stop();
		}
	}

	@Override
	public String status() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return "";
		}
		return rotations.aiming() ? "aiming"
				: String.format(Locale.ROOT, "%.1f / %.1f", mc.player.getYRot(), mc.player.getXRot());
	}

	@Override
	protected void onToggle() {
		rotations.stop();
		active = enabled() ? this : null;
		if (enabled() && aimFirst.get()) {
			rotations.startAngles(yaw.get().floatValue(), pitch.get().floatValue());
		}
	}
}
