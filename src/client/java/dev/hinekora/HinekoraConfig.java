package dev.hinekora;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads and writes config/hinekora.json. Settings validate their own values,
 * so a hand-edited or corrupt file degrades to defaults instead of crashing.
 */
public final class HinekoraConfig {
	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("hinekora.json");

	private HinekoraConfig() {
	}

	public static void load(List<Feature> features) {
		if (!Files.exists(PATH)) {
			return;
		}
		try {
			JsonObject root = JsonParser.parseString(Files.readString(PATH)).getAsJsonObject();
			for (Feature feature : features) {
				if (!(root.get(feature.name()) instanceof JsonObject section)) {
					continue;
				}
				for (Setting<?> setting : feature.settings()) {
					JsonElement value = section.get(setting.name);
					if (value != null) {
						setting.fromJson(value);
					}
				}
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not read {}; using default settings", PATH, e);
		}
	}

	public static void save(List<Feature> features) {
		JsonObject root = new JsonObject();
		for (Feature feature : features) {
			JsonObject section = new JsonObject();
			for (Setting<?> setting : feature.settings()) {
				section.add(setting.name, setting.toJson());
			}
			root.add(feature.name(), section);
		}
		try {
			Files.writeString(PATH, GSON.toJson(root));
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", PATH, e);
		}
	}
}
