package dev.hinekora.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class HelloTest {
	private static JsonObject parse(String line) {
		return JsonParser.parseString(line).getAsJsonObject();
	}

	@Test
	void namesWhatToMineAndNothingElseWhenNothingElseIsSet() {
		String line = Hello.line(24.0, List.of("Gemstone"), Set.of(), 0, 0);
		JsonObject json = parse(line);
		assertFalse(line.contains("\n"), "one line: the policy reads a line at a time");
		assertEquals(1, json.get("hello").getAsInt());
		assertEquals(24.0, json.get("entityRadius").getAsDouble());
		assertEquals("[\"gemstone\"]", json.get("kinds").toString());
		assertFalse(json.has("mobs"));
		assertFalse(json.has("tool"), "0 leaves the slot to hka serve");
		assertFalse(json.has("weapon"));
	}

	@Test
	void sendsPickedBlocksMobsAndSlotsCountedFromZero() {
		JsonObject json = parse(Hello.line(12.0, List.of("minecraft:mangrove_log", "minecraft:fig_log"),
				List.of(" Zombie ", "wolf", " "), 1, 9));
		assertEquals("[\"minecraft:mangrove_log\",\"minecraft:fig_log\"]", json.get("kinds").toString());
		assertEquals("[\"zombie\",\"wolf\"]", json.get("mobs").toString());
		assertEquals(0, json.get("tool").getAsInt());
		assertEquals(8, json.get("weapon").getAsInt());
	}

	@Test
	void anEmptyListOfKindsIsSentAsOne() {
		JsonObject json = parse(Hello.line(24.0, List.of(), List.of("zombie"), 0, 3));
		assertEquals("[]", json.get("kinds").toString(), "killing only: said, not left out");
		assertEquals(2, json.get("weapon").getAsInt());
	}
}
