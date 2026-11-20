package dev.hinekora.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.HashSet;
import java.util.Set;

/**
 * What the policy wants for the next tick: the keys to hold (the recorder's
 * "km" names), how far to turn in degrees, and the hotbar slot, -1 to leave it.
 */
record Action(Set<String> keys, double yaw, double pitch, int slot, String goal) {
	/** Further than a hand turns a mouse in one tick; a reply past it is broken, not bold. */
	static final double MAX_YAW = 60;
	static final double MAX_PITCH = 30;

	/** Reads one reply line; throws IllegalArgumentException when it is not an action. */
	static Action parse(String line) {
		try {
			JsonObject reply = JsonParser.parseString(line).getAsJsonObject();
			Set<String> keys = new HashSet<>();
			for (JsonElement key : reply.getAsJsonArray("keys")) {
				keys.add(key.getAsString());
			}
			double yaw = reply.get("yaw").getAsDouble();
			double pitch = reply.get("pitch").getAsDouble();
			int slot = reply.has("slot") ? reply.get("slot").getAsInt() : -1;
			if (!(Math.abs(yaw) <= MAX_YAW && Math.abs(pitch) <= MAX_PITCH) || slot < -1 || slot > 8) {
				throw new IllegalArgumentException("out of range: " + line);
			}
			JsonElement goal = reply.get("goal");
			return new Action(Set.copyOf(keys), yaw, pitch, slot,
					goal == null || goal.isJsonNull() ? "" : goal.toString());
		} catch (IllegalStateException | NullPointerException | ClassCastException
				| com.google.gson.JsonParseException e) {
			throw new IllegalArgumentException("not an action: " + line, e);
		}
	}
}
