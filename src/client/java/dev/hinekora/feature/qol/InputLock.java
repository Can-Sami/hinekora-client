package dev.hinekora.feature.qol;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.safety.Alert;
import dev.hinekora.util.Keys;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;
import java.util.Locale;

/**
 * Freezes the view and latches movement keys. While it is on the mouse turns
 * nothing, so the crosshair stays exactly where it was put — for holding a
 * pitch over a crop row, or for keeping an aim while the hands are somewhere
 * other than the mouse. Tapping W/A/S/D once keeps that key held after the
 * finger leaves it; tapping the opposite key swaps to it, tapping the same key
 * lets go.
 *
 * <p>The view freeze is a block on the mouse itself rather than an angle
 * written back every tick. Writing it back would let each frame's mouse
 * movement land and then undo it, which shows up as a shake; refusing the
 * input means the view is never moved in the first place and is still to the
 * last bit.
 */
public class InputLock extends Feature {
	/** The enabled instance, or null. Written on toggle, read on the input path. */
	private static volatile InputLock active;
	/** Wider than any float round-trip, far narrower than a shove of the camera. */
	private static final float EXTERNAL_DEGREES = 0.05f;

	private final Setting.Bool aimFirst = boolSetting("Aim first",
			"Turn to the angles below before locking; off just freezes where you already look", false);
	private final Setting.Num yaw = numSetting("Yaw",
			"Heading to take first, 0 is south and it runs to ±180 going west", 0, -180, 180, 0.5, "°");
	private final Setting.Num pitch = numSetting("Pitch",
			"View angle to take first; positive looks down", 0, -90, 90, 0.5, "°");
	private final Setting.Num turnSpeed = numSetting("Turn speed",
			"How fast the camera swings onto those angles", 180, 60, 540, 20, "°/s");
	private final Setting.Bool latchKeys = boolSetting("Latch keys",
			"Tap W/A/S/D once to keep it held; the opposite key swaps, the same key lets go", true);

	private final Rotations rotations = new Rotations(() -> turnSpeed.get());
	/** The angles being held, once the freeze is on them. */
	private float heldYaw;
	private float heldPitch;
	private boolean held;

	private final Keys keys = new Keys();
	/** The bind latched on each movement axis, or null. */
	private KeyMapping latchedFwd;
	private KeyMapping latchedSide;
	/** Physical state of W/S/A/D last tick, for edge detection. */
	private final boolean[] wasDown = new boolean[4];

	public InputLock() {
		super("InputLock", Category.QOL, "Holds the view still and latches movement keys",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	/** True while the mouse must not turn the view. Called from the input path. */
	public static boolean holding() {
		InputLock lock = active;
		return lock != null && lock.enabled();
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		tickKeys(mc);
		if (rotations.aiming()) {
			// the mouse block holds the angle by itself once we are on it, so let the
			// controller go rather than leave it re-deciding a settled aim every frame
			if (rotations.done(mc.player)) {
				rotations.stop();
				hold(mc.player);
			}
			return;
		}
		// a macro steering the same camera owns it; follow it rather than calling
		// its work an intrusion
		if (!held || otherDrivesView()) {
			hold(mc.player);
			return;
		}
		if (Math.abs(Mth.wrapDegrees(mc.player.getYRot() - heldYaw)) <= EXTERNAL_DEGREES
				&& Math.abs(mc.player.getXRot() - heldPitch) <= EXTERNAL_DEGREES) {
			return;
		}
		// Nothing on this client can move a held view, so this came off the wire.
		// Hand the mouse straight back: staying frozen at whatever angle you were
		// just turned to is the one thing a person would never do, and the release
		// itself moves nothing, so there is no reason to wait out a delay first.
		toggle(mc);
		Alert.soft(mc, "InputLock: your view was turned from the server — lock released");
	}

	/** Watch the physical W/S/A/D keys and keep whatever is latched held down. */
	private void tickKeys(Minecraft mc) {
		if (!latchKeys.get()) {
			if (keys.holding()) {
				latchedFwd = latchedSide = null;
				keys.release(mc.options);
			}
			return;
		}
		Options options = mc.options;
		KeyMapping[] binds = { options.keyUp, options.keyDown, options.keyLeft, options.keyRight };
		for (int i = 0; i < binds.length; i++) {
			boolean down = Keys.physicallyDown(mc.getWindow(), binds[i]);
			// a screen between the keyboard and the game (chat, a chest) is typing,
			// not steering, so only a fresh press with no screen up counts as a tap
			if (down && !wasDown[i] && mc.gui.screen() == null) {
				tap(i < 2, binds[i]);
			}
			wasDown[i] = down;
		}
		// vanilla drops the key when the finger leaves it; re-pressing every tick is
		// what makes it a latch. With a screen up (inventory, chat) stay released,
		// as vanilla's releaseAll wants — walking through a GUI is InventoryWalk's
		// job — and pick the latch back up when the screen closes.
		if (mc.gui.screen() == null) {
			if (latchedFwd != null) {
				keys.set(latchedFwd, true);
			}
			if (latchedSide != null) {
				keys.set(latchedSide, true);
			}
		}
	}

	/** One physical tap: latch the key, swap from its opposite, or let go on a repeat. */
	private void tap(boolean fwdAxis, KeyMapping bind) {
		KeyMapping current = fwdAxis ? latchedFwd : latchedSide;
		KeyMapping next = current == bind ? null : bind;
		if (current != null) {
			keys.set(current, false);
		}
		if (fwdAxis) {
			latchedFwd = next;
		} else {
			latchedSide = next;
		}
	}

	/** Take the angles the freeze is now responsible for holding. */
	private void hold(LocalPlayer player) {
		heldYaw = player.getYRot();
		heldPitch = player.getXRot();
		held = true;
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
		held = false;
		latchedFwd = latchedSide = null;
		keys.release(Minecraft.getInstance().options);
		Arrays.fill(wasDown, false);
		active = enabled() ? this : null;
		if (enabled() && aimFirst.get()) {
			rotations.startAngles(yaw.get().floatValue(), pitch.get().floatValue());
		}
	}
}
