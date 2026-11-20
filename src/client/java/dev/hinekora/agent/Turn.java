package dev.hinekora.agent;

/**
 * A camera turn spread over the frames of one tick, the way a hand on a mouse
 * turns: a little every frame. The policy gives the whole turn of the next
 * tick at once; applied in one step the view would jump twenty times a second.
 * Whatever the frames have not turned by the start of the tick is turned
 * then, so the tick itself always sees the whole turn.
 */
final class Turn {
	static final long TICK_NANOS = 50_000_000L;

	private double yaw;
	private double pitch;
	private double yawGiven;
	private double pitchGiven;
	private long started;

	/** A new turn to spread from {@code now}; anything left of the last one is dropped with it. */
	void start(double yaw, double pitch, long now) {
		this.yaw = yaw;
		this.pitch = pitch;
		this.yawGiven = 0;
		this.pitchGiven = 0;
		this.started = now;
	}

	/** The {yaw, pitch} degrees due since the last call, for a frame at {@code now}. */
	double[] take(long now) {
		double share = Math.clamp((now - started) / (double) TICK_NANOS, 0, 1);
		return give(yaw * share, pitch * share);
	}

	/** Everything not yet turned. */
	double[] rest() {
		return give(yaw, pitch);
	}

	private double[] give(double yawDue, double pitchDue) {
		double[] step = {yawDue - yawGiven, pitchDue - pitchGiven};
		yawGiven = yawDue;
		pitchGiven = pitchDue;
		return step;
	}
}
