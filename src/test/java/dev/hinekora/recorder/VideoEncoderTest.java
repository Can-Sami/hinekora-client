package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Runs the real ffmpeg when one is installed; the ffmpeg-dependent tests are skipped otherwise. */
class VideoEncoderTest {
	private static final int SRC_W = 64;
	private static final int SRC_H = 36;
	private static final int OUT_W = 64;
	private static final int OUT_H = 36;
	private static final Duration WAIT = Duration.ofSeconds(30);
	/** Colour error YUV 4:2:0 and H.264 may add to a flat area. */
	private static final int TOLERANCE = 40;

	private static VideoEncoder.Toolchain tools() {
		Optional<VideoEncoder.Toolchain> found = VideoEncoder.probe();
		assumeTrue(found.isPresent(), "ffmpeg not installed");
		// x264 rather than the hardware encoder: same on every machine, and fine at this size
		return new VideoEncoder.Toolchain(found.get().ffmpeg(), List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "10"));
	}

	private static byte[] borrow(VideoEncoder encoder, int size) {
		long deadline = System.nanoTime() + WAIT.toNanos();
		while (System.nanoTime() < deadline) {
			byte[] buffer = encoder.borrow(size);
			if (buffer != null) {
				return buffer;
			}
			Thread.onSpinWait();
		}
		return fail("the encoder never gave a buffer back");
	}

	/** An upright image with {@code top} over {@code bottom}, laid out bottom row first like a GPU readback. */
	private static void fillBottomUp(byte[] raw, int top, int bottom) {
		for (int row = 0; row < SRC_H; row++) {
			int imageRow = SRC_H - 1 - row;
			int color = imageRow < SRC_H / 2 ? top : bottom;
			for (int x = 0; x < SRC_W; x++) {
				int i = (row * SRC_W + x) * 4;
				raw[i] = (byte) (color >> 16);
				raw[i + 1] = (byte) (color >> 8);
				raw[i + 2] = (byte) color;
				raw[i + 3] = (byte) 0xFF;
			}
		}
	}

	private static void submit(VideoEncoder encoder, int segment, int top, int bottom) {
		byte[] raw = borrow(encoder, SRC_W * SRC_H * 4);
		fillBottomUp(raw, top, bottom);
		encoder.submit(segment, raw, SRC_W, SRC_H, true);
	}

	private static byte[] decode(String ffmpeg, Path file) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(ffmpeg, "-v", "error", "-i", file.toString(),
				"-f", "rawvideo", "-pix_fmt", "rgb24", "-").start();
		byte[] out = process.getInputStream().readAllBytes();
		assertTrue(process.waitFor(30, TimeUnit.SECONDS));
		return out;
	}

	private static void assertPixel(byte[] video, int frame, int x, int y, int expected) {
		int i = (frame * OUT_W * OUT_H + y * OUT_W + x) * 3;
		int[] got = {video[i] & 0xFF, video[i + 1] & 0xFF, video[i + 2] & 0xFF};
		int[] want = {(expected >> 16) & 0xFF, (expected >> 8) & 0xFF, expected & 0xFF};
		for (int c = 0; c < 3; c++) {
			int channel = c;
			assertTrue(Math.abs(got[c] - want[c]) <= TOLERANCE, () -> String.format(
					"frame %d pixel (%d,%d) channel %d: got %d, want %d", frame, x, y, channel, got[channel], want[channel]));
		}
	}

	@Test
	void framesStayInOrderUprightAndDuplicatesRepeatThePreviousFrame(@TempDir Path dir) throws Exception {
		VideoEncoder.Toolchain tools = tools();
		VideoEncoder encoder = new VideoEncoder(tools, dir, OUT_W, OUT_H, 20, 3);
		submit(encoder, 0, 0xFF0000, 0x000000); // red over black
		encoder.duplicate(0);
		submit(encoder, 0, 0x0000FF, 0x0000FF); // blue
		submit(encoder, 1, 0x00FF00, 0x00FF00); // green, next segment
		encoder.close();

		assertTrue(encoder.await(WAIT));
		assertTrue(encoder.failure().isEmpty(), () -> encoder.failure().get().toString());
		byte[] first = decode(tools.ffmpeg(), VideoEncoder.file(dir, 0));
		assertEquals(3 * OUT_W * OUT_H * 3, first.length);
		assertPixel(first, 0, 32, 4, 0xFF0000); // the top really is on top
		assertPixel(first, 0, 32, 31, 0x000000);
		assertPixel(first, 1, 32, 4, 0xFF0000); // the duplicate is frame 0 again
		assertPixel(first, 1, 32, 31, 0x000000);
		assertPixel(first, 2, 32, 18, 0x0000FF);
		byte[] second = decode(tools.ffmpeg(), VideoEncoder.file(dir, 1));
		assertEquals(OUT_W * OUT_H * 3, second.length);
		assertPixel(second, 0, 32, 18, 0x00FF00);
		assertEquals(java.util.Map.of(0, 3L, 1, 1L), encoder.segmentFrames());
		assertEquals(1, encoder.duplicates());
	}

	@Test
	void aFailedEncoderReportsItAndKeepsReturningBuffers(@TempDir Path dir) {
		VideoEncoder encoder = new VideoEncoder(
				new VideoEncoder.Toolchain(dir.resolve("no-such-ffmpeg").toString(), List.of()), dir, OUT_W, OUT_H, 20, 2);
		for (int i = 0; i < 10; i++) {
			submit(encoder, 0, 0, 0); // would hang in borrow if buffers stopped coming back
		}
		encoder.close();

		assertTrue(encoder.await(WAIT));
		assertTrue(encoder.failure().isPresent());
		assertEquals(0, encoder.frames());
	}

	@Test
	void borrowRunsDryOnceEveryBufferIsOutAndAResizeStartsAFreshPool(@TempDir Path dir) {
		VideoEncoder encoder = new VideoEncoder(
				new VideoEncoder.Toolchain("unused", List.of()), dir, OUT_W, OUT_H, 20, 2);
		byte[] first = encoder.borrow(16);
		byte[] second = encoder.borrow(16);

		assertNotNull(first);
		assertNotNull(second);
		assertNull(encoder.borrow(16));
		encoder.giveBack(first);
		assertNotNull(encoder.borrow(16));
		assertNotNull(encoder.borrow(32)); // the window was resized: old buffers no longer count
		encoder.giveBack(second); // an old-size buffer coming back late is simply dropped
		assertNotNull(encoder.borrow(32));
		assertNull(encoder.borrow(32));
		encoder.close();
		assertTrue(encoder.await(WAIT));
	}

	@Test
	void probeFindsARunnableFfmpegAndACodec() {
		Optional<VideoEncoder.Toolchain> found = VideoEncoder.probe();
		assumeTrue(found.isPresent(), "ffmpeg not installed");
		assertTrue(found.get().codecArgs().contains("-c:v"));
		assertTrue(found.get().ffmpeg().endsWith("ffmpeg"));
	}
}
