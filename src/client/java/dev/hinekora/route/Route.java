package dev.hinekora.route;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hinekora.HinekoraClient;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A named list of positions the player walks between, recorded in game rather
 * than searched for. Every heavy V5 macro — commissions, tunnels, pest hunting
 * — walks a fixed circuit that a human already knows, so replaying a recorded
 * circuit gets the same result as a pathfinder without a pathfinder, and never
 * routes through somewhere a person would not have gone.
 *
 * <p>Routes live in config/hinekora-routes.json so they survive a restart and
 * can be hand-edited. A malformed entry is dropped rather than failing the load.
 */
public final class Route {
	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path PATH =
			FabricLoader.getInstance().getConfigDir().resolve("hinekora-routes.json");

	private static final Map<String, Route> ROUTES = new LinkedHashMap<>();

	public final String name;
	private final List<Vec3> points = new ArrayList<>();

	private Route(String name) {
		this.name = name;
	}

	public List<Vec3> points() {
		return List.copyOf(points);
	}

	public int size() {
		return points.size();
	}

	public Vec3 point(int index) {
		return points.get(index);
	}

	public void add(Vec3 point) {
		points.add(point);
	}

	/** Drops the last point; returns false when there was nothing to drop. */
	public boolean removeLast() {
		return !points.isEmpty() && points.remove(points.size() - 1) != null;
	}

	public void clear() {
		points.clear();
	}

	// ---- registry ----

	public static Route of(String name) {
		return ROUTES.computeIfAbsent(name, Route::new);
	}

	public static Route find(String name) {
		return ROUTES.get(name);
	}

	public static List<String> names() {
		return List.copyOf(ROUTES.keySet());
	}

	public static boolean delete(String name) {
		return ROUTES.remove(name) != null;
	}

	public static void load() {
		if (!Files.exists(PATH)) {
			return;
		}
		try {
			JsonObject root = JsonParser.parseString(Files.readString(PATH)).getAsJsonObject();
			ROUTES.clear();
			root.entrySet().forEach(entry -> {
				Route route = of(entry.getKey());
				entry.getValue().getAsJsonArray().forEach(element -> {
					var xyz = element.getAsJsonArray();
					if (xyz.size() == 3) {
						route.add(new Vec3(xyz.get(0).getAsDouble(), xyz.get(1).getAsDouble(),
								xyz.get(2).getAsDouble()));
					}
				});
			});
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not read {}; starting with no routes", PATH, e);
		}
	}

	public static void save() {
		JsonObject root = new JsonObject();
		ROUTES.forEach((name, route) -> {
			var array = new com.google.gson.JsonArray();
			route.points.forEach(point -> {
				var xyz = new com.google.gson.JsonArray();
				xyz.add(point.x);
				xyz.add(point.y);
				xyz.add(point.z);
				array.add(xyz);
			});
			root.add(name, array);
		});
		try {
			Files.writeString(PATH, GSON.toJson(root));
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", PATH, e);
		}
	}
}
