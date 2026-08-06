package dev.hinekora.feature;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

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

	/**
	 * A set of block types, edited in the menu with a searchable picker. Stored
	 * as registry ids so the config stays readable and survives a block that no
	 * longer exists (an unknown id is dropped on load rather than failing it).
	 */
	public static final class Blocks extends Setting<Set<Block>> {
		public Blocks(String name, String description) {
			super(name, description, new LinkedHashSet<>());
		}

		public boolean contains(Block block) {
			return get().contains(block);
		}

		public void toggle(Block block) {
			if (!get().remove(block)) {
				get().add(block);
			}
		}

		public static String idOf(Block block) {
			return BuiltInRegistries.BLOCK.getKey(block).toString();
		}

		@Override
		public JsonElement toJson() {
			JsonArray array = new JsonArray();
			get().forEach(block -> array.add(idOf(block)));
			return array;
		}

		@Override
		public void fromJson(JsonElement json) {
			if (!json.isJsonArray()) {
				return;
			}
			Set<Block> blocks = new LinkedHashSet<>();
			for (JsonElement element : json.getAsJsonArray()) {
				if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
					continue;
				}
				Identifier id = Identifier.tryParse(element.getAsString());
				// getValue returns the default (air) for anything unknown, which we drop
				Block block = id == null ? null : BuiltInRegistries.BLOCK.getValue(id);
				if (block != null && block != net.minecraft.world.level.block.Blocks.AIR) {
					blocks.add(block);
				}
			}
			set(blocks);
		}
	}

	/**
	 * A set of name fragments matched against what an entity is called. Servers
	 * name their mobs rather than using distinct entity types — the same zombie
	 * class is a dozen different creatures depending on its nametag — so a type
	 * filter cannot tell them apart and a name filter can.
	 */
	public static final class Names extends Setting<Set<String>> {
		public Names(String name, String description) {
			super(name, description, new LinkedHashSet<>());
		}

		/** True if any fragment appears in {@code candidate}, case-insensitively. */
		public boolean matches(String candidate) {
			if (candidate == null || candidate.isEmpty()) {
				return false;
			}
			String haystack = candidate.toLowerCase(Locale.ROOT);
			for (String fragment : get()) {
				if (haystack.contains(fragment.toLowerCase(Locale.ROOT))) {
					return true;
				}
			}
			return false;
		}

		/** Adds the fragment, or removes it when it is already there. Returns true if added. */
		public boolean toggle(String fragment) {
			String trimmed = fragment.trim();
			if (trimmed.isEmpty() || !get().add(trimmed)) {
				get().remove(trimmed);
				return false;
			}
			return true;
		}

		@Override
		public JsonElement toJson() {
			JsonArray array = new JsonArray();
			get().forEach(array::add);
			return array;
		}

		@Override
		public void fromJson(JsonElement json) {
			if (!json.isJsonArray()) {
				return;
			}
			Set<String> names = new LinkedHashSet<>();
			for (JsonElement element : json.getAsJsonArray()) {
				if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
						&& !element.getAsString().isBlank()) {
					names.add(element.getAsString().trim());
				}
			}
			set(names);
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
