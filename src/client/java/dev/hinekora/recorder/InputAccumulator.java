package dev.hinekora.recorder;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.IntPredicate;

/**
 * The player's own keyboard and mouse between two ticks, from the raw device
 * callbacks. Raw, because the game's key mappings are also pressed by the
 * macros; only the device callbacks are the human alone.
 *
 * <p>A tick is 50 ms and a quick tap is shorter, so held state sampled at the
 * tick would lose it. Edges are kept per tick instead: a tap shows in both
 * {@code keysDown} and {@code keysUp} while never appearing in {@code keysHeld}.
 */
public final class InputAccumulator {
	public static final int RELEASE = 0;
	public static final int PRESS = 1;
	public static final int REPEAT = 2;
	public static final String KEY = "k";
	public static final String BUTTON = "m";
	/** More presses than this in one 50 ms tick is a stuck repeat or a macro pad; the edges still count. */
	static final int MAX_RAW = 64;

	/** One press or release, {@code micros} after the tick window opened. */
	public record RawEvent(long micros, String device, int code, int action) {
	}

	/** Everything the player did in one tick window; lists are sorted and immutable. */
	public record Frame(List<Integer> keysHeld, List<Integer> keysDown, List<Integer> keysUp,
			List<Integer> buttonsHeld, List<Integer> buttonsDown, List<Integer> buttonsUp,
			double dx, double dy, double scrollX, double scrollY, List<RawEvent> raw) {
	}

	private final TreeSet<Integer> keysHeld = new TreeSet<>();
	private final TreeSet<Integer> buttonsHeld = new TreeSet<>();
	private final TreeSet<Integer> keysDown = new TreeSet<>();
	private final TreeSet<Integer> keysUp = new TreeSet<>();
	private final TreeSet<Integer> buttonsDown = new TreeSet<>();
	private final TreeSet<Integer> buttonsUp = new TreeSet<>();
	private final List<RawEvent> raw = new ArrayList<>();
	private double dx;
	private double dy;
	private double scrollX;
	private double scrollY;
	private long windowStart;

	public InputAccumulator(long startNanos) {
		this.windowStart = startNanos;
	}

	/**
	 * Keys and buttons that were already down when recording began. Their press
	 * happened before the first tick, so they are held with no press edge.
	 */
	public synchronized void seedHeld(List<Integer> keys, List<Integer> buttons) {
		keysHeld.addAll(keys);
		buttonsHeld.addAll(buttons);
	}

	public synchronized void key(int code, int action, long nanos) {
		edge(KEY, code, action, nanos, keysHeld, keysDown, keysUp);
	}

	public synchronized void button(int button, int action, long nanos) {
		edge(BUTTON, button, action, nanos, buttonsHeld, buttonsDown, buttonsUp);
	}

	public synchronized void move(double deltaX, double deltaY) {
		dx += deltaX;
		dy += deltaY;
	}

	public synchronized void scroll(double x, double y) {
		scrollX += x;
		scrollY += y;
	}

	/**
	 * Drops held keys and buttons the device no longer reports down. A release
	 * can go missing when the window loses focus mid-press, and a key that is
	 * never released would read as held for the rest of the session.
	 */
	public synchronized void retainHeld(IntPredicate keyDown, IntPredicate buttonDown) {
		release(keysHeld, keysUp, keyDown);
		release(buttonsHeld, buttonsUp, buttonDown);
	}

	/** Closes the tick window at {@code nanos} and returns what happened in it. */
	public synchronized Frame drain(long nanos) {
		Frame frame = new Frame(List.copyOf(keysHeld), List.copyOf(keysDown), List.copyOf(keysUp),
				List.copyOf(buttonsHeld), List.copyOf(buttonsDown), List.copyOf(buttonsUp),
				dx, dy, scrollX, scrollY, List.copyOf(raw));
		keysDown.clear();
		keysUp.clear();
		buttonsDown.clear();
		buttonsUp.clear();
		raw.clear();
		dx = 0;
		dy = 0;
		scrollX = 0;
		scrollY = 0;
		windowStart = nanos;
		return frame;
	}

	private void edge(String device, int code, int action, long nanos,
			TreeSet<Integer> held, TreeSet<Integer> down, TreeSet<Integer> up) {
		if (action == PRESS) {
			held.add(code);
			down.add(code);
		} else if (action == RELEASE) {
			held.remove(code);
			up.add(code);
		} else {
			return; // key repeat: the key was already down, nothing new happened
		}
		if (raw.size() < MAX_RAW) {
			raw.add(new RawEvent(Math.max(0, (nanos - windowStart) / 1_000), device, code, action));
		}
	}

	private static void release(TreeSet<Integer> held, TreeSet<Integer> up, IntPredicate stillDown) {
		held.removeIf(code -> {
			if (stillDown.test(code)) {
				return false;
			}
			up.add(code);
			return true;
		});
	}
}
