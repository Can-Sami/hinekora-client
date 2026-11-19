package dev.hinekora.recorder;

/**
 * When the recorder switches itself on and off. Recording that has to be
 * remembered does not happen, so with "Auto record" on it runs whenever the
 * player is playing, and stops once they have not touched the mouse or
 * keyboard for a while, which also splits a day into one folder per sitting.
 */
final class AutoRecord {
	enum Action {
		NONE, START, STOP
	}

	/**
	 * {@code suppressed}: the player switched the recorder off by hand, or it
	 * failed; either way it must not come back by itself. {@code idleLimitNanos}
	 * of 0 means never idle.
	 */
	record State(boolean auto, boolean recording, boolean inWorld, boolean suppressed,
			long nanosSinceInput, long idleLimitNanos) {
		boolean idle() {
			return idleLimitNanos > 0 && nanosSinceInput > idleLimitNanos;
		}
	}

	private AutoRecord() {
	}

	static Action decide(State state) {
		if (!state.auto()) {
			return Action.NONE;
		}
		if (state.recording()) {
			return state.idle() ? Action.STOP : Action.NONE;
		}
		return state.inWorld() && !state.suppressed() && !state.idle() ? Action.START : Action.NONE;
	}
}
