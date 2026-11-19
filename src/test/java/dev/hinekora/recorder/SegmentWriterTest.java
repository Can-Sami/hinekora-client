package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SegmentWriterTest {
	private static final Duration WAIT = Duration.ofSeconds(5);

	private static List<String> read(Path file) throws IOException {
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(
				new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
			return reader.lines().toList();
		}
	}

	@Test
	void linesLandInTheOpenSegment(@TempDir Path dir) throws IOException {
		SegmentWriter writer = new SegmentWriter(dir, 100);
		writer.open(0);
		writer.write("{\"t\":0}");
		writer.write("{\"t\":1}");
		writer.close();

		assertTrue(writer.await(WAIT));
		assertEquals(List.of("{\"t\":0}", "{\"t\":1}"), read(SegmentWriter.file(dir, 0)));
		assertEquals(2, writer.written());
	}

	@Test
	void openingTheNextSegmentFinishesThePreviousOne(@TempDir Path dir) throws IOException {
		SegmentWriter writer = new SegmentWriter(dir, 100);
		writer.open(0);
		writer.write("a");
		writer.open(1);
		writer.write("b");
		writer.write("c");
		writer.close();

		assertTrue(writer.await(WAIT));
		assertEquals(List.of("a"), read(SegmentWriter.file(dir, 0)));
		assertEquals(List.of("b", "c"), read(SegmentWriter.file(dir, 1)));
	}

	@Test
	void writesAfterCloseAreRefused(@TempDir Path dir) {
		SegmentWriter writer = new SegmentWriter(dir, 100);
		writer.open(0);
		writer.close();
		writer.close(); // idempotent

		assertFalse(writer.write("late"));
		assertTrue(writer.await(WAIT));
	}

	@Test
	void anUnwritableFolderIsReportedAndNoCallBlocks(@TempDir Path dir) throws IOException {
		Path notADirectory = Files.writeString(dir.resolve("taken"), "a file where the folder should go");
		SegmentWriter writer = new SegmentWriter(notADirectory, 4);
		long start = System.nanoTime();
		writer.open(0);
		long deadline = System.nanoTime() + WAIT.toNanos();
		while (writer.failure().isEmpty() && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
		for (int i = 0; i < 100; i++) {
			writer.write("line " + i);
			writer.flush();
		}
		writer.open(1);
		writer.close();

		assertTrue(writer.failure().isPresent());
		assertTrue(writer.await(WAIT));
		assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0,
				"a failed writer must not hold up its caller");
		assertEquals(0, writer.written());
	}

	@Test
	void flushedLinesAreReadableBeforeClose(@TempDir Path dir) throws Exception {
		SegmentWriter writer = new SegmentWriter(dir, 100);
		writer.open(0);
		writer.write("x");
		writer.flush();

		// a crash after a flush must still leave the flushed lines on disk
		long deadline = System.nanoTime() + WAIT.toNanos();
		Path file = SegmentWriter.file(dir, 0);
		while ((!Files.exists(file) || Files.size(file) < 10) && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
		try (var in = new GZIPInputStream(Files.newInputStream(SegmentWriter.file(dir, 0)))) {
			byte[] head = in.readNBytes(1);
			assertEquals("x", new String(head, StandardCharsets.UTF_8));
		}
		writer.close();
		assertTrue(writer.await(WAIT));
	}
}
