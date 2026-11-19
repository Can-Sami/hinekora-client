package dev.hinekora.feature.visual;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Tab;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Skytils-compatible waypoints: block positions grouped by category and tied to
 * a SkyBlock island, drawn as a box with a floating label. Import and export
 * speak Skytils' own share string, so a set someone made or posted for Skytils
 * pastes straight in with /hwp import. One category — the <i>set</i> picked in
 * the menu — shows at a time, chained into a nearest-first route from where you
 * stand, and a waypoint whose block has been mined away hides until the set is
 * reset or the world changes. Draws only; sends nothing.
 */
public class Waypoints extends Feature {
	public record Waypoint(String name, int x, int y, int z, boolean enabled, int color) {
		public BlockPos pos() {
			return new BlockPos(x, y, z);
		}
	}

	/** {@code island} is Skytils' locraw mode ("rift", "hub"); empty means everywhere. */
	public record Group(String name, String island, List<Waypoint> waypoints) {
	}

	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path PATH =
			FabricLoader.getInstance().getConfigDir().resolve("hinekora-waypoints.json");
	/** Skytils' default: java.awt.Color.RED. */
	private static final int DEFAULT_COLOR = 0xFFFF0000;
	private static final float STROKE_WIDTH = 2.0f;
	private static final int FILL_ALPHA = 0x40000000;
	private static final double LABEL_LIFT = 1.2;
	/** The route and the waypoint it leads to next; aqua, so it reads against Skytils' red boxes. */
	private static final int ROUTE_COLOR = 0xFF3FE0FF;
	private static final float ROUTE_WIDTH = 3.0f;
	private static final float NEXT_STROKE_WIDTH = 4.0f;
	/**
	 * Ticks a waypoint's block must stay air before it counts as mined. The client
	 * predicts a break the server may refuse — SkyBlock's mining speed is not
	 * vanilla's — and the refusal arrives within a ping, well inside a second.
	 */
	private static final int MINED_TICKS = 20;
	/** Skytils island mode → what Hypixel prints after "Area:" in the tab list. */
	private static final Map<String, String> AREA_BY_MODE = Map.ofEntries(
			Map.entry("dynamic", "Private Island"),
			Map.entry("garden", "Garden"),
			Map.entry("hub", "Hub"),
			Map.entry("farming_1", "The Farming Islands"),
			Map.entry("foraging_1", "The Park"),
			Map.entry("combat_1", "Spider's Den"),
			Map.entry("combat_3", "The End"),
			Map.entry("crimson_isle", "Crimson Isle"),
			Map.entry("mining_1", "Gold Mine"),
			Map.entry("mining_2", "Deep Caverns"),
			Map.entry("mining_3", "Dwarven Mines"),
			Map.entry("crystal_hollows", "Crystal Hollows"),
			Map.entry("mineshaft", "Glacite Mineshafts"),
			Map.entry("fishing_1", "Backwater Bayou"),
			Map.entry("dungeon_hub", "Dungeon Hub"),
			Map.entry("winter", "Jerry's Workshop"),
			Map.entry("dark_auction", "Dark Auction"),
			Map.entry("kuudra", "Kuudra's Hollow"),
			Map.entry("rift", "The Rift"));

	private final Setting.Pick set = pickSetting("Set",
			"Which imported set is shown and routed; click a name to pick it, edit to rename it",
			this::items, this::rename);
	private final Setting.Bool route = boolSetting("Route",
			"Chain from you to the nearest waypoint, then the nearest after that, and so on", true);
	private final Setting.Bool clearMined = boolSetting("Clear mined",
			"Hide a waypoint once its block is gone, until Reset cleared or a new world", true);
	private final Setting.Bool labels = boolSetting("Labels",
			"Show the name and distance above each waypoint", true);
	private final Setting.Bool everywhere = boolSetting("Ignore island",
			"Draw the set no matter which island you are on", false);
	private final Setting.Action reset = actionSetting("Reset cleared",
			"Show every hidden waypoint again, as after a new world", this::resetCleared);

	/** Replaced wholesale on every change, never edited in place; read per frame. */
	private List<Group> groups = List.of();
	/** The tab list's "Area: ..." or "Dungeon: ..." line, refreshed each tick. */
	private String area = "";
	/** Waypoints whose block was mined away this visit; hidden until reset. Replaced, never edited. */
	private Set<BlockPos> cleared = Set.of();
	/** How many ticks in a row each still-shown waypoint's block has been air. */
	private Map<BlockPos, Integer> airTicks = Map.of();
	/** The visible waypoints of the set in visiting order, nearest first; rebuilt each tick. */
	private List<Waypoint> chain = List.of();
	/** Hypixel swaps worlds over one connection; a new world means the blocks are back. */
	private Object lastLevel;

	public Waypoints() {
		super("Waypoints", Category.VISUAL, "Skytils-style waypoints; paste a share string with /hwp import",
				GLFW.GLFW_KEY_UNKNOWN);
		load();
		// see EntityEsp: gizmos may only be emitted inside the level renderer's collector
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw(Minecraft.getInstance()));
	}

	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.level != lastLevel) {
			lastLevel = mc.level;
			resetCleared();
		}
		area = Tab.lines(mc).stream()
				.filter(line -> line.startsWith("Area: ") || line.startsWith("Dungeon: "))
				.findFirst().orElse("");
		Group active = active();
		if (active == null || !onIsland(active.island())) {
			chain = List.of();
			return;
		}
		if (clearMined.get()) {
			trackMined(mc, active);
		}
		List<Waypoint> visible = active.waypoints().stream()
				.filter(w -> w.enabled() && !cleared.contains(w.pos())).toList();
		Vec3 me = mc.player.position();
		chain = route.get() ? RouteOrder.nearestFirst(visible, me.x, me.y, me.z) : List.of();
	}

	/** Counts each shown waypoint's air ticks and hides the ones that have been air long enough. */
	private void trackMined(Minecraft mc, Group active) {
		Map<BlockPos, Integer> counting = new HashMap<>();
		Set<BlockPos> hidden = new HashSet<>(cleared);
		for (Waypoint point : active.waypoints()) {
			BlockPos pos = point.pos();
			// an unloaded chunk reads as air too, and that says nothing about the block
			if (hidden.contains(pos) || !mc.level.isInWorldBounds(pos) || !mc.level.isLoaded(pos)
					|| !mc.level.getBlockState(pos).isAir()) {
				continue;
			}
			int ticks = airTicks.getOrDefault(pos, 0) + 1;
			if (ticks >= MINED_TICKS) {
				hidden.add(pos);
			} else {
				counting.put(pos, ticks);
			}
		}
		airTicks = Map.copyOf(counting);
		cleared = Set.copyOf(hidden);
	}

	private void resetCleared() {
		cleared = Set.of();
		airTicks = Map.of();
	}

	@Override
	public String status() {
		if (chain.isEmpty()) {
			return "";
		}
		return String.format(Locale.ROOT, "next %s · %d left", chain.getFirst().name(), chain.size());
	}

	public List<Group> groups() {
		return groups;
	}

	/** The picked set; a pick naming nothing that exists falls back to the first set and says so. */
	public Group active() {
		for (Group group : groups) {
			if (group.name().equals(set.get())) {
				return group;
			}
		}
		if (groups.isEmpty()) {
			return null;
		}
		set.set(groups.getFirst().name());
		return groups.getFirst();
	}

	/** The menu's rows: every set, with where it lives and how many of its waypoints still show. */
	private List<Setting.Pick.Item> items() {
		List<Setting.Pick.Item> out = new ArrayList<>();
		for (Group group : groups) {
			int total = group.waypoints().size();
			long hidden = group.waypoints().stream().filter(w -> cleared.contains(w.pos())).count();
			String count = hidden == 0 ? String.valueOf(total) : (total - hidden) + "/" + total;
			String where = group.island().isEmpty() ? "anywhere" : group.island();
			out.add(new Setting.Pick.Item(group.name(), where + " · " + count, "Show and route " + group.name()));
		}
		return out;
	}

	private boolean rename(String from, String to) {
		if (groups.stream().anyMatch(g -> !g.name().equals(from) && g.name().equalsIgnoreCase(to))) {
			return false; // two sets with one name would be one set in the menu
		}
		groups = groups.stream()
				.map(g -> g.name().equals(from) ? new Group(to, g.island(), g.waypoints()) : g)
				.toList();
		save();
		return true;
	}

	/** Merges a Skytils share string in; a category with the same name is replaced. Returns waypoints added. */
	public int importString(String text) throws IOException {
		List<Group> imported = parse(SkytilsFormat.decode(text));
		Set<String> names = imported.stream().map(Group::name).collect(Collectors.toSet());
		groups = Stream.concat(groups.stream().filter(g -> !names.contains(g.name())), imported.stream()).toList();
		if (!imported.isEmpty()) {
			set.set(imported.getLast().name()); // what was just pasted is what you want to see
		}
		resetCleared();
		save();
		return imported.stream().mapToInt(g -> g.waypoints().size()).sum();
	}

	public String exportString() throws IOException {
		return SkytilsFormat.encode(toJson());
	}

	public boolean remove(String name) {
		List<Group> kept = groups.stream().filter(g -> !g.name().equalsIgnoreCase(name)).toList();
		boolean removed = kept.size() != groups.size();
		groups = kept;
		save();
		return removed;
	}

	public void clear() {
		groups = List.of();
		save();
	}

	private void draw(Minecraft mc) {
		if (!enabled() || mc.level == null || mc.player == null) {
			return;
		}
		Group active = active();
		if (active == null || !onIsland(active.island())) {
			return;
		}
		List<Waypoint> order = chain; // one read: tick may replace it under us
		Map<BlockPos, Integer> step = new HashMap<>();
		for (int i = 0; i < order.size(); i++) {
			step.put(order.get(i).pos(), i + 1);
		}
		Vec3 eye = mc.player.getEyePosition();
		for (Waypoint point : active.waypoints()) {
			BlockPos pos = point.pos();
			if (!point.enabled() || cleared.contains(pos)) {
				continue;
			}
			Integer number = step.get(pos);
			boolean next = number != null && number == 1;
			int color = next ? ROUTE_COLOR : point.color() | 0xFF000000;
			Gizmos.cuboid(pos, GizmoStyle.strokeAndFill(color, next ? NEXT_STROKE_WIDTH : STROKE_WIDTH,
					(color & 0x00FFFFFF) | FILL_ALPHA)).setAlwaysOnTop();
			if (labels.get()) {
				Vec3 center = Vec3.atCenterOf(pos);
				String label = String.format(Locale.ROOT, "%s (%.0fm)", point.name(), eye.distanceTo(center));
				if (number != null) {
					label = (next ? "▸ " : number + ". ") + label;
				}
				Gizmos.billboardText(label, center.add(0, LABEL_LIFT, 0),
						next ? TextGizmo.Style.forColorAndCentered(ROUTE_COLOR) : TextGizmo.Style.whiteAndCentered())
						.setAlwaysOnTop();
			}
		}
		drawChain(mc.player.position(), order);
	}

	/** You to the next waypoint, then hop to hop down the route, fading the further along it goes. */
	private static void drawChain(Vec3 from, List<Waypoint> order) {
		for (int i = 0; i < order.size(); i++) {
			Vec3 to = Vec3.atCenterOf(order.get(i).pos());
			int alpha = i == 0 ? 0xFF : Math.max(0x30, 0xC0 - i * 0x10);
			Gizmos.line(from, to, alpha << 24 | ROUTE_COLOR & 0x00FFFFFF, i == 0 ? ROUTE_WIDTH : ROUTE_WIDTH * 0.6f)
					.setAlwaysOnTop();
			from = to;
		}
	}

	/** Off SkyBlock (no area line) everything shows: nothing is at those coordinates anyway. */
	private boolean onIsland(String mode) {
		if (mode.isEmpty() || area.isEmpty() || everywhere.get()) {
			return true;
		}
		if (mode.equals("dungeon")) {
			return area.startsWith("Dungeon:");
		}
		String here = area.substring(area.indexOf(':') + 1);
		return normalize(here).equals(normalize(AREA_BY_MODE.getOrDefault(mode, mode)));
	}

	/** Skytils says "The Garden", the tab says "Garden"; the article carries no information. */
	private static String normalize(String name) {
		return name.strip().toLowerCase(Locale.ROOT).replaceFirst("^the ", "");
	}

	// ---- Skytils JSON shape, kept as the on-disk format so export is a straight dump ----

	private static List<Group> parse(JsonObject root) {
		if (!root.has("categories")) {
			throw new IllegalArgumentException("no categories in this string");
		}
		List<Group> out = new ArrayList<>();
		for (JsonElement element : root.getAsJsonArray("categories")) {
			JsonObject category = element.getAsJsonObject();
			List<Waypoint> points = new ArrayList<>();
			for (JsonElement w : category.getAsJsonArray("waypoints")) {
				JsonObject p = w.getAsJsonObject();
				points.add(new Waypoint(text(p, "name", "?"),
						p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt(),
						!p.has("enabled") || p.get("enabled").getAsBoolean(),
						p.has("color") && !p.get("color").isJsonNull() ? p.get("color").getAsInt() : DEFAULT_COLOR));
			}
			out.add(new Group(text(category, "name", "Imported"), text(category, "island", ""), List.copyOf(points)));
		}
		return List.copyOf(out);
	}

	/** Skytils serializes a null name as JSON null, not as a missing key. */
	private static String text(JsonObject object, String key, String fallback) {
		JsonElement value = object.get(key);
		return value == null || value.isJsonNull() ? fallback : value.getAsString();
	}

	private JsonObject toJson() {
		JsonArray categories = new JsonArray();
		for (Group group : groups) {
			JsonArray points = new JsonArray();
			for (Waypoint w : group.waypoints()) {
				JsonObject p = new JsonObject();
				p.addProperty("name", w.name());
				p.addProperty("x", w.x());
				p.addProperty("y", w.y());
				p.addProperty("z", w.z());
				p.addProperty("enabled", w.enabled());
				p.addProperty("color", w.color());
				points.add(p);
			}
			JsonObject category = new JsonObject();
			category.addProperty("name", group.name());
			category.add("waypoints", points);
			category.addProperty("island", group.island());
			categories.add(category);
		}
		JsonObject root = new JsonObject();
		root.add("categories", categories);
		return root;
	}

	private void load() {
		if (!Files.exists(PATH)) {
			return;
		}
		try {
			groups = parse(JsonParser.parseString(Files.readString(PATH)).getAsJsonObject());
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not read {}; starting with no waypoints", PATH, e);
		}
	}

	private void save() {
		try {
			Files.writeString(PATH, GSON.toJson(toJson()));
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", PATH, e);
		}
	}
}
