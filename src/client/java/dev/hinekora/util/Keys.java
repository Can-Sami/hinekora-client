package dev.hinekora.util;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Holds vanilla movement keys on the player's behalf, and — critically —
 * only ever releases keys it pressed itself. A blanket release would clear
 * the latched state of a key the player is physically holding, which the
 * client never re-latches until they let go and press again, freezing manual
 * movement. Every feature that drives movement must route through here.
 */
public final class Keys {
	/** Ignore an axis whose component is smaller than this, in blocks. */
	private static final double DEADZONE = 0.15;
	/** Below this horizontal speed while collided, we are wedged against something. */
	private static final double STUCK_SPEED = 0.04;
	/** Don't spam jumps at a wall we cannot climb. */
	private static final long JUMP_COOLDOWN_MS = 500;

	/**
	 * Exactly the mappings this instance pressed. Tracking one flag for all of
	 * them would let a release clear a key we never touched, which unlatches the
	 * player's own physical keypress — the client only re-latches on a fresh
	 * GLFW event, so their movement stays dead until they let go and press again.
	 */
	private final Set<KeyMapping> pressed = new HashSet<>();
	private long lastJumpAt;

	/** Press the movement keys that carry the player toward a world-space delta. */
	public void moveToward(double dx, double dz, float yRot, Options options) {
		double[] move = project(dx, dz, yRot);
		hold(options, move[0] > DEADZONE, move[0] < -DEADZONE,
				move[1] > DEADZONE, move[1] < -DEADZONE);
	}

	/** Press movement keys directly, in player-relative terms. */
	public void hold(Options options, boolean forward, boolean back, boolean right, boolean left) {
		set(options.keyUp, forward);
		set(options.keyDown, back);
		set(options.keyRight, right);
		set(options.keyLeft, left);
	}

	public void sneak(Options options, boolean down) {
		set(options.keyShift, down);
	}

	public void sprint(Options options, boolean down) {
		set(options.keySprint, down);
	}

	/**
	 * Drive one key, remembering it only if it was up and we put it down. A key
	 * that is down already is the player's: theirs to hold, and theirs to let go.
	 */
	public void set(KeyMapping key, boolean down) {
		if (down) {
			if (put(key::isDown, key::setDown, true)) {
				pressed.add(key);
			}
		} else if (pressed.remove(key)) {
			put(key::isDown, key::setDown, false);
		}
	}

	/**
	 * Brings a key to a state whichever way it works, and says whether it had to
	 * be touched. With "Sprint: Toggle" or "Sneak: Toggle" in the game's controls
	 * a press flips the key and a release does nothing, so pressing every tick to
	 * hold it switches it on and off twenty times a second.
	 */
	static boolean put(BooleanSupplier isDown, Press key, boolean down) {
		if (isDown.getAsBoolean() == down) {
			return false;
		}
		key.setDown(down);
		if (isDown.getAsBoolean() != down) {
			key.setDown(true); // a toggle that is down: only another press lets it up
		}
		return true;
	}

	/** {@link KeyMapping#setDown}, so a test can stand in for the game's key. */
	interface Press {
		void setDown(boolean down);
	}

	/**
	 * Tap jump if the player is wedged against something while trying to walk.
	 * V5's stuck-detection: pushing into a step but barely moving.
	 */
	public void jumpIfStuck(LocalPlayer player, Options options) {
		long now = System.currentTimeMillis();
		boolean wedged = player.horizontalCollision
				&& player.onGround()
				&& speed(player) < STUCK_SPEED;
		if (wedged && now - lastJumpAt > JUMP_COOLDOWN_MS) {
			lastJumpAt = now;
			set(options.keyJump, true);
		} else if (now - lastJumpAt > 150) {
			set(options.keyJump, false);
		}
	}

	/** True while the player is pushing into something and getting nowhere. */
	public static boolean stuck(LocalPlayer player) {
		return player.horizontalCollision && speed(player) < STUCK_SPEED;
	}

	public static double speed(LocalPlayer player) {
		return Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z);
	}

	/** Release every key we pressed, and only those. Safe on any exit path. */
	public void release(Options options) {
		for (KeyMapping key : pressed) {
			put(key::isDown, key::setDown, false);
		}
		pressed.clear();
	}

	/** True if we currently hold any key. */
	public boolean holding() {
		return !pressed.isEmpty();
	}

	/**
	 * Splits a world-space horizontal delta into {forward, right} relative to a
	 * yaw. Minecraft's yaw 0 faces +Z, so facing is (-sin, cos) and right is that
	 * turned a quarter clockwise, (-cos, -sin).
	 */
	public static double[] project(double dx, double dz, float yRot) {
		double yaw = Math.toRadians(yRot);
		return new double[] {
				-dx * Math.sin(yaw) + dz * Math.cos(yaw),
				-dx * Math.cos(yaw) - dz * Math.sin(yaw),
		};
	}

	/** True while the player's finger is actually on the key bound to {@code mapping}. */
	public static boolean physicallyDown(Window window, KeyMapping mapping) {
		if (mapping.isUnbound()) {
			return false;
		}
		// KeyMapping only exposes getDefaultKey(); saveString() is the live bind's name
		InputConstants.Key key = InputConstants.getKey(mapping.saveString());
		// ponytail: keyboard binds only; a movement key bound to a mouse button reads as
		// up, since glfwGetKey cannot see it. Add glfwGetMouseButton if anyone binds one.
		return key.getType() == InputConstants.Type.KEYSYM
				&& InputConstants.isKeyDown(window, key.getValue());
	}

	/** Press-and-release a keybind once, the way a real key tap reaches the game. */
	public static void tap(KeyMapping key) {
		key.setDown(true);
		key.setDown(false);
	}
}
