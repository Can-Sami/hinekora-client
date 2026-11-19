package dev.hinekora.route;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Replays a recorded {@link Route}, optionally forever. On its own this is the
 * "walk the circuit" half of every big mining macro — commissions, tunnels,
 * mob circuits — kept separate so it can be watched and tuned before anything
 * is stacked on top of it.
 *
 * <p>Which route to run comes from {@code /hroute run <name>} rather than a
 * setting, because the settings model has no text field and a route name is
 * not a number.
 */
public class RouteRunner extends Feature {
	private static String selected;

	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns toward the next point", 260, 120, 540, 20, "°/s");
	private final Setting.Bool loop = boolSetting("Loop",
			"Start again from the first point when the route ends", true);

	private final RouteWalker walker = new RouteWalker(() -> rotationSpeed.get());

	public RouteRunner() {
		super("RouteWalk", Category.MINING, "Walks a recorded route point by point",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	/** Chosen by the command; the next enable picks it up. */
	public static void select(String name) {
		selected = name;
	}

	public static String selected() {
		return selected;
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.gui.screen() != null) {
			walker.stop(mc);
			return;
		}
		if (walker.finished()) {
			Route route = route();
			if (route == null || route.size() == 0) {
				mc.player.sendOverlayMessage(Component.literal(
						"Hinekora ▸ RouteWalk: no route — /hroute add <name> first"));
				toggle(mc);
				return;
			}
			if (!loop.get() && started) {
				toggle(mc); // one lap was the whole job
				return;
			}
			started = true;
			walker.start(route);
		}
		walker.tick(mc);
	}

	/** Whether a lap has already been walked since this enable, for the no-loop case. */
	private boolean started;

	@Override
	protected void onToggle() {
		started = false;
		walker.stop(Minecraft.getInstance());
	}

	private Route route() {
		if (selected != null) {
			return Route.find(selected);
		}
		return Route.names().isEmpty() ? null : Route.of(Route.names().get(0));
	}

	/** Leg counter for a status readout, e.g. "3/12". */
	public String progress() {
		return walker.finished() ? "idle" : (walker.leg() + 1) + "/" + walker.legs();
	}
}
