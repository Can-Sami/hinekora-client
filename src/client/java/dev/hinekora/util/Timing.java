package dev.hinekora.util;

import java.util.concurrent.ThreadLocalRandom;

/**
 * A wall-clock delay gate. Every automated action draws its wait from a range
 * in real milliseconds rather than counting ticks, so timings never collapse
 * onto exact 50ms multiples the way a tick counter forces them to.
 *
 * <p>The client can still only act on tick boundaries, so a range narrower
 * than ~50ms buys nothing; keep ranges wider than one tick to stay continuous.
 */
public final class Timing {
	private long readyAt;

	/** True once the scheduled wait has elapsed (or nothing was scheduled). */
	public boolean ready() {
		return System.currentTimeMillis() >= readyAt;
	}

	/** Block until a uniformly random wait in [minMs, maxMs] has passed. */
	public void schedule(long minMs, long maxMs) {
		readyAt = System.currentTimeMillis() + random(minMs, maxMs);
	}

	public void clear() {
		readyAt = 0;
	}

	/** Milliseconds remaining, or 0 if ready. */
	public long remaining() {
		return Math.max(0, readyAt - System.currentTimeMillis());
	}

	public static long random(long minMs, long maxMs) {
		return maxMs <= minMs ? minMs : ThreadLocalRandom.current().nextLong(minMs, maxMs + 1);
	}

	/** True with the given probability; for the occasional slower human lapse. */
	public static boolean chance(double probability) {
		return ThreadLocalRandom.current().nextDouble() < probability;
	}
}
