package dev.hinekora.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class TurnTest {
	private static final double EPS = 1e-9;

	@Test
	void framesAddUpToTheWholeTurn() {
		Turn turn = new Turn();
		turn.start(10, -4, 1_000);
		assertArrayEquals(new double[] {2.5, -1}, turn.take(1_000 + Turn.TICK_NANOS / 4), EPS);
		assertArrayEquals(new double[] {2.5, -1}, turn.take(1_000 + Turn.TICK_NANOS / 2), EPS);
		assertArrayEquals(new double[] {5, -2}, turn.rest(), EPS); // the tick takes what the frames have not
		assertArrayEquals(new double[] {0, 0}, turn.rest(), EPS);
		assertArrayEquals(new double[] {0, 0}, turn.take(1_000 + Turn.TICK_NANOS), EPS);
	}

	@Test
	void aLateFrameNeverTurnsPastTheEnd() {
		Turn turn = new Turn();
		turn.start(6, 0, 0);
		assertArrayEquals(new double[] {6, 0}, turn.take(10 * Turn.TICK_NANOS), EPS);
		turn.start(-3, 1, 0); // a new turn starts from nothing given
		assertArrayEquals(new double[] {-3, 1}, turn.rest(), EPS);
	}
}
