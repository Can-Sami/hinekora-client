package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;

import static dev.hinekora.recorder.AutoRecord.Action.NONE;
import static dev.hinekora.recorder.AutoRecord.Action.START;
import static dev.hinekora.recorder.AutoRecord.Action.STOP;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AutoRecordTest {
	private static final long SECOND = 1_000_000_000L;
	private static final long IDLE = 180 * SECOND;

	private static AutoRecord.Action decide(boolean auto, boolean recording, boolean inWorld, boolean suppressed,
			long sinceInput) {
		return AutoRecord.decide(new AutoRecord.State(auto, recording, inWorld, suppressed, sinceInput, IDLE));
	}

	@Test
	void startsWhenPlayingAndNotRecording() {
		assertEquals(START, decide(true, false, true, false, 2 * SECOND));
	}

	@Test
	void doesNothingWhenSwitchedOff() {
		assertEquals(NONE, decide(false, false, true, false, 2 * SECOND));
		assertEquals(NONE, decide(false, true, true, false, 10 * IDLE));
	}

	@Test
	void doesNotStartOutsideAWorld() {
		assertEquals(NONE, decide(true, false, false, false, 2 * SECOND));
	}

	@Test
	void doesNotStartAgainAfterThePlayerSwitchedItOff() {
		assertEquals(NONE, decide(true, false, true, true, 2 * SECOND));
	}

	@Test
	void stopsAfterTheIdleLimitAndStaysStoppedUntilInput() {
		assertEquals(NONE, decide(true, true, true, false, IDLE));
		assertEquals(STOP, decide(true, true, true, false, IDLE + 1));
		assertEquals(NONE, decide(true, false, true, false, IDLE + 1));
		assertEquals(START, decide(true, false, true, false, 0));
	}

	@Test
	void stopsWhenIdleEvenOutsideAWorld() {
		assertEquals(STOP, decide(true, true, false, false, IDLE + 1));
	}

	@Test
	void zeroIdleLimitNeverStopsAndAlwaysStarts() {
		AutoRecord.State recording = new AutoRecord.State(true, true, true, false, 100 * IDLE, 0);
		AutoRecord.State waiting = new AutoRecord.State(true, false, true, false, 100 * IDLE, 0);
		assertEquals(NONE, AutoRecord.decide(recording));
		assertEquals(START, AutoRecord.decide(waiting));
	}
}
