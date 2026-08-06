package dev.hinekora.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hinekora.HinekoraClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The mob names a picker can offer, grouped by where they are fought. Unlike
 * blocks there is no registry to read: a server's creatures are nametags, not
 * entity types, so the list is shipped as a resource rather than discovered.
 *
 * <p>Absent or malformed the list is simply empty — the name filters still work
 * by typing a fragment or by looking at a mob, so a missing file costs the
 * convenience of browsing and nothing else.
 */
public final class MobList {
	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	private static final String RESOURCE = "/assets/hinekora/mobs.json";

	private static final Map<String, List<String>> GROUPS = new LinkedHashMap<>();
	private static final List<Entry> ALL = new ArrayList<>();

	/** One offered name and the group it came from, so the picker can show both. */
	public record Entry(String name, String group) {
	}

	private MobList() {
	}

	public static void load() {
		GROUPS.clear();
		ALL.clear();
		try (InputStream in = MobList.class.getResourceAsStream(RESOURCE)) {
			if (in == null) {
				return; // not shipped in this build; the picker just has nothing to browse
			}
			JsonObject root = JsonParser.parseReader(
					new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
			for (Map.Entry<String, JsonElement> group : root.entrySet()) {
				List<String> names = new ArrayList<>();
				group.getValue().getAsJsonArray().forEach(element -> {
					if (element.isJsonPrimitive() && !element.getAsString().isBlank()) {
						names.add(element.getAsString().trim());
					}
				});
				if (!names.isEmpty()) {
					GROUPS.put(group.getKey(), List.copyOf(names));
					names.forEach(name -> ALL.add(new Entry(name, group.getKey())));
				}
			}
		} catch (Exception e) {
			LOGGER.warn("Could not read {}; the mob picker will be empty", RESOURCE, e);
		}
	}

	public static boolean isEmpty() {
		return ALL.isEmpty();
	}

	public static Map<String, List<String>> groups() {
		return Map.copyOf(GROUPS);
	}

	/**
	 * Entries whose name or group contains the search text, capped. Searching the
	 * group too is what makes "dwarven" or "slayer" a useful thing to type.
	 */
	public static List<Entry> search(String text, int limit) {
		String needle = text.toLowerCase(Locale.ROOT).trim();
		List<Entry> found = new ArrayList<>();
		for (Entry entry : ALL) {
			if (needle.isEmpty()
					|| entry.name.toLowerCase(Locale.ROOT).contains(needle)
					|| entry.group.toLowerCase(Locale.ROOT).contains(needle)) {
				found.add(entry);
				if (found.size() >= limit) {
					break;
				}
			}
		}
		return found;
	}
}
