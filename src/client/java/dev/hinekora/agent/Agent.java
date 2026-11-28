package dev.hinekora.agent;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.recorder.Recorder;
import dev.hinekora.recorder.RecorderHooks;
import com.mojang.blaze3d.platform.InputConstants;
import dev.hinekora.util.Keys;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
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

	private static Agent instance;

	private static final String BLOCKS = "Blocks";
	private static final String NOTHING = "Nothing";

	private final Setting.Choice mine = choiceSetting("Mine", "What the policy is told to go and mine", List.of(
			new Setting.Choice.Option("Tungsten", "Infested cobblestone and clay"),
			new Setting.Choice.Option("Gemstone", "Any stained glass block or pane"),
			new Setting.Choice.Option("Umber", "Terracotta and smooth red sandstone"),
			new Setting.Choice.Option("Glacite", "Packed ice"),
			new Setting.Choice.Option(BLOCKS, "Whatever is picked under Blocks: logs, another ore, anything"),
			new Setting.Choice.Option(NOTHING, "No block: when it is only to kill")));
	private final Setting.Blocks blocks = blockSetting("Blocks", "The blocks to mine when Mine is set to Blocks");
	private final Setting.Names kill = nameSetting("Kill",
			"Kinds of mob to kill, as the game types them: zombie, wolf, spider. Mobs near come before blocks");
	private final Setting.Num tool = numSetting("Tool slot",
			"The hotbar slot to mine with. 0 takes the first drill, pickaxe or axe on the hotbar", 0, 0, 9, 1, "");
	private final Setting.Num weapon = numSetting("Weapon slot",
			"The hotbar slot to fight with. 0 takes the first sword on the hotbar", 0, 0, 9, 1, "");

	private final Keys keys = new Keys();
	private final Turn turn = new Turn();
	private PolicyLink link;
	/** Why the agent has to stop, noticed inside the recorder's tick and acted on in ours. */
	private String failure;
	private long ticks;
	/** Whether the policy had attack down on its last answer, and whether that answer put it down. */
	private boolean attacking;
	private boolean pressed;
	private volatile String status = "";

	public Agent() {
		super("Agent", Category.QOL, "Lets the trained policy play; start `hka serve` first", GLFW.GLFW_KEY_UNKNOWN);
		instance = this;
	}

	/**
	 * The two moments a spread turn needs: every frame, and the start of a tick.
	 * Must run once while mods initialize.
	 */
	public static void register() {
		LevelRenderEvents.END_EXTRACTION.register(context -> {
			if (instance != null && instance.enabled()) {
				instance.look(instance.turn.take(System.nanoTime()));
			}
		});
		ClientTickEvents.START_CLIENT_TICK.register(mc -> {
			if (instance != null && instance.enabled()) {
				instance.look(instance.turn.rest());
				instance.click(mc);
			}
		});
	}

	/**
	 * A key held down mines a block but never hits a mob: the game hits on a
	 * click, and only input from the mouse counts as one. So the tick the policy
	 * puts attack down with a mob under the crosshair is given that click.
	 */
	private void click(Minecraft mc) {
		if (pressed && mc.hitResult instanceof EntityHitResult) {
			KeyMapping.click(InputConstants.getKey(mc.options.keyAttack.saveString()));
		}
		pressed = false;
	}

	/** Turns the view like the mouse does: both the rotation and the one the frame lerps from. */
	private void look(double[] step) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || (step[0] == 0 && step[1] == 0)) {
			return;
		}
		float pitch = (float) Mth.clamp(player.getXRot() + step[1], -90, 90);
		player.setYRot((float) (player.getYRot() + step[0]));
		player.yRotO += (float) step[0];
		player.xRotO += pitch - player.getXRot();
		player.setXRot(pitch);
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
		attacking = false;
		pressed = false;
		status = "";
		try {
			link = PolicyLink.connect(PORT, CONNECT_MILLIS, REPLY_MILLIS);
			link.send(Hello.line(Recorder.entityRange(), kinds(), kill.get(),
					(int) Math.round(tool.get()), (int) Math.round(weapon.get())));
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

	/** What to mine, as `hka serve` reads it: one of the names it knows, or the ids of the blocks picked. */
	private List<String> kinds() {
		if (mine.is(NOTHING)) {
			return List.of();
		}
		if (mine.is(BLOCKS)) {
			return blocks.get().stream().map(Setting.Blocks::idOf).toList();
		}
		return List.of(mine.get());
	}

	private void stop(Minecraft mc) {
		RecorderHooks.tap(null);
		turn.start(0, 0, 0);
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
		boolean attack = action.keys().contains("attack");
		pressed = attack && !attacking;
		attacking = attack;
		if (action.slot() >= 0 && action.slot() != player.getInventory().getSelectedSlot()) {
			player.getInventory().setSelectedSlot(action.slot());
		}
		look(turn.rest()); // nothing of the last turn may be left when the next one starts
		turn.start(action.yaw(), action.pitch(), System.nanoTime());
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
