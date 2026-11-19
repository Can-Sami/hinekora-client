package dev.hinekora.recorder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * Writes the tick stream as gzipped JSON lines, one file per segment, on its
 * own thread so a slow disk never stalls the game. Every call here only
 * enqueues, and none of them waits longer than {@link #CONTROL_WAIT}: a writer
 * that falls that far behind, or dies, reports a {@link #failure} instead of
 * freezing the caller. The order of calls is the order on disk.
 *
 * <p>Flushes are sync flushes: everything written before one is decodable
 * even if the game dies before the file is closed.
 */
public final class SegmentWriter implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	private static final Duration CONTROL_WAIT = Duration.ofSeconds(1);

	private sealed interface Command permits Open, Line, Flush, Close {
	}

	private record Open(int segment) implements Command {
	}

	private record Line(String text) implements Command {
	}

	private record Flush() implements Command {
	}

	private record Close() implements Command {
	}

	private final Path dir;
	private final BlockingQueue<Command> queue;
	private final Thread thread;
	private final CountDownLatch finished = new CountDownLatch(1);
	private final AtomicLong written = new AtomicLong();
	private final AtomicLong dropped = new AtomicLong();
	private volatile Throwable failure;
	private volatile boolean closed;
	private OutputStream out;

	/** {@code capacity} lines may wait for the disk before new ones are dropped. */
	public SegmentWriter(Path dir, int capacity) {
		this.dir = dir;
		this.queue = new LinkedBlockingQueue<>(capacity);
		this.thread = new Thread(this::run, "hinekora-recorder-ticks");
		thread.setDaemon(true);
		thread.start();
	}

	public static Path file(Path dir, int segment) {
		return dir.resolve(String.format(Locale.ROOT, "ticks-%04d.jsonl.gz", segment));
	}

	public void open(int segment) {
		control(new Open(segment));
	}

	/** False when the line was dropped: the writer is closed, failed, or too far behind. */
	public boolean write(String line) {
		if (closed || failure != null || !queue.offer(new Line(line))) {
			dropped.incrementAndGet();
			return false;
		}
		return true;
	}

	/** Best effort: skipped while the queue is full, since the lines ahead of it will flush anyway. */
	public void flush() {
		if (!closed && failure == null) {
			queue.offer(new Flush());
		}
	}

	/** Finishes the current segment and stops the thread; returns at once, see {@link #await}. */
	@Override
	public synchronized void close() {
		if (closed) {
			return;
		}
		closed = true;
		if (!enqueue(new Close())) {
			thread.interrupt(); // could not queue the close: stop the thread directly
		}
	}

	/** Waits for {@link #close} to reach the disk; true if it did within {@code timeout}. */
	public boolean await(Duration timeout) {
		try {
			return finished.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	public long written() {
		return written.get();
	}

	public long dropped() {
		return dropped.get();
	}

	public Optional<Throwable> failure() {
		return Optional.ofNullable(failure);
	}

	/** A command that must not be lost: waits a little for room, and fails the writer if there is none. */
	private void control(Command command) {
		if (closed || failure != null) {
			return;
		}
		if (!enqueue(command)) {
			fail(new IOException("the tick writer fell more than " + CONTROL_WAIT.toSeconds()
					+ " s behind or stopped"));
		}
	}

	private boolean enqueue(Command command) {
		if (!thread.isAlive()) {
			return false;
		}
		try {
			return queue.offer(command, CONTROL_WAIT.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private void run() {
		try {
			while (true) {
				Command command = queue.take();
				if (command instanceof Close) {
					break;
				}
				if (failure == null) {
					try {
						handle(command);
					} catch (Throwable t) {
						fail(t); // keep taking, so nothing upstream waits on a dead consumer
					}
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			finish();
			finished.countDown();
		}
	}

	private void handle(Command command) throws IOException {
		switch (command) {
			case Open open -> {
				finish();
				Files.createDirectories(dir);
				out = new GZIPOutputStream(new BufferedOutputStream(
						Files.newOutputStream(file(dir, open.segment())), 1 << 16), 1 << 16, true);
			}
			case Line line -> {
				if (out != null) {
					out.write(line.text().getBytes(StandardCharsets.UTF_8));
					out.write('\n');
					written.incrementAndGet();
				}
			}
			case Flush flush -> {
				if (out != null) {
					out.flush();
				}
			}
			case Close close -> {
			}
		}
	}

	private void fail(Throwable cause) {
		if (failure == null) {
			failure = cause;
			LOGGER.error("Recorder could not write the tick stream in {}", dir, cause);
		}
	}

	private void finish() {
		if (out == null) {
			return;
		}
		try {
			out.close();
		} catch (IOException e) {
			fail(e);
		}
		out = null;
	}
}
