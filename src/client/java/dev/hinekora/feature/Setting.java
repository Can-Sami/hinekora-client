package dev.hinekora.feature;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import net.minecraft.util.Mth;

import java.util.Locale;

/**
 * One tunable value a feature exposes in the menu. Settings serialize
 * themselves, so unknown or malformed config entries are simply ignored.
 */
public abstract class Setting<T> {
	public final String name;
	/** One short line; shown in the menu footer while the row is hovered. */
	public final String description;
	private T value;

	protected Setting(String name, String description, T defaultValue) {
		this.name = name;
		this.description = description;
		this.value = defaultValue;
	}

	public T get() {
		return value;
	}

	public void set(T newValue) {
		value = newValue;
	}

	public abstract JsonElement toJson();

	/** Restore from config; ignores anything that isn't the expected shape. */
	public abstract void fromJson(JsonElement json);

	public static final class Bool extends Setting<Boolean> {
		public Bool(String name, String description, boolean defaultValue) {
			super(name, description, defaultValue);
		}

		@Override
		public JsonElement toJson() {
			return new JsonPrimitive(get());
		}

		@Override
		public void fromJson(JsonElement json) {
			if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isBoolean()) {
				set(json.getAsBoolean());
			}
		}
	}

	public static final class Num extends Setting<Double> {
		public final double min;
		public final double max;
		public final double step;
		public final String unit;

		public Num(String name, String description, double defaultValue,
				double min, double max, double step, String unit) {
			super(name, description, defaultValue);
			this.min = min;
			this.max = max;
			this.step = step;
			this.unit = unit;
		}

		/** Snaps to the step grid and clamps, so no caller can set a wild value. */
		@Override
		public void set(Double newValue) {
			super.set(Mth.clamp(Math.round(newValue / step) * step, min, max));
		}

		/** Value with its unit, e.g. "8 blocks" or "0.5 s". */
		public String display() {
			double v = get();
			String number = step >= 1 ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.1f", v);
			return unit.isEmpty() ? number : number + " " + unit;
		}

		@Override
		public JsonElement toJson() {
			return new JsonPrimitive(get());
		}

		@Override
		public void fromJson(JsonElement json) {
			if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isNumber()) {
				set(json.getAsDouble()); // set() clamps, so a bad file can't smuggle wild values
			}
		}
	}
}
