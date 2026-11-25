package dev.hinekora.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.Collection;
import java.util.Locale;

/**
 * The first line the game sends: what the policy is to go for. `hka serve`
 * plans from it (which blocks to mine, which mobs to kill) and tells the
 * policy which hotbar slot to do each with.
 */
final class Hello {
	private Hello() {
	}

	/**
	 * @param kinds  what to mine: a name `hka serve` knows ("gemstone") or block
	 *               ids ("minecraft:mangrove_log"). Empty means mine nothing.
	 * @param mobs   kinds of entity to kill, as the recorder's {@code t} names
	 *               them ("zombie"). Empty means kill nothing.
	 * @param tool   the hotbar slot to mine with, 1 to 9 as the game shows them;
	 *               0 leaves it to `hka serve`, which takes the first tool there is
	 * @param weapon the same for the slot to fight with
	 */
	static String line(double entityRadius, Collection<String> kinds, Collection<String> mobs, int tool, int weapon) {
		JsonObject json = new JsonObject();
		json.addProperty("hello", 1);
		json.addProperty("entityRadius", entityRadius);
		json.add("kinds", strings(kinds));
		if (!mobs.isEmpty()) {
			json.add("mobs", strings(mobs));
		}
		if (tool > 0) {
			json.addProperty("tool", tool - 1); // the policy counts slots from 0
		}
		if (weapon > 0) {
			json.addProperty("weapon", weapon - 1);
		}
		return json.toString();
	}

	private static JsonArray strings(Collection<String> values) {
		JsonArray array = new JsonArray();
		for (String value : values) {
			String name = value.trim().toLowerCase(Locale.ROOT);
			if (!name.isEmpty()) {
				array.add(name);
			}
		}
		return array;
	}
}
