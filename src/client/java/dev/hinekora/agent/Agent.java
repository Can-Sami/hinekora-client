package dev.hinekora.agent;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.recorder.Recorder;
import dev.hinekora.recorder.RecorderHooks;
import dev.hinekora.util.Keys;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Lets the trained policy play. Every tick the recorder's line for that tick
 * goes to `hka serve` (the hinekora-agent repo) on this machine, and the keys,
 * camera turn and hotbar slot it answers with are applied before the next tick
 * reads its input: the same "state after tick i, input of tick i+1" the policy
 * was trained on. A recording starts with the agent, so the policy gets the
 * world from the first line and every tick it plays is on disk, marked "auto".
 */
public class Agent extends Feature {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	private static final int PORT = 25599;
	private static final int CONNECT_MILLIS = 500;
	/** Two ticks. The policy answers in a millisecond or two; past this the game would stutter on it. */
	private static final int REPLY_MILLIS = 100;

	private final Keys keys = new Keys();
	private PolicyLink link;
	/** Why the agent has to stop, noticed inside the recorder's tick and acted on in ours. */
	private String failure;
	private long ticks;
	private volatile String status = "";

	public Agent() {
		super("Agent", Category.QOL, "Lets the trained policy play; start `hka serve` first", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		if (failure == null && !RecorderHooks.recording()) {
			failure = "the recorder stopped";
		}
		if (failure != null) {
			say(mc, "Agent stopped: " + failure);
			toggle(mc);
			return;
		}
		RecorderHooks.keepAwake();
	}

	@Override
	public String status() {
		return status;
	}

	@Override
	protected void onToggle() {
		Minecraft mc = Minecraft.getInstance();
		if (enabled()) {
			start(mc);
		} else {
			stop(mc);
		}
	}

	private void start(Minecraft mc) {
		failure = null;
		ticks = 0;
		status = "";
		try {
			link = PolicyLink.connect(PORT, CONNECT_MILLIS, REPLY_MILLIS);
			link.send(String.format(Locale.ROOT, "{\"hello\":1,\"entityRadius\":%.1f}", Recorder.entityRange()));
		} catch (IOException e) {
			failure = "no policy on port " + PORT + " (run `hka serve`): " + e.getMessage();
			return;
		}
		if (mc.player == null || !Recorder.restart(mc)) {
			failure = "the recorder did not start";
			return;
		}
		RecorderHooks.tap(line -> answer(mc, line));
	}

	private void stop(Minecraft mc) {
		RecorderHooks.tap(null);
		keys.release(mc.options);
		if (link != null) {
			link.close();
			link = null;
		}
		status = "";
	}

	/** One tick's line out, the next tick's input in and applied. Runs inside the recorder's tick. */
	private void answer(Minecraft mc, String line) {
		if (failure != null || link == null || mc.player == null) {
			return;
		}
		try {
			Action action = Action.parse(link.ask(line));
			apply(mc, mc.player, action);
			ticks++;
			status = String.format(Locale.ROOT, "tick %d %s", ticks, action.goal());
		} catch (IOException | IllegalArgumentException e) {
			LOGGER.warn("Agent lost the policy", e);
			failure = e.getMessage();
			keys.release(mc.options);
		}
	}

	private void apply(Minecraft mc, LocalPlayer player, Action action) {
		for (Map.Entry<String, KeyMapping> key : mappings(mc.options).entrySet()) {
			keys.set(key.getValue(), action.keys().contains(key.getKey()));
		}
		if (action.slot() >= 0 && action.slot() != player.getInventory().getSelectedSlot()) {
			player.getInventory().setSelectedSlot(action.slot());
		}
		if (action.yaw() != 0 || action.pitch() != 0) {
			player.setYRot((float) (player.getYRot() + action.yaw()));
			player.setXRot((float) Mth.clamp(player.getXRot() + action.pitch(), -90, 90));
		}
	}

	/** The recorder's "km" names, which are what the policy was trained to output. */
	private static Map<String, KeyMapping> mappings(Options options) {
		Map<String, KeyMapping> out = new LinkedHashMap<>();
		out.put("fwd", options.keyUp);
		out.put("back", options.keyDown);
		out.put("left", options.keyLeft);
		out.put("right", options.keyRight);
		out.put("jump", options.keyJump);
		out.put("sneak", options.keyShift);
		out.put("sprint", options.keySprint);
		out.put("attack", options.keyAttack);
		out.put("use", options.keyUse);
		return out;
	}

	private static void say(Minecraft mc, String text) {
		LOGGER.info(text);
		if (mc.player != null) {
			mc.player.sendSystemMessage(Component.literal("Hinekora ▸ " + text));
		}
	}
}
