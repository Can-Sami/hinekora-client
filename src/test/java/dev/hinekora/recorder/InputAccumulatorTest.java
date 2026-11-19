package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.hinekora.recorder.InputAccumulator.PRESS;
import static dev.hinekora.recorder.InputAccumulator.RELEASE;
import static dev.hinekora.recorder.InputAccumulator.REPEAT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputAccumulatorTest {
	private static final int W = 87;
	private static final int SPACE = 32;
	private static final long MS = 1_000_000L;

	@Test
	void tapInsideOneTickIsDownAndUpButNotHeld() {
		InputAccumulator input = new InputAccumulator(0);
		input.key(SPACE, PRESS, 10 * MS);
		input.key(SPACE, RELEASE, 30 * MS);

		InputAccumulator.Frame frame = input.drain(50 * MS);

		assertEquals(List.of(SPACE), frame.keysDown());
		assertEquals(List.of(SPACE), frame.keysUp());
		assertEquals(List.of(), frame.keysHeld());
	}

	@Test
	void heldKeyStaysHeldAcrossTicksWithoutNewEdges() {
		InputAccumulator input = new InputAccumulator(0);
		input.key(W, PRESS, 5 * MS);
		input.drain(50 * MS);

		InputAccumulator.Frame next = input.drain(100 * MS);

		assertEquals(List.of(W), next.keysHeld());
		assertEquals(List.of(), next.keysDown());
		assertEquals(List.of(), next.keysUp());
	}

	@Test
	void keyRepeatIsNotAnEdge() {
		InputAccumulator input = new InputAccumulator(0);
		input.key(W, PRESS, MS);
		input.drain(50 * MS);
		input.key(W, REPEAT, 60 * MS);

		InputAccumulator.Frame frame = input.drain(100 * MS);

		assertEquals(List.of(), frame.keysDown());
		assertTrue(frame.raw().isEmpty());
	}

	@Test
	void mouseMovementAndScrollSumWithinATickAndReset() {
		InputAccumulator input = new InputAccumulator(0);
		input.move(3, -1);
		input.move(2, 4);
		input.scroll(0, 1);
		input.scroll(0, 1);

		InputAccumulator.Frame frame = input.drain(50 * MS);
		InputAccumulator.Frame quiet = input.drain(100 * MS);

		assertEquals(5, frame.dx());
		assertEquals(3, frame.dy());
		assertEquals(2, frame.scrollY());
		assertEquals(0, quiet.dx());
		assertEquals(0, quiet.scrollY());
	}

	@Test
	void buttonsAreTrackedApartFromKeys() {
		InputAccumulator input = new InputAccumulator(0);
		input.button(0, PRESS, MS);

		InputAccumulator.Frame frame = input.drain(50 * MS);

		assertEquals(List.of(0), frame.buttonsHeld());
		assertEquals(List.of(0), frame.buttonsDown());
		assertEquals(List.of(), frame.keysHeld());
	}

	@Test
	void retainHeldDropsKeysTheDeviceNoLongerReportsDown() {
		InputAccumulator input = new InputAccumulator(0);
		input.key(W, PRESS, MS);
		input.button(0, PRESS, MS);
		input.drain(50 * MS);

		// focus was lost and the release never arrived
		input.retainHeld(code -> false, button -> true);
		InputAccumulator.Frame frame = input.drain(100 * MS);

		assertEquals(List.of(), frame.keysHeld());
		assertEquals(List.of(W), frame.keysUp());
		assertEquals(List.of(0), frame.buttonsHeld());
	}

	@Test
	void rawEventsCarryTheirOffsetFromTheStartOfTheTick() {
		InputAccumulator input = new InputAccumulator(0);
		input.drain(50 * MS);
		input.key(W, PRESS, 62 * MS);
		input.button(1, PRESS, 75 * MS);

		InputAccumulator.Frame frame = input.drain(100 * MS);

		assertEquals(List.of(
				new InputAccumulator.RawEvent(12_000, InputAccumulator.KEY, W, PRESS),
				new InputAccumulator.RawEvent(25_000, InputAccumulator.BUTTON, 1, PRESS)), frame.raw());
	}

	@Test
	void rawEventsAreCappedPerTickButEdgesAreNot() {
		InputAccumulator input = new InputAccumulator(0);
		for (int i = 0; i < InputAccumulator.MAX_RAW + 10; i++) {
			input.key(1000 + i, PRESS, MS);
		}

		InputAccumulator.Frame frame = input.drain(50 * MS);

		assertEquals(InputAccumulator.MAX_RAW, frame.raw().size());
		assertEquals(InputAccumulator.MAX_RAW + 10, frame.keysDown().size());
	}

	@Test
	void frameListsAreSortedAndIndependentOfLaterInput() {
		InputAccumulator input = new InputAccumulator(0);
		input.key(SPACE, PRESS, MS);
		input.key(W, PRESS, MS);
		input.key(65, PRESS, MS);

		InputAccumulator.Frame frame = input.drain(50 * MS);
		input.key(68, PRESS, 60 * MS);

		assertEquals(List.of(SPACE, 65, W), frame.keysHeld());
	}

	@Test
	void keysAlreadyDownAtTheStartAreHeldWithoutAPressEdge() {
		InputAccumulator input = new InputAccumulator(0);
		input.seedHeld(List.of(W), List.of(0));

		InputAccumulator.Frame first = input.drain(50 * MS);
		input.key(W, RELEASE, 60 * MS);
		InputAccumulator.Frame second = input.drain(100 * MS);

		assertEquals(List.of(W), first.keysHeld());
		assertEquals(List.of(0), first.buttonsHeld());
		assertEquals(List.of(), first.keysDown());
		assertEquals(List.of(), first.raw());
		assertEquals(List.of(), second.keysHeld());
		assertEquals(List.of(W), second.keysUp());
	}
}
