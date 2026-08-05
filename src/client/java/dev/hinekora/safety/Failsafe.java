package dev.hinekora.safety;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * The switch and the settings for {@link Watchdog}. It exists as a feature so
 * the staff-check reactions can be turned off from the menu like anything
 * else — while testing, or on a server where none of it applies.
 *
 * <p>Unlike every macro it starts <em>on</em>: a safety net that came back
 * switched off after a restart would be worse than not having one. It also
 * reports {@link #automates()} false, so watching for a check is not itself
 * treated as activity worth reacting to, and a lobby warp does not switch the
 * protection off along with the macros.
 */
public class Failsafe extends Feature {
	private final Setting.Bool nearbyPlayers = boolSetting("Nearby players",
			"Warn when a real player settles in next to you", true);
	private final Setting.Bool siren = boolSetting("Siren",
			"Play an alarm outside the game mixer, audible with the volume down", true);

	public Failsafe() {
		super("Failsafe", Category.QOL, "Reacts to the signs of a staff check", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public boolean defaultEnabled() {
		return true;
	}

	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public void tick(Minecraft mc) {
		// the watchdog is driven from the client tick loop and the packet handlers,
		// because it has to keep its position history whether or not a macro is armed
	}

	private static Failsafe get() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof Failsafe failsafe) {
				return failsafe;
			}
		}
		return null;
	}

	/** False while the user has switched the protection off for this session. */
	public static boolean active() {
		Failsafe failsafe = get();
		return failsafe != null && failsafe.enabled();
	}

	public static boolean nearbyEnabled() {
		Failsafe failsafe = get();
		return failsafe != null && failsafe.nearbyPlayers.get();
	}

	public static boolean sirenEnabled() {
		Failsafe failsafe = get();
		return failsafe == null || failsafe.siren.get();
	}
}
