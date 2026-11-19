package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.feature.mining.TunnelsGraph.Node;
import dev.hinekora.feature.mining.TunnelsGraph.Routes;
import dev.hinekora.util.Tab;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Where to mine next in the Glacite Tunnels, worked out from the commissions
 * in the tab list (or from the one kind picked under "Show") and drawn as a path through the tunnels to the spot. The
 * nearest spot of an unfinished commission is the target; reaching it marks
 * it visited and the next nearest spot of the same commission takes over, and
 * a commission that completes drops out of the picture at once, so the vein
 * you are standing in is never pointed at twice. With nothing left to mine and
 * something finished, the campfire is the target. The spots and the tunnels
 * between them are SkyHanni's graph, see {@link TunnelsGraph}. Draws only;
 * sends nothing.
 */
public class TunnelsGuide extends Feature {
	private static final String ISLAND = "Dwarven Mines";
	/** Farther than this from any node and you are in the mines proper, not the tunnels. */
	private static final double IN_TUNNELS = 40;
	/** The campfire is a camp, not a block: close enough is a wide circle. */
	private static final double CAMPFIRE_REACHED = 8;
	private static final int ROUTE_COLOR = 0xFF3FE0FF;
	private static final float ROUTE_WIDTH = 3.0f;
	private static final float BOX_WIDTH = 3.0f;
	private static final int FILL_ALPHA = 0x40000000;
	private static final double LABEL_LIFT = 1.4;
	/** Minecraft's § colours for the codes the graph uses; onyx's dark grey lifted so it shows against stone. */
	private static final Map<Character, Integer> COLORS = Map.ofEntries(
			Map.entry('2', 0xFF00AA00), Map.entry('3', 0xFF00AAAA), Map.entry('4', 0xFFAA0000),
			Map.entry('5', 0xFFAA00AA), Map.entry('6', 0xFFFFAA00), Map.entry('7', 0xFFAAAAAA),
			Map.entry('8', 0xFF8A8A8A), Map.entry('a', 0xFF55FF55), Map.entry('b', 0xFF55FFFF),
			Map.entry('c', 0xFFFF5555), Map.entry('d', 0xFFFF55FF), Map.entry('e', 0xFFFFFF55));

	/** The "Show" option that follows the commissions; every other option is one kind of spot. */
	static final String COMMISSIONS = "Commissions";

	private final TunnelsGraph graph = TunnelsGraph.load();
	/** Commission kind ("ONYX GEMSTONE", "TUNGSTEN") → the spots in the tunnels for it. */
	private final Map<String, List<Node>> spots = graph.nodes().stream()
			.filter(node -> node.isSpot() && !node.kind().startsWith("FAIRY SOUL") && !node.kind().equals("CAMPFIRE"))
			.collect(Collectors.groupingBy(Node::kind));
	private final Node campfire = graph.nodes().stream()
			.filter(node -> node.kind().equals("CAMPFIRE")).findFirst().orElseThrow();

	private final Setting.Choice show = choiceSetting("Show",
			"What to route to: whatever your commissions need, or one thing whatever they say", showOptions(spots));
	private final Setting.Num arrive = numSetting("Arrive distance",
			"How close to a spot counts as reached; the next spot is suggested from there", 2, 1, 8, 1, "blocks");
	private final Setting.Bool pathLine = boolSetting("Path",
			"Draw the way through the tunnels, not just the spot", true);
	private final Setting.Bool campfireWhenDone = boolSetting("Campfire when done",
			"Point at the campfire once a commission is finished and nothing is left to mine", true);

	private Node target;
	/** Spots reached this visit, by node id, with when; replaced, never edited. */
	private Map<Integer, Long> visited = Map.of();
	private Set<String> wanted = Set.of();
	/** Block centres from the player's side to the target; rebuilt on the tick, read per frame. */
	private List<Vec3> path = List.of();
	private double pathLength;
	private int pathFrom = -1;
	private int pathTo = -1;
	private Object lastLevel;

	public TunnelsGuide() {
		super("TunnelsGuide", Category.MINING,
				"Routes you to the Glacite Tunnels spot your commissions need next", GLFW.GLFW_KEY_UNKNOWN);
		// see EntityEsp: gizmos may only be emitted inside the level renderer's collector
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw(Minecraft.getInstance()));
	}

	@Override
	public boolean automates() {
		return false;
	}

	/** Draws nothing outside the tunnels, so being on costs nothing anywhere else. */
	@Override
	public boolean defaultEnabled() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.level != lastLevel) {
			lastLevel = mc.level;
			onToggle();
		}
		Vec3 me = mc.player.position();
		Node near = graph.nearest(me.x, me.y, me.z);
		if (!Tab.area(mc).equals(ISLAND) || near.distanceSqr(me.x, me.y, me.z) > IN_TUNNELS * IN_TUNNELS) {
			path = List.of();
			return;
		}
		// with one thing picked the commissions are not read at all, finished ones included
		List<Tab.Commission> commissions = show.is(COMMISSIONS) ? Tab.commissions(mc) : List.of();
		Set<String> nowWanted = wanted(show.get(),
				commissions.stream().filter(c -> !c.done()).map(Tab.Commission::name).toList(), spots.keySet());
		if (!nowWanted.equals(wanted)) {
			// what is wanted changed: what was visited for the old kinds no longer matters
			wanted = Set.copyOf(nowWanted);
			visited = visited.entrySet().stream()
					.filter(e -> wanted.contains(graph.node(e.getKey()).kind()))
					.collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
		}
		markReached(me);
		boolean anyDone = commissions.stream().anyMatch(Tab.Commission::done);
		if (!stillWanted(anyDone) || (target != campfire && visited.containsKey(target.id()))) {
			target = pick(near, anyDone);
		}
		if (target == null || (target == campfire && target.distanceSqr(me.x, me.y, me.z) < CAMPFIRE_REACHED * CAMPFIRE_REACHED)) {
			path = List.of();
			return;
		}
		if (near.id() != pathFrom || target.id() != pathTo) {
			route(near, me);
		}
	}

	@Override
	protected void onToggle() {
		target = null;
		visited = Map.of();
		wanted = Set.of();
		path = List.of();
		pathFrom = -1;
		pathTo = -1;
	}

	@Override
	public String status() {
		if (target == null || path.isEmpty()) {
			return "";
		}
		return String.format(Locale.ROOT, "%s %dm", target.cleanName(), Math.round(pathLength));
	}

	/** What the guide is pointing at: the spot, the next point on the drawn path, and the walk left. */
	public record Pointer(String kind, String name, Vec3 spot, Vec3 next, double pathLength) {
	}

	/** The pointer as drawn right now, or null when nothing is drawn. Read by the recorder. */
	public Pointer pointer() {
		Node goal = target;
		List<Vec3> points = path; // one read each: the tick replaces them, never edits them
		if (!enabled() || goal == null || points.isEmpty()) {
			return null;
		}
		return new Pointer(goal.kind(), goal.cleanName(), centre(goal), points.getFirst(), pathLength);
	}

	/** "Onyx Gemstone Collector" → "ONYX GEMSTONE", the graph's own naming for the spot. */
	static String kindOf(String commission) {
		return commission.toUpperCase(Locale.ROOT).replaceFirst(" (COLLECTOR|MINER)$", "").trim();
	}

	/**
	 * The kinds of spot to route to. "Commissions" follows the unfinished
	 * commissions that have spots in the tunnels; any other option is that one
	 * kind, whatever the commissions say.
	 */
	static Set<String> wanted(String show, List<String> unfinishedCommissions, Set<String> kinds) {
		if (!show.equals(COMMISSIONS)) {
			String kind = show.toUpperCase(Locale.ROOT);
			return kinds.contains(kind) ? Set.of(kind) : Set.of();
		}
		return unfinishedCommissions.stream().map(TunnelsGuide::kindOf).filter(kinds::contains)
				.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	/** "Commissions" first, then every kind of spot, the ones with most spots first. */
	private static List<Setting.Choice.Option> showOptions(Map<String, List<Node>> spots) {
		List<Setting.Choice.Option> options = new ArrayList<>();
		options.add(new Setting.Choice.Option(COMMISSIONS, "The spots your unfinished commissions need"));
		spots.values().stream()
				.sorted(Comparator.comparingInt((List<Node> of) -> -of.size()).thenComparing(of -> of.getFirst().kind()))
				.forEach(of -> options.add(new Setting.Choice.Option(of.getFirst().cleanName(),
						"Only " + of.getFirst().cleanName() + " spots (" + of.size() + "), commissions ignored")));
		return options;
	}

	/** Whether the current target is still something a commission needs. */
	private boolean stillWanted(boolean anyDone) {
		if (target == null) {
			return false;
		}
		if (target == campfire) {
			return wanted.isEmpty() && anyDone && campfireWhenDone.get();
		}
		return wanted.contains(target.kind());
	}

	/** Any wanted spot you are standing at counts as reached, whether or not it was the one suggested. */
	private void markReached(Vec3 me) {
		double reach = arrive.get() * arrive.get();
		Map<Integer, Long> reached = null;
		for (String kind : wanted) {
			for (Node spot : spots.get(kind)) {
				if (!visited.containsKey(spot.id()) && spot.distanceSqr(me.x, me.y, me.z) <= reach) {
					if (reached == null) {
						reached = new HashMap<>(visited);
					}
					reached.put(spot.id(), System.currentTimeMillis());
				}
			}
		}
		if (reached != null) {
			visited = Map.copyOf(reached);
		}
	}

	/**
	 * The nearest unvisited spot by walking distance. Once a commission is being
	 * worked, its own spots come first while it has any left, so "next" means
	 * the next vein of the same thing. Every spot visited: the one visited
	 * longest ago comes back, since veins grow back. Nothing to mine: the
	 * campfire, if something is finished and the setting says so.
	 */
	private Node pick(Node near, boolean anyDone) {
		if (wanted.isEmpty()) {
			return anyDone && campfireWhenDone.get() ? campfire : null;
		}
		Routes routes = graph.routes(near);
		String stay = target != null && target != campfire && wanted.contains(target.kind()) ? target.kind() : null;
		List<Node> candidates = new ArrayList<>();
		for (String kind : wanted) {
			spots.get(kind).stream().filter(spot -> !visited.containsKey(spot.id())).forEach(candidates::add);
		}
		if (stay != null && candidates.stream().anyMatch(spot -> spot.kind().equals(stay))) {
			candidates.removeIf(spot -> !spot.kind().equals(stay));
		}
		if (!candidates.isEmpty()) {
			return candidates.stream().min(Comparator.comparingDouble(routes::distanceTo)).orElseThrow();
		}
		Node oldest = spots.get(stay != null ? stay : wanted.iterator().next()).stream()
				.filter(spot -> target == null || spot.id() != target.id())
				.min(Comparator.comparingLong(spot -> visited.getOrDefault(spot.id(), 0L)))
				.orElse(target);
		if (oldest != null) {
			Map<Integer, Long> again = new HashMap<>(visited);
			again.remove(oldest.id()); // a fresh target, or reaching it would re-pick every tick
			visited = Map.copyOf(again);
		}
		return oldest;
	}

	/**
	 * The way from the nearest node to the target as block centres, SkyHanni's
	 * way: when the second node is closer than walking via the first, the first
	 * is behind you and is dropped.
	 */
	private void route(Node near, Vec3 me) {
		pathFrom = near.id();
		pathTo = target.id();
		Routes routes = graph.routes(near);
		List<Node> nodes = routes.pathTo(target);
		if (nodes.isEmpty()) {
			nodes = List.of(target); // unreachable in the graph; still show where it is
		}
		double length = routes.distanceTo(target);
		if (Double.isInfinite(length)) {
			length = 0;
		}
		Node first = nodes.getFirst();
		double toFirst = Math.sqrt(first.distanceSqr(me.x, me.y, me.z));
		if (nodes.size() > 1) {
			Node second = nodes.get(1);
			double direct = Math.sqrt(second.distanceSqr(me.x, me.y, me.z));
			double firstHop = routes.distanceTo(second) - routes.distanceTo(first);
			if (direct < toFirst + firstHop) {
				nodes = nodes.subList(1, nodes.size());
				length += direct - firstHop;
			} else {
				length += toFirst;
			}
		} else {
			length += toFirst;
		}
		pathLength = length;
		path = nodes.stream().map(TunnelsGuide::centre).toList();
	}

	private static Vec3 centre(Node node) {
		return new Vec3(node.x() + 0.5, node.y() + 0.5, node.z() + 0.5);
	}

	private void draw(Minecraft mc) {
		if (!enabled() || mc.level == null || mc.player == null) {
			return;
		}
		Node goal = target;
		List<Vec3> points = path; // one read each: tick may replace them under us
		if (goal == null || points.isEmpty()) {
			return;
		}
		int color = COLORS.getOrDefault(goal.colorCode(), 0xFFFFFFFF);
		if (pathLine.get()) {
			Vec3 from = mc.player.getPosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(false));
			for (int i = 0; i < points.size(); i++) {
				int alpha = i == 0 ? 0xFF : Math.max(0x60, 0xE0 - i * 0x08);
				Gizmos.line(from, points.get(i), alpha << 24 | ROUTE_COLOR & 0x00FFFFFF, ROUTE_WIDTH).setAlwaysOnTop();
				from = points.get(i);
			}
		}
		BlockPos block = BlockPos.containing(goal.x(), goal.y(), goal.z());
		Gizmos.cuboid(block, GizmoStyle.strokeAndFill(color, BOX_WIDTH, (color & 0x00FFFFFF) | FILL_ALPHA)).setAlwaysOnTop();
		String label = String.format(Locale.ROOT, "%s (%dm)", goal.cleanName(), Math.round(pathLength));
		Gizmos.billboardText(label, centre(goal).add(0, LABEL_LIFT, 0), TextGizmo.Style.forColorAndCentered(color))
				.setAlwaysOnTop();
	}
}
