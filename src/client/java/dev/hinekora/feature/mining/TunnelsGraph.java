package dev.hinekora.feature.mining;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * SkyHanni's walk graph of the Glacite Tunnels: every junction and every
 * mineable spot as a node, with the walking distance between neighbours as the
 * edge weight. Named nodes are the places worth going — "§8Onyx Gemstone",
 * "§7Tungsten", "§cCampfire" — and the colour code on a name is what tells a
 * spot from an area label. Shortest paths are plain Dijkstra over it.
 *
 * <p>The data is {@code constants/island_graphs/GLACITE_TUNNELS.json} from
 * hannibal002/SkyHanni-REPO, bundled unchanged, so an updated copy pastes
 * straight over. This class knows nothing about Minecraft, so its self-check
 * runs with nothing but Gson on the classpath.
 */
public final class TunnelsGraph {
	private static final String RESOURCE = "/assets/hinekora/glacite_tunnels.json";

	/** One node; {@code x,y,z} is the block you stand on, the way SkyHanni's editor records it. */
	public record Node(int id, double x, double y, double z, String name) {
		/** The name without its colour code, or empty for an unnamed junction. */
		public String cleanName() {
			return name.replaceAll("§.", "");
		}

		/** A coloured name marks a spot; plain names are area labels and NPCs. */
		public boolean isSpot() {
			return name.indexOf('§') >= 0;
		}

		/** The colour code character after the §, or 'f' when there is none. */
		public char colorCode() {
			int at = name.indexOf('§');
			return at >= 0 && at + 1 < name.length() ? name.charAt(at + 1) : 'f';
		}

		/** What a commission asks for, in the form {@link TunnelsGuide} matches on. */
		public String kind() {
			return cleanName().toUpperCase(Locale.ROOT);
		}

		public double distanceSqr(double px, double py, double pz) {
			double dx = x - px;
			double dy = y - py;
			double dz = z - pz;
			return dx * dx + dy * dy + dz * dz;
		}
	}

	/** Dijkstra's answer from one node: how far every other node is, and the way there. */
	public final class Routes {
		private final double[] distance;
		private final int[] previous;

		private Routes(double[] distance, int[] previous) {
			this.distance = distance;
			this.previous = previous;
		}

		/** Walking distance to {@code to}, or infinity when the graph has no way there. */
		public double distanceTo(Node to) {
			return distance[index.get(to.id())];
		}

		/** The nodes from the start to {@code to} inclusive, or empty when unreachable. */
		public List<Node> pathTo(Node to) {
			int at = index.get(to.id());
			if (Double.isInfinite(distance[at])) {
				return List.of();
			}
			List<Node> path = new ArrayList<>();
			for (; at >= 0; at = previous[at]) {
				path.add(nodes[at]);
			}
			return List.copyOf(path.reversed());
		}
	}

	private final Node[] nodes;
	private final List<Node> nodeList;
	private final Map<Integer, Integer> index = new HashMap<>();
	/** Per node: the indices of its neighbours, and the matching edge weights. */
	private final int[][] neighbours;
	private final double[][] weights;

	private TunnelsGraph(List<Node> list, Map<Integer, Map<Integer, Double>> edges) {
		nodes = list.toArray(Node[]::new);
		nodeList = List.of(nodes);
		for (int i = 0; i < nodes.length; i++) {
			index.put(nodes[i].id(), i);
		}
		neighbours = new int[nodes.length][];
		weights = new double[nodes.length][];
		for (int i = 0; i < nodes.length; i++) {
			Map<Integer, Double> out = edges.getOrDefault(nodes[i].id(), Map.of());
			List<Integer> known = out.keySet().stream().filter(index::containsKey).toList();
			neighbours[i] = known.stream().mapToInt(index::get).toArray();
			weights[i] = known.stream().mapToDouble(out::get).toArray();
		}
	}

	/** The bundled graph; a mod jar without it is a broken build, so that throws. */
	public static TunnelsGraph load() {
		try (InputStream in = TunnelsGraph.class.getResourceAsStream(RESOURCE)) {
			if (in == null) {
				throw new IllegalStateException(RESOURCE + " is missing from the jar");
			}
			return parse(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject());
		} catch (java.io.IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** SkyHanni's shape: node id → {Position "x:y:z", Name?, Tags?, Neighbours {id: weight}}. */
	static TunnelsGraph parse(JsonObject root) {
		List<Node> list = new ArrayList<>();
		Map<Integer, Map<Integer, Double>> edges = new HashMap<>();
		for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
			int id = Integer.parseInt(entry.getKey());
			JsonObject node = entry.getValue().getAsJsonObject();
			String[] xyz = node.get("Position").getAsString().split(":");
			String name = node.has("Name") ? node.get("Name").getAsString() : "";
			list.add(new Node(id, Double.parseDouble(xyz[0]), Double.parseDouble(xyz[1]), Double.parseDouble(xyz[2]), name));
			Map<Integer, Double> out = new HashMap<>();
			if (node.has("Neighbours")) {
				for (Map.Entry<String, JsonElement> edge : node.getAsJsonObject("Neighbours").entrySet()) {
					out.put(Integer.parseInt(edge.getKey()), edge.getValue().getAsDouble());
				}
			}
			edges.put(id, out);
		}
		return new TunnelsGraph(list, edges);
	}

	public List<Node> nodes() {
		return nodeList;
	}

	/** The node with this id; ids come from the graph itself, so an unknown one is a bug. */
	public Node node(int id) {
		return nodes[index.get(id)];
	}

	/** The node closest to a point as the crow flies; where a path from there starts. */
	public Node nearest(double x, double y, double z) {
		Node best = nodes[0];
		double bestDistance = Double.MAX_VALUE;
		for (Node node : nodes) {
			double distance = node.distanceSqr(x, y, z);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = node;
			}
		}
		return best;
	}

	/** Shortest walks from {@code from} to everywhere, in one pass over the graph. */
	public Routes routes(Node from) {
		double[] distance = new double[nodes.length];
		int[] previous = new int[nodes.length];
		Arrays.fill(distance, Double.POSITIVE_INFINITY);
		Arrays.fill(previous, -1);
		int start = index.get(from.id());
		distance[start] = 0;
		// (distance, node index); a stale entry is skipped when it pops with a worse distance
		PriorityQueue<double[]> queue = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
		queue.add(new double[] {0, start});
		while (!queue.isEmpty()) {
			double[] head = queue.poll();
			int at = (int) head[1];
			if (head[0] > distance[at]) {
				continue;
			}
			for (int i = 0; i < neighbours[at].length; i++) {
				int next = neighbours[at][i];
				double through = distance[at] + weights[at][i];
				if (through < distance[next]) {
					distance[next] = through;
					previous[next] = at;
					queue.add(new double[] {through, next});
				}
			}
		}
		return new Routes(distance, previous);
	}

	/**
	 * Self-check against the bundled data; needs this class, the resource and Gson.
	 * The campfire must route to an onyx spot along real edges whose weights add
	 * up to the distance Dijkstra reports.
	 */
	public static void main(String[] args) {
		TunnelsGraph graph = load();
		if (graph.nodes().size() < 800) {
			throw new AssertionError("graph looks truncated: " + graph.nodes().size() + " nodes");
		}
		Node campfire = graph.nodes().stream().filter(n -> n.kind().equals("CAMPFIRE")).findFirst().orElseThrow();
		if (graph.nearest(campfire.x(), campfire.y() + 1, campfire.z()) != campfire) {
			throw new AssertionError("nearest to the campfire is not the campfire");
		}
		Routes routes = graph.routes(campfire);
		List<Node> onyx = graph.nodes().stream().filter(n -> n.kind().equals("ONYX GEMSTONE")).toList();
		if (onyx.size() < 2) {
			throw new AssertionError("expected several onyx spots, got " + onyx.size());
		}
		Node target = onyx.stream().min((a, b) -> Double.compare(routes.distanceTo(a), routes.distanceTo(b))).orElseThrow();
		List<Node> path = routes.pathTo(target);
		if (path.size() < 2 || path.getFirst() != campfire || path.getLast() != target) {
			throw new AssertionError("bad path: " + path);
		}
		double sum = 0;
		for (int i = 1; i < path.size(); i++) {
			int a = graph.index.get(path.get(i - 1).id());
			int b = graph.index.get(path.get(i).id());
			int slot = -1;
			for (int j = 0; j < graph.neighbours[a].length; j++) {
				if (graph.neighbours[a][j] == b) {
					slot = j;
				}
			}
			if (slot < 0) {
				throw new AssertionError(path.get(i - 1) + " is not joined to " + path.get(i));
			}
			sum += graph.weights[a][slot];
		}
		if (Math.abs(sum - routes.distanceTo(target)) > 1e-6) {
			throw new AssertionError("path weights " + sum + " != distance " + routes.distanceTo(target));
		}
		System.out.println("ok: " + path.size() + " nodes, " + Math.round(sum) + "m campfire -> onyx");
	}
}
