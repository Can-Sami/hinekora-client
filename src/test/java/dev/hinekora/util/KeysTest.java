package dev.hinekora.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeysTest {
	/** A key the way the game keeps one: held, or with "Toggle" set, where a press flips it and a release is nothing. */
	private static final class Key implements Keys.Press {
		private final boolean toggle;
		private boolean down;
		private int changes;

		private Key(boolean toggle) {
			this.toggle = toggle;
		}

		@Override
		public void setDown(boolean to) {
			boolean before = down;
			if (!toggle) {
				down = to;
			} else if (to) {
				down = !down;
			}
			changes += before == down ? 0 : 1;
		}

		private boolean put(boolean to) {
			return Keys.put(() -> down, this, to);
		}
	}

	@Test
	void aToggleKeyHeldForManyTicksGoesDownOnceAndStaysDown() {
		Key sprint = new Key(true);
		assertTrue(sprint.put(true));
		for (int tick = 0; tick < 100; tick++) {
			assertFalse(sprint.put(true), "down already: not touched again");
			assertTrue(sprint.down);
		}
		assertEquals(1, sprint.changes, "pressing it every tick would flip it every tick");
	}

	@Test
	void aToggleKeyIsLetUpWithAPressSinceAReleaseDoesNothing() {
		Key sneak = new Key(true);
		sneak.put(true);
		assertTrue(sneak.put(false));
		assertFalse(sneak.down);
		assertFalse(sneak.put(false), "up already");
		assertEquals(2, sneak.changes);
	}

	@Test
	void aHeldKeyGoesDownAndUpAsAsked() {
		Key forward = new Key(false);
		assertTrue(forward.put(true));
		assertFalse(forward.put(true));
		assertTrue(forward.down);
		assertTrue(forward.put(false));
		assertFalse(forward.down);
		assertEquals(2, forward.changes);
	}
}
