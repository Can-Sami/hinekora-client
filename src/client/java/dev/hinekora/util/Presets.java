package dev.hinekora.util;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ready-made name lists for the mobs worth filtering on Hypixel SkyBlock, so a
 * name filter does not have to be typed out one fragment at a time.
 *
 * <p>Every entry here is a name fragment matched case-insensitively against
 * whatever the mob is called, which is why the misspelling below is kept
 * exactly as the server writes it.
 */
public final class Presets {
	private static final Map<String, List<String>> MOBS = new LinkedHashMap<>();

	static {
		MOBS.put("zealots", List.of("Zealot", "Bruiser"));
		MOBS.put("endermen", List.of("Enderman", "Zealot", "Endermite"));
		// the Dwarven Mines commission mobs, with the names V5 matches on
		MOBS.put("goblins", List.of("Goblin", "Weakling", "Knifethrower", "Fireslinger"));
		MOBS.put("icewalkers", List.of("Ice Walker", "Glacite Walker"));
		// Two spellings on purpose. V5 matches "Treasuer Hunter" and documents it as
		// Hypixel's own typo, but the wiki has no such string anywhere and calls the
		// Dwarven mob "Treasure Hoarder". Rather than bet on one, match both: a
		// fragment that hits nothing costs nothing, and guessing wrong finds no mobs.
		MOBS.put("treasure", List.of("Treasuer Hunter", "Treasure Hoarder"));
		MOBS.put("pests", List.of("Pest", "Mite", "Cricket", "Moth", "Earthworm",
				"Slug", "Beetle", "Locust", "Rat", "Mosquito", "Fly"));
	}

	private Presets() {
	}

	public static List<String> names() {
		return List.copyOf(MOBS.keySet());
	}

	/** The fragments for a preset, or an empty list when there is no such preset. */
	public static List<String> mobs(String preset) {
		return MOBS.getOrDefault(preset.toLowerCase(java.util.Locale.ROOT), List.of());
	}
}
