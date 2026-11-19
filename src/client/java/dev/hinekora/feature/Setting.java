package dev.hinekora.feature;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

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

		/** The block with this registry id, or null for one that no longer exists. */
		public static Block byId(String id) {
			Identifier key = Identifier.tryParse(id);
			// getValue returns the default (air) for anything unknown, which we drop
			Block block = key == null ? null : BuiltInRegistries.BLOCK.getValue(key);
			return block == null || block == net.minecraft.world.level.block.Blocks.AIR ? null : block;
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
				Block block = byId(element.getAsString());
				if (block != null) {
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

	/**
	 * One of a fixed set of named options. A number with the meanings buried in
	 * its description makes the reader translate "2" into a behaviour every time
	 * they open the menu; the option's own name does not need translating.
	 */
	public static final class Choice extends Setting<String> {
		/** The options in the order they are offered, each with what it does. */
		public final List<Option> options;

		/** One option: what it is called, and the line shown while it is hovered. */
		public record Option(String name, String description) {
		}

		public Choice(String name, String description, List<Option> options, String defaultOption) {
			super(name, description, defaultOption);
			this.options = List.copyOf(options);
		}

		public int index() {
			for (int i = 0; i < options.size(); i++) {
				if (options.get(i).name().equals(get())) {
					return i;
				}
			}
			return 0; // a config naming an option that no longer exists falls back to the first
		}

		public boolean is(String option) {
			return get().equals(option);
		}

		@Override
		public JsonElement toJson() {
			// stored by name, not index: reordering or inserting an option later would
			// silently change what an existing config selected
			return new JsonPrimitive(get());
		}

		@Override
		public void fromJson(JsonElement json) {
			if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
				String stored = json.getAsString();
				if (options.stream().anyMatch(option -> option.name().equals(stored))) {
					set(stored);
				}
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
			super.set(snap(newValue));
		}

		/** {@code value} on the step grid and inside the range. */
		public double snap(double value) {
			return Mth.clamp(Math.round(value / step) * step, min, max);
		}

		/** Value with its unit, e.g. "8 blocks" or "0.5 s". */
		public String display() {
			return display(get());
		}

		/** Any value of this setting's kind with its unit, for a per-block copy of it. */
		public String display(double value) {
			String number = step >= 1 ? String.valueOf((long) value) : String.format(Locale.ROOT, "%.1f", value);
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

	/**
	 * A {@link Num} per block, for the blocks that need their own value over the
	 * shared one the rest follow. The rows are the blocks of a {@link Blocks}
	 * filter — a block nobody mines has no use for its own value — and the range,
	 * step and unit are the shared setting's. Stored as registry id to value; an
	 * unknown id is dropped on load, the way the filter drops it.
	 */
	public static final class PerBlock extends Setting<Map<Block, Double>> {
		public final Blocks source;
		public final Num fallback;

		public PerBlock(String name, String description, Blocks source, Num fallback) {
			super(name, description, new LinkedHashMap<>());
			this.source = source;
			this.fallback = fallback;
		}

		/** This block's own value, or null while it follows {@link #fallback}. */
		public Double own(Block block) {
			return get().get(block);
		}

		/** The value in force for this block: its own, else the shared one. */
		public double effective(Block block) {
			Double own = get().get(block);
			return own == null ? fallback.get() : own;
		}

		public void put(Block block, double value) {
			get().put(block, fallback.snap(value));
		}

		public void clear(Block block) {
			get().remove(block);
		}

		@Override
		public JsonElement toJson() {
			JsonObject object = new JsonObject();
			get().forEach((block, value) -> object.addProperty(Blocks.idOf(block), value));
			return object;
		}

		@Override
		public void fromJson(JsonElement json) {
			if (!json.isJsonObject()) {
				return;
			}
			Map<Block, Double> values = new LinkedHashMap<>();
			for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
				Block block = Blocks.byId(entry.getKey());
				JsonElement value = entry.getValue();
				if (block != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
					values.put(block, fallback.snap(value.getAsDouble()));
				}
			}
			set(values);
		}
	}

	/**
	 * One of a list of named things the feature owns and may add to or rename
	 * at any time — a {@link Choice} whose options are not known when the
	 * setting is declared. Stored by name; a name that no longer exists is the
	 * feature's to fall back from, since only it knows what is there now.
	 */
	public static final class Pick extends Setting<String> {
		/** One item: its name, a short right-aligned detail, and the line shown while hovered. */
		public record Item(String name, String detail, String description) {
		}

		private final Supplier<List<Item>> items;
		private final BiPredicate<String, String> rename;

		/** {@code rename} takes (old, new) and answers whether it happened; null means names are fixed. */
		public Pick(String name, String description, Supplier<List<Item>> items, BiPredicate<String, String> rename) {
			super(name, description, "");
			this.items = items;
			this.rename = rename;
		}

		public List<Item> items() {
			return items.get();
		}

		public boolean renamable() {
			return rename != null;
		}

		public boolean rename(String from, String to) {
			String trimmed = to.trim();
			if (rename == null || trimmed.isEmpty() || trimmed.equals(from) || !rename.test(from, trimmed)) {
				return false;
			}
			if (get().equals(from)) {
				set(trimmed);
			}
			return true;
		}

		@Override
		public JsonElement toJson() {
			return new JsonPrimitive(get());
		}

		@Override
		public void fromJson(JsonElement json) {
			if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
				set(json.getAsString());
			}
		}
	}

	/** A button: something the feature does once when clicked, with nothing to store. */
	public static final class Action extends Setting<Runnable> {
		public Action(String name, String description, Runnable run) {
			super(name, description, run);
		}

		public void run() {
			get().run();
		}

		@Override
		public JsonElement toJson() {
			return JsonNull.INSTANCE;
		}

		@Override
		public void fromJson(JsonElement json) {
		}
	}
}
