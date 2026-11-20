package dev.hinekora.recorder;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Records the player's own play as training data: raw keyboard and mouse,
 * the player and world state the decisions were made from, and a small video
 * of the screen, all on one 20 Hz clock. Sends nothing and presses nothing;
 * see docs/recorder.md for what lands on disk and how to read it.
 */
public class Recorder extends Feature {
	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	private static final int DOT_SIZE = 4;
	private static final int DOT_MARGIN = 3;
	private static final int DOT_COLOR = 0xFFE5322D;
	/** Video is about 0.7 GB an hour; never start into a nearly full disk, and stop before filling it. */
	private static final long START_FREE_BYTES = 5L << 30;
	private static final long STOP_FREE_BYTES = 2L << 30;
	private static final int DISK_CHECK_EVERY = 20 * 60;
	/** Entities this close are saved every tick. Fixed: sessions that differ in it do not train together well. */
	private static final double ENTITY_RANGE = 24;
	/** Unbound by default; a tap drops a numbered "mark" event to find the moment again. */
	private static final KeyMapping MARK_KEY = new KeyMapping("key.hinekora.recorder_mark",
			InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, KeyMapping.Category.MISC);
	private static boolean registered;
	private static Recorder instance;
	/** Looking for ffmpeg runs processes, so it happens once, off the main thread, at startup. */
	private static CompletableFuture<Optional<VideoEncoder.Toolchain>> toolchain =
			CompletableFuture.completedFuture(Optional.empty());
	/** Whether to draw the dot; written on the main thread, read on the render pass. */
	private static volatile boolean showDot;

	private final Setting.Bool auto = boolSetting("Auto record",
			"Records whenever you play and stops after a pause; switching the recorder off by hand keeps it off until you switch it on again or restart",
			true);
	private final Setting.Num idleStop = numSetting("Idle stop",
			"An auto recording ends after this long without touching mouse or keyboard, and a new one starts when you come back; 0 never ends it",
			3, 0, 30, 1, "min");
	private final Setting.Bool video = boolSetting("Video",
			"Also record a small video of the screen; needs ffmpeg (brew install ffmpeg)", true);
	private final Setting.Choice videoSize = choiceSetting("Video size",
			"Height of the video; the width follows the window", List.of(
					new Setting.Choice.Option("360p", "640x360 for a 16:9 window, about 0.7 GB an hour"),
					new Setting.Choice.Option("480p", "854x480, more detail on small blocks"),
					new Setting.Choice.Option("720p", "1280x720, mostly for watching back")));
	private final Setting.Num blockCube = numSetting("Block cube",
			"Blocks around you saved once a second, this far each way; 0 saves none", 4, 0, 8, 1, "blocks");
	private final Setting.Num segmentLength = numSetting("Segment length",
			"Files roll over this often, so a crash costs at most one segment", 5, 1, 30, 1, "min");
	private final Setting.Bool dot = boolSetting("REC dot",
			"A small red dot in the top-right corner while recording; it shows in the video too", true);

	private boolean warnedVideo;
	/** Set while auto record is the one toggling, so its starts and stops stay out of the chat. */
	private boolean byAuto;
	/** The player switched it off, or it failed: auto record leaves it alone until it is switched on again. */
	private boolean suppressed;

	public Recorder() {
		super("Recorder", Category.QOL, "Records your play (inputs, state, video) as training data",
				GLFW.GLFW_KEY_UNKNOWN);
		instance = this;
	}

	/** Where recordings go: outside the game profile, so reinstalling a modpack cannot take them along. */
	public static Path recordingsDir() {
		String root = System.getProperty("hinekora.data");
		Path data = root != null ? Path.of(root) : Path.of(System.getProperty("user.home"), "hinekora-data");
		return data.resolve("recordings");
	}

	/**
	 * The REC dot, the render-frame counter, and finishing the files when the
	 * game closes. Must run once while mods initialize, like StatusHud's.
	 */
	public static void register() {
		if (registered) {
			return;
		}
		registered = true;
		toolchain = CompletableFuture.supplyAsync(VideoEncoder::probe, Thread::startVirtualThread);
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(HinekoraClient.MOD_ID, "recorder_dot"),
				(graphics, deltaTracker) -> {
					RecorderHooks.frameRendered();
					if (showDot && RecorderHooks.session() != null) {
						int right = Minecraft.getInstance().getWindow().getGuiScaledWidth() - DOT_MARGIN;
						graphics.fill(right - DOT_SIZE, DOT_MARGIN, right, DOT_MARGIN + DOT_SIZE, DOT_COLOR);
					}
				});
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> RecorderHooks.shutdown());
		KeyMappingHelper.registerKeyMapping(MARK_KEY);
		// its own tick: auto record must also run while the feature is off, and outside a world
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (instance != null) {
				instance.autoTick(mc);
			}
		});
	}

	private void autoTick(Minecraft mc) {
		while (MARK_KEY.consumeClick()) {
			int mark = RecorderHooks.mark();
			if (mc.player != null) {
				mc.player.sendOverlayMessage(Component.literal(mark > 0
						? "Hinekora ▸ mark " + mark : "Hinekora ▸ not recording, no mark"));
			}
		}
		AutoRecord.Action action = AutoRecord.decide(new AutoRecord.State(auto.get(), enabled(),
				mc.player != null && mc.level != null, suppressed, RecorderHooks.nanosSinceInput(),
				TimeUnit.MINUTES.toNanos(idleStop.get().longValue())));
		if (action == AutoRecord.Action.NONE) {
			return;
		}
		byAuto = true;
		try {
			toggle(mc);
		} finally {
			byAuto = false;
		}
	}

	/** Records, it never acts: no macro stand-down, no watchdog. */
	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public void tick(Minecraft mc) {
		Session session = RecorderHooks.session();
		if (session == null) {
			toggle(mc); // starting failed; onToggle already said why
			return;
		}
		String fatal = session.fatal();
		if (fatal != null) {
			say(mc, "Recorder stopped: " + fatal);
			toggle(mc);
			return;
		}
		showDot = dot.get();
		session.tick(mc);
		if (session.ticks() % DISK_CHECK_EVERY == 0 && freeBytes(session.dir()) < STOP_FREE_BYTES) {
			say(mc, "Recorder stopped: under 2 GB free on the disk");
			toggle(mc);
			return;
		}
		String problem = session.videoProblem();
		if (problem != null && video.get() && !warnedVideo) {
			warnedVideo = true;
			say(mc, "Recorder: no video (" + problem + "); inputs and state still record");
		}
	}

	@Override
	public String status() {
		Session session = RecorderHooks.session();
		if (session == null) {
			return "";
		}
		long seconds = session.ticks() / 20;
		return String.format(Locale.ROOT, "REC %d:%02d", seconds / 60, seconds % 60);
	}

	@Override
	protected void onToggle() {
		Minecraft mc = Minecraft.getInstance();
		if (enabled()) {
			suppressed = false;
			start(mc);
		} else {
			suppressed = !byAuto;
			stop(mc);
		}
	}

	/**
	 * A new recording from this tick on, switching the recorder on if it was off.
	 * Its first ticks carry the loaded chunks and every change-only value again,
	 * so whoever reads from here needs nothing from before. False if it could not start.
	 */
	public static boolean restart(Minecraft mc) {
		if (instance == null) {
			return false;
		}
		instance.byAuto = true;
		try {
			if (instance.enabled()) {
				instance.start(mc);
			} else {
				instance.toggle(mc);
			}
		} finally {
			instance.byAuto = false;
		}
		return RecorderHooks.recording();
	}

	public static double entityRange() {
		return ENTITY_RANGE;
	}

	private void start(Minecraft mc) {
		stop(mc); // never two at once
		warnedVideo = false;
		try {
			Path recordings = recordingsDir();
			Files.createDirectories(recordings);
			if (freeBytes(recordings) < START_FREE_BYTES) {
				say(mc, "Recorder not started: under 5 GB free on the disk holding " + recordings);
				return;
			}
			Optional<VideoEncoder.Toolchain> tools = toolchain.getNow(Optional.empty());
			Session session = Session.start(mc, recordings, sessionSettings(), tools, noVideoReason(tools));
			RecorderHooks.attach(session);
			note(mc, "Recorder: saving to " + session.dir());
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Recorder could not start", e);
			say(mc, "Recorder could not start: " + e.getMessage());
		}
	}

	private void stop(Minecraft mc) {
		Session session = RecorderHooks.detach();
		if (session != null) {
			session.stop();
			RecorderHooks.finishing(session);
			note(mc, String.format(Locale.ROOT, "Recorder: stopped after %d ticks; files finish in the background",
					session.ticks()));
		}
	}

	/** Why this session will have no video, or null when it will. */
	private String noVideoReason(Optional<VideoEncoder.Toolchain> tools) {
		if (!video.get()) {
			return "off in settings";
		}
		if (!toolchain.isDone()) {
			return "still looking for ffmpeg; toggle again in a few seconds";
		}
		return tools.isEmpty() ? "ffmpeg not found (brew install ffmpeg)" : null;
	}

	private Session.Settings sessionSettings() {
		int height = switch (videoSize.get()) {
			case "480p" -> 480;
			case "720p" -> 720;
			default -> 360;
		};
		return new Session.Settings(video.get(), height, segmentLength.get().intValue(),
				new GameSampler.Config(blockCube.get().intValue(), ENTITY_RANGE));
	}

	/** Free space where {@code path} lives; unknown counts as plenty rather than blocking the recording. */
	private static long freeBytes(Path path) {
		try {
			return Files.getFileStore(path).getUsableSpace();
		} catch (IOException | RuntimeException e) {
			return Long.MAX_VALUE;
		}
	}

	/** Routine start and stop lines: in the chat when the player toggled, only in the log when auto record did. */
	private void note(Minecraft mc, String text) {
		if (byAuto) {
			LOGGER.info(text);
		} else {
			say(mc, text);
		}
	}

	private static void say(Minecraft mc, String text) {
		LOGGER.info(text);
		if (mc.player != null) {
			mc.player.sendSystemMessage(Component.literal("Hinekora ▸ " + text));
		}
	}
}
