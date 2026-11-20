package dev.hinekora.recorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One recording, from switching the recorder on to switching it off: a folder
 * with meta.json, the tick stream in gzipped JSON-line segments, and a video
 * file per segment whose frame N is the tick whose "vf" is N. Main thread only,
 * apart from the input callbacks, which {@link InputAccumulator} guards, and
 * the background finish after {@link #stop}.
 */
final class Session {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final int SCHEMA = 2;
	/** A burst (a portal, a crit) is hundreds of packets; the first few say what and where. */
	private static final int MAX_PARTICLES_PER_TICK = 32;
	private static final int TICKS_PER_SECOND = 20;
	private static final int FLUSH_EVERY = TICKS_PER_SECOND;
	/** Ten minutes of ticks may wait for a slow disk before lines are dropped. */
	private static final int LINE_BACKLOG = 12_000;
	private static final int RAW_FRAME_BUFFERS = 4;
	/** Longer than this between two ticks and the player was away (loading, disconnected). */
	private static final long GAP_NANOS = TimeUnit.SECONDS.toNanos(1);
	/** GPU copies normally land within a frame or two; past this they are not coming. */
	private static final Duration DRAIN_WAIT = Duration.ofSeconds(5);
	private static final Duration FINISH_WAIT = Duration.ofSeconds(20);
	private static final DateTimeFormatter FOLDER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT);

	/** The recorder's settings at the moment recording started. */
	record Settings(boolean video, int videoHeight, int segmentMinutes, GameSampler.Config sampling) {
	}

	private final Path dir;
	private final Settings settings;
	private final Instant started = Instant.now();
	private final InputAccumulator input = new InputAccumulator(System.nanoTime());
	private final GameSampler sampler;
	private final ChunkDumper chunks = new ChunkDumper();
	private final SegmentWriter writer;
	private final VideoEncoder encoder;
	private final FrameGrabber grabber;
	private final String noVideo;
	private final CountDownLatch finished = new CountDownLatch(1);
	/** Counted down once every GPU copy asked for has landed, or when they never will. */
	private final CountDownLatch drained = new CountDownLatch(1);
	private List<JsonObject> events = new ArrayList<>();
	private long tick;
	private int segment;
	private long segmentTicks;
	private int videoFrame;
	private long skippedFrames;
	private long videoStoppedAt = -1;
	private long renderFrames;
	private long lastTickNanos;
	private int framebufferWidth;
	private int framebufferHeight;
	private String lastActionBar = "";
	private int particles;
	private int marks;
	private boolean stopped;
	/** meta.json as of the start, built on the main thread; the end adds counters to a copy. */
	private JsonObject baseMeta;

	private Session(Minecraft mc, Path dir, Settings settings, Optional<VideoEncoder.Toolchain> tools, String noVideo) {
		this.dir = dir;
		this.settings = settings;
		this.sampler = new GameSampler(settings.sampling());
		this.writer = new SegmentWriter(dir, LINE_BACKLOG);
		VideoEncoder video = null;
		if (noVideo == null && tools.isPresent()) {
			RenderTarget target = mc.gameRenderer.mainRenderTarget();
			int[] size = FrameScaler.outputSize(target.width, target.height, settings.videoHeight());
			video = new VideoEncoder(tools.get(), dir, size[0], size[1], TICKS_PER_SECOND, RAW_FRAME_BUFFERS);
		}
		this.encoder = video;
		this.grabber = video == null ? null : new FrameGrabber(video);
		this.noVideo = video == null ? (noVideo == null ? "no ffmpeg" : noVideo) : null;
		writer.open(segment);
	}

	/**
	 * Starts a recording in a new timestamped folder under {@code recordings}.
	 * {@code noVideo} is why there will be no video, or null to record it with {@code tools}.
	 */
	static Session start(Minecraft mc, Path recordings, Settings settings, Optional<VideoEncoder.Toolchain> tools,
			String noVideo) throws IOException {
		Path dir = recordings.resolve(LocalDateTime.now().format(FOLDER));
		Files.createDirectories(dir);
		Session session = new Session(mc, dir, settings, tools, noVideo);
		session.seedHeld(mc.getWindow());
		try {
			session.baseMeta = session.meta(mc);
			Files.writeString(dir.resolve("meta.json"), GSON.toJson(session.baseMeta), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			session.abort();
			throw e;
		}
		return session;
	}

	Path dir() {
		return dir;
	}

	/** Recording can begin mid-stride; a key already down would otherwise be missing until its next press. */
	private void seedHeld(Window window) {
		List<Integer> keys = new ArrayList<>();
		for (int key = GLFW.GLFW_KEY_SPACE; key <= GLFW.GLFW_KEY_LAST; key++) {
			if (InputConstants.isKeyDown(window, key)) {
				keys.add(key);
			}
		}
		List<Integer> buttons = new ArrayList<>();
		for (int button = GLFW.GLFW_MOUSE_BUTTON_1; button <= GLFW.GLFW_MOUSE_BUTTON_LAST; button++) {
			if (GLFW.glfwGetMouseButton(window.handle(), button) == GLFW.GLFW_PRESS) {
				buttons.add(button);
			}
		}
		input.seedHeld(keys, buttons);
	}

	/** Null while video records fine; otherwise why there is none. */
	String videoProblem() {
		if (noVideo != null) {
			return noVideo;
		}
		if (grabber.failure() != null) {
			return grabber.failure();
		}
		return encoder.failure().map(e -> "encoder: " + e).orElse(null);
	}

	/** Why the session cannot go on, or null. A tick stream that cannot be written is no recording. */
	String fatal() {
		return writer.failure().map(e -> "cannot write " + dir + ": " + e.getMessage()).orElse(null);
	}

	long ticks() {
		return tick;
	}

	InputAccumulator input() {
		return input;
	}

	void frameRendered() {
		renderFrames++;
	}

	void event(JsonObject event) {
		if (!stopped) {
			events.add(event);
		}
	}

	void actionBar(String text) {
		// Hypixel resends the action bar about once a second whether or not it changed
		if (!text.equals(lastActionBar)) {
			lastActionBar = text;
			JsonObject event = GameSampler.event("ab");
			event.addProperty("txt", text);
			event(event);
		}
	}

	void blockChange(BlockPos pos, BlockState state) {
		event(GameSampler.blockChange(pos, state));
	}

	void chunk(int x, int z) {
		if (!stopped) {
			chunks.queue(x, z);
		}
	}

	/** Whether this tick still has room for another particle event. */
	boolean takeParticle() {
		return particles++ < MAX_PARTICLES_PER_TICK;
	}

	/** The player pressed the mark key: something here is worth finding again. */
	int mark() {
		JsonObject event = GameSampler.event("mark");
		event.addProperty("n", ++marks);
		event(event);
		return marks;
	}

	/** One tick record; mc.player, mc.level and mc.gameMode are non-null. */
	void tick(Minecraft mc) {
		if (stopped) {
			return;
		}
		if (segmentTicks >= (long) settings.segmentMinutes() * 60 * TICKS_PER_SECOND) {
			rotate();
		}
		long now = System.nanoTime();
		noteGap(now);
		noteFramebuffer(mc);
		Window window = mc.getWindow();
		input.retainHeld(key -> InputConstants.isKeyDown(window, key),
				button -> GLFW.glfwGetMouseButton(window.handle(), button) == GLFW.GLFW_PRESS);
		InputAccumulator.Frame frame = input.drain(now);

		JsonObject record = new JsonObject();
		record.addProperty("t", tick);
		record.addProperty("ms", System.currentTimeMillis());
		record.addProperty("vf", grabFrame(mc));
		record.addProperty("rf", renderFrames);
		JsonObject in = input(frame);
		if (in.size() > 0) {
			record.add("in", in);
		}
		sampler.fast(mc, record);
		sampler.slow(mc, tick, this::event);
		chunks.drain(mc, this::event);
		if (particles > MAX_PARTICLES_PER_TICK) {
			JsonObject more = GameSampler.event("par_more");
			more.addProperty("n", particles - MAX_PARTICLES_PER_TICK);
			event(more);
		}
		particles = 0;
		if (!events.isEmpty()) {
			JsonArray drained = new JsonArray();
			events.forEach(drained::add);
			record.add("ev", drained);
			events = new ArrayList<>();
		}
		String line = record.toString();
		writer.write(line);
		RecorderHooks.line(line);
		tick++;
		segmentTicks++;
		if (tick % FLUSH_EVERY == 0) {
			writer.flush();
		}
	}

	/** Ends the recording; the files finish in the background, see {@link #awaitFinished}. */
	void stop() {
		if (stopped) {
			return;
		}
		stopped = true;
		writer.flush();
		writer.close();
		if (grabber != null) {
			grabber.closeThen(drained::countDown);
		} else {
			drained.countDown();
		}
		Thread.ofVirtual().name("hinekora-recorder-finish").start(() -> {
			await(drained, DRAIN_WAIT); // a lost GPU copy must not keep ffmpeg open forever
			if (encoder != null) {
				encoder.close();
			}
			finish();
		});
	}

	/** The game is closing: copies still on the GPU will never land, so close now and wait for the files. */
	void shutdown() {
		stop();
		drained.countDown();
		awaitFinished(FINISH_WAIT.multipliedBy(2));
	}

	boolean awaitFinished(Duration timeout) {
		return await(finished, timeout);
	}

	/** Undoes a start that failed half way: stop the threads, leave nothing running. */
	private void abort() {
		stopped = true;
		writer.close();
		if (encoder != null) {
			encoder.close();
		}
		finished.countDown();
	}

	private void finish() {
		try {
			writer.await(FINISH_WAIT);
			if (encoder != null) {
				encoder.await(FINISH_WAIT);
			}
			writeEndMeta();
		} finally {
			finished.countDown();
		}
	}

	/** The tick's frame index, or -1. Once the video has failed no index is handed out again. */
	private int grabFrame(Minecraft mc) {
		if (grabber == null) {
			return -1;
		}
		if (videoProblem() != null) {
			if (videoStoppedAt < 0) {
				videoStoppedAt = tick;
				JsonObject event = GameSampler.event("video_stopped");
				event.addProperty("why", videoProblem());
				event(event);
			}
			return -1;
		}
		if (grabber.grab(mc, segment)) {
			return videoFrame++;
		}
		skippedFrames++;
		return -1;
	}

	/** Input that piled up while no ticks ran would land in one tick with nonsense timing; drop it. */
	private void noteGap(long now) {
		if (lastTickNanos != 0 && now - lastTickNanos > GAP_NANOS) {
			input.drain(now);
			JsonObject event = GameSampler.event("gap");
			event.addProperty("ms", TimeUnit.NANOSECONDS.toMillis(now - lastTickNanos));
			event(event);
		}
		lastTickNanos = now;
	}

	/** A resized window stretches into the fixed video size; say when it happens. */
	private void noteFramebuffer(Minecraft mc) {
		RenderTarget target = mc.gameRenderer.mainRenderTarget();
		if (target.width != framebufferWidth || target.height != framebufferHeight) {
			framebufferWidth = target.width;
			framebufferHeight = target.height;
			JsonObject event = GameSampler.event("fb");
			JsonArray size = new JsonArray();
			size.add(target.width);
			size.add(target.height);
			event.add("v", size);
			event(event);
		}
	}

	private void rotate() {
		segment++;
		segmentTicks = 0;
		videoFrame = 0;
		writer.open(segment);
	}

	private static JsonObject input(InputAccumulator.Frame frame) {
		JsonObject in = new JsonObject();
		putList(in, "kh", frame.keysHeld());
		putList(in, "kd", frame.keysDown());
		putList(in, "ku", frame.keysUp());
		putList(in, "mh", frame.buttonsHeld());
		putList(in, "md", frame.buttonsDown());
		putList(in, "mu", frame.buttonsUp());
		if (frame.dx() != 0 || frame.dy() != 0) {
			JsonArray delta = new JsonArray();
			delta.add(GameSampler.round(frame.dx(), 100));
			delta.add(GameSampler.round(frame.dy(), 100));
			in.add("d", delta);
		}
		if (frame.scrollX() != 0 || frame.scrollY() != 0) {
			JsonArray scroll = new JsonArray();
			scroll.add(frame.scrollX());
			scroll.add(frame.scrollY());
			in.add("s", scroll);
		}
		if (!frame.raw().isEmpty()) {
			JsonArray raw = new JsonArray();
			for (InputAccumulator.RawEvent event : frame.raw()) {
				JsonArray entry = new JsonArray();
				entry.add(event.micros());
				entry.add(event.device());
				entry.add(event.code());
				entry.add(event.action());
				raw.add(entry);
			}
			in.add("raw", raw);
		}
		return in;
	}

	private static void putList(JsonObject in, String key, List<Integer> values) {
		if (!values.isEmpty()) {
			JsonArray array = new JsonArray();
			values.forEach(array::add);
			in.add(key, array);
		}
	}

	private static boolean await(CountDownLatch latch, Duration timeout) {
		try {
			return latch.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private synchronized void writeEndMeta() {
		try {
			JsonObject meta = baseMeta.deepCopy();
			meta.addProperty("ended", Instant.now().toString());
			meta.addProperty("ticks", tick);
			meta.addProperty("segments", segment + 1);
			meta.addProperty("linesWritten", writer.written());
			meta.addProperty("linesDropped", writer.dropped());
			meta.addProperty("marks", marks);
			if (encoder != null) {
				meta.addProperty("videoFrames", encoder.frames());
				meta.addProperty("videoDuplicates", encoder.duplicates());
				meta.addProperty("videoSkippedTicks", skippedFrames);
				JsonObject perSegment = new JsonObject();
				for (Map.Entry<Integer, Long> entry : encoder.segmentFrames().entrySet()) {
					perSegment.addProperty(String.format(Locale.ROOT, "%04d", entry.getKey()), entry.getValue());
				}
				meta.add("videoFramesPerSegment", perSegment);
				if (videoStoppedAt >= 0) {
					meta.addProperty("videoStoppedAtTick", videoStoppedAt);
				}
			}
			String problem = videoProblem();
			if (problem != null) {
				meta.addProperty("videoProblem", problem);
			}
			Files.writeString(dir.resolve("meta.json"), GSON.toJson(meta), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Recorder could not finish {}", dir.resolve("meta.json"), e);
		}
	}

	/** Everything needed to read the rest: settings that shape what the frames and inputs mean. */
	private JsonObject meta(Minecraft mc) {
		JsonObject meta = new JsonObject();
		meta.addProperty("schema", SCHEMA);
		meta.addProperty("format", "docs/recorder.md in the hinekora repo");
		meta.addProperty("started", started.toString());
		meta.addProperty("tickRate", TICKS_PER_SECOND);
		meta.addProperty("mod", version("hinekora"));
		meta.addProperty("minecraft", version("minecraft"));
		meta.addProperty("player", mc.getUser().getName());
		if (mc.getCurrentServer() != null) {
			meta.addProperty("server", mc.getCurrentServer().ip);
		}
		meta.add("window", window(mc));
		meta.add("options", options(mc.options));
		meta.add("keys", keys(mc.options));
		meta.add("video", video());
		JsonObject sampling = new JsonObject();
		sampling.addProperty("segmentMinutes", settings.segmentMinutes());
		sampling.addProperty("voxelRadius", settings.sampling().voxelRadius());
		sampling.addProperty("entityRadius", settings.sampling().entityRadius());
		meta.add("sampling", sampling);
		return meta;
	}

	private static JsonObject window(Minecraft mc) {
		Window window = mc.getWindow();
		RenderTarget target = mc.gameRenderer.mainRenderTarget();
		JsonObject out = new JsonObject();
		out.addProperty("width", window.getScreenWidth());
		out.addProperty("height", window.getScreenHeight());
		out.addProperty("framebufferWidth", target.width);
		out.addProperty("framebufferHeight", target.height);
		out.addProperty("guiScaledWidth", window.getGuiScaledWidth());
		out.addProperty("guiScaledHeight", window.getGuiScaledHeight());
		out.addProperty("fullscreen", window.isFullscreen());
		return out;
	}

	private static JsonObject options(Options options) {
		JsonObject out = new JsonObject();
		out.addProperty("fov", options.fov().get());
		out.addProperty("fovEffectScale", options.fovEffectScale().get());
		out.addProperty("sensitivity", options.sensitivity().get());
		out.addProperty("rawMouseInput", options.rawMouseInput().get());
		out.addProperty("invertMouseX", options.invertMouseX().get());
		out.addProperty("invertMouseY", options.invertMouseY().get());
		out.addProperty("autoJump", options.autoJump().get());
		out.addProperty("toggleCrouch", options.toggleCrouch().get());
		out.addProperty("toggleSprint", options.toggleSprint().get());
		out.addProperty("renderDistance", options.renderDistance().get());
		out.addProperty("guiScale", options.guiScale().get());
		JsonArray packs = new JsonArray();
		options.resourcePacks.forEach(packs::add);
		out.add("resourcePacks", packs);
		return out;
	}

	/** Mapping name to bound key, so the GLFW codes in "in" can be read as actions. */
	private static JsonObject keys(Options options) {
		JsonObject out = new JsonObject();
		for (KeyMapping mapping : options.keyMappings) {
			out.addProperty(mapping.getName(), mapping.saveString());
		}
		return out;
	}

	private JsonObject video() {
		JsonObject out = new JsonObject();
		out.addProperty("enabled", encoder != null);
		if (encoder != null) {
			out.addProperty("width", encoder.width());
			out.addProperty("height", encoder.height());
			out.addProperty("fps", TICKS_PER_SECOND);
		}
		String problem = videoProblem();
		if (problem != null) {
			out.addProperty("problem", problem);
		}
		return out;
	}

	private static String version(String modId) {
		return net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer(modId)
				.map(container -> container.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
	}
}
