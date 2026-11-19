package dev.hinekora.recorder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Turns captured frames into one H.264 file per segment through an ffmpeg
 * child process, scaling on its own thread so the render thread only pays
 * for a memory copy.
 *
 * <p>Frame N of a segment file is the Nth {@link #submit} or {@link #duplicate}
 * for that segment, in call order. The tick stream relies on that to point
 * at its frame, so a frame that cannot be produced must still be filled with a
 * duplicate, never skipped. Once the encoder has failed it writes nothing more,
 * and callers must stop handing out frame indices ({@link #failure}).
 *
 * <p>Files are fragmented MP4: a recording cut short by a crash still plays
 * up to its last fragment.
 */
public final class VideoEncoder implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	/** Where Homebrew and the usual installers put it; a game launcher's PATH often lacks them. */
	private static final List<String> FFMPEG_CANDIDATES = List.of(
			"ffmpeg", "/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg");
	private static final Duration PROCESS_EXIT = Duration.ofSeconds(20);
	private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);

	/** The ffmpeg to run and the codec arguments it supports; probing it takes a while, so it is done once. */
	public record Toolchain(String ffmpeg, List<String> codecArgs) {
	}

	private sealed interface Item permits Frame, Duplicate, Close {
	}

	private record Frame(int segment, byte[] rgba, int width, int height, boolean bottomUp) implements Item {
	}

	private record Duplicate(int segment) implements Item {
	}

	private record Close() implements Item {
	}

	private final Toolchain tools;
	private final Path dir;
	private final int width;
	private final int height;
	private final int fps;
	private final int poolSize;
	private final byte[] scaled;
	private final BlockingQueue<Item> queue = new LinkedBlockingQueue<>();
	private final ArrayDeque<byte[]> free = new ArrayDeque<>();
	private final CountDownLatch finished = new CountDownLatch(1);
	private final AtomicLong frames = new AtomicLong();
	private final AtomicLong duplicates = new AtomicLong();
	private final Map<Integer, Long> segmentFrames = new ConcurrentHashMap<>();
	private int pooledSize = -1;
	private int outstanding;
	private volatile Throwable failure;
	private volatile boolean closed;
	private Process process;
	private OutputStream stdin;
	private int segment = -1;
	private boolean haveFrame;

	/** {@code rawBuffers} full-size captures may be in flight at once; more are refused by {@link #borrow}. */
	public VideoEncoder(Toolchain tools, Path dir, int width, int height, int fps, int rawBuffers) {
		this.tools = tools;
		this.dir = dir;
		this.width = width;
		this.height = height;
		this.fps = fps;
		this.poolSize = rawBuffers;
		this.scaled = new byte[width * height * 3];
		Thread thread = new Thread(this::run, "hinekora-recorder-video");
		thread.setDaemon(true);
		thread.start();
	}

	public static Path file(Path dir, int segment) {
		return dir.resolve(String.format(Locale.ROOT, "video-%04d.mp4", segment));
	}

	/** Finds ffmpeg and picks a codec. Runs processes and waits on them: never on the render thread. */
	public static Optional<Toolchain> probe() {
		for (String candidate : FFMPEG_CANDIDATES) {
			if (run(candidate, "-version").isPresent()) {
				return Optional.of(new Toolchain(candidate, pickCodec(candidate)));
			}
		}
		return Optional.empty();
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/**
	 * A buffer of at least {@code size} bytes to copy a capture into, or null
	 * when all of them are still waiting to be encoded. Hand it to
	 * {@link #submit}, or back with {@link #giveBack} if the capture fails.
	 */
	public synchronized byte[] borrow(int size) {
		if (size != pooledSize) {
			free.clear(); // a resize: the old buffers are dropped as they come back
			pooledSize = size;
			outstanding = 0;
		}
		if (!free.isEmpty()) {
			outstanding++;
			return free.pop();
		}
		if (outstanding >= poolSize) {
			return null;
		}
		outstanding++;
		return new byte[size];
	}

	public synchronized void giveBack(byte[] buffer) {
		if (buffer.length == pooledSize && outstanding > 0) {
			outstanding--;
			free.push(buffer);
		}
	}

	/** Queues one captured frame for {@code segment}; the buffer goes back to the pool once scaled. */
	public void submit(int segment, byte[] rgba, int sourceWidth, int sourceHeight, boolean bottomUp) {
		if (closed) {
			giveBack(rgba);
			return;
		}
		queue.add(new Frame(segment, rgba, sourceWidth, sourceHeight, bottomUp));
	}

	/** Fills the next frame of {@code segment} with a copy of the last one (black if there is none). */
	public void duplicate(int segment) {
		if (!closed) {
			queue.add(new Duplicate(segment));
		}
	}

	/** Finishes the last segment file; returns at once, see {@link #await}. Safe from any thread. */
	@Override
	public synchronized void close() {
		if (!closed) {
			closed = true;
			queue.add(new Close());
		}
	}

	public boolean await(Duration timeout) {
		try {
			return finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	public long frames() {
		return frames.get();
	}

	public long duplicates() {
		return duplicates.get();
	}

	/** Frames actually written per segment; a tick whose vf is at or past its segment's count has no frame. */
	public Map<Integer, Long> segmentFrames() {
		return new TreeMap<>(segmentFrames);
	}

	public Optional<Throwable> failure() {
		return Optional.ofNullable(failure);
	}

	private void run() {
		try {
			while (true) {
				Item item = queue.take();
				if (item instanceof Close) {
					break;
				}
				try {
					handle(item);
				} catch (Throwable t) {
					// anything at all: record it and keep draining, so buffers keep coming back
					fail(t);
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			endSegment();
			finished.countDown();
		}
	}

	private void handle(Item item) throws IOException {
		switch (item) {
			case Frame frame -> {
				boolean scaledOk = false;
				try {
					if (failure == null) {
						FrameScaler.scale(frame.rgba(), frame.width(), frame.height(), frame.bottomUp(),
								scaled, width, height);
						haveFrame = true;
						scaledOk = true;
					}
				} catch (RuntimeException e) {
					// a half-written buffer is not "the previous frame"; blank it rather than repeat it
					haveFrame = false;
					LOGGER.error("Recorder could not scale a {}x{} frame", frame.width(), frame.height(), e);
				} finally {
					giveBack(frame.rgba());
				}
				emit(frame.segment(), !scaledOk);
			}
			case Duplicate duplicate -> emit(duplicate.segment(), true);
			case Close close -> {
			}
		}
	}

	private void emit(int forSegment, boolean duplicate) throws IOException {
		if (failure != null) {
			return;
		}
		if (forSegment != segment) {
			endSegment();
			startSegment(forSegment);
		}
		if (duplicate && !haveFrame) {
			java.util.Arrays.fill(scaled, (byte) 0);
		}
		stdin.write(scaled);
		frames.incrementAndGet();
		segmentFrames.merge(forSegment, 1L, Long::sum);
		if (duplicate) {
			duplicates.incrementAndGet();
		}
	}

	private void startSegment(int next) throws IOException {
		Files.createDirectories(dir);
		Path out = file(dir, next);
		List<String> command = new ArrayList<>(List.of(tools.ffmpeg(), "-hide_banner", "-loglevel", "error", "-y",
				"-f", "rawvideo", "-pix_fmt", "rgb24",
				"-s", width + "x" + height, "-framerate", String.valueOf(fps), "-i", "-", "-an"));
		command.addAll(tools.codecArgs());
		command.addAll(List.of("-pix_fmt", "yuv420p", "-g", String.valueOf(fps * 2),
				"-movflags", "+frag_keyframe+empty_moov+default_base_moof", out.toString()));
		segment = next;
		segmentFrames.putIfAbsent(next, 0L);
		process = new ProcessBuilder(command)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(dir.resolve(String.format(Locale.ROOT, "video-%04d.log", next)).toFile())
				.start();
		stdin = process.getOutputStream();
	}

	private void endSegment() {
		if (process == null) {
			return;
		}
		try {
			stdin.close();
			if (!process.waitFor(PROCESS_EXIT.toSeconds(), TimeUnit.SECONDS)) {
				LOGGER.warn("Recorder's ffmpeg did not finish segment {} in time", segment);
				process.destroy();
			} else if (process.exitValue() != 0) {
				LOGGER.warn("Recorder's ffmpeg exited {} on segment {}; see its log beside the video",
						process.exitValue(), segment);
			}
		} catch (IOException e) {
			LOGGER.error("Recorder could not finish video segment {}", segment, e);
			process.destroy();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			process.destroy();
		}
		process = null;
		stdin = null;
	}

	private void fail(Throwable cause) {
		if (failure == null) {
			failure = cause;
			LOGGER.error("Recorder video encoding failed in {}", dir, cause);
		}
		if (process != null) {
			process.destroy();
			process = null;
			stdin = null;
		}
	}

	/** The Mac's hardware encoder costs almost no CPU next to the game; x264 everywhere else. */
	private static List<String> pickCodec(String ffmpeg) {
		boolean videoToolbox = run(ffmpeg, "-hide_banner", "-encoders")
				.map(out -> out.contains(" h264_videotoolbox "))
				.orElse(false);
		if (videoToolbox) {
			return List.of("-c:v", "h264_videotoolbox", "-b:v", "1500k", "-realtime", "1");
		}
		return List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "23");
	}

	/** The command's output if it ran and exited 0 within the timeout. */
	private static Optional<String> run(String... command) {
		Process probe = null;
		try {
			probe = new ProcessBuilder(command).redirectErrorStream(true).start();
			Process running = probe;
			// read on the side so a chatty process cannot fill the pipe and never exit
			var output = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
				try {
					return new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
				} catch (IOException e) {
					return "";
				}
			}, Thread::startVirtualThread);
			if (!probe.waitFor(PROBE_TIMEOUT.toSeconds(), TimeUnit.SECONDS) || probe.exitValue() != 0) {
				return Optional.empty();
			}
			return Optional.of(output.get(PROBE_TIMEOUT.toSeconds(), TimeUnit.SECONDS));
		} catch (IOException e) {
			return Optional.empty();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		} catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
			return Optional.empty();
		} finally {
			if (probe != null && probe.isAlive()) {
				probe.destroyForcibly();
			}
		}
	}
}
