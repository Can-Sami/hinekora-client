package dev.hinekora.feature.visual;

import dev.hinekora.feature.visual.Waypoints.Waypoint;

import java.util.ArrayList;
import java.util.List;

/**
 * The order to visit a set of waypoints: the one nearest to where you stand,
 * then the one nearest to that, and so on until none are left. Pure, so it
 * can be checked without a game running.
 */
final class RouteOrder {
	private RouteOrder() {
	}

	// ponytail: greedy nearest-neighbour, O(n²) per call; a 2-opt pass if tour length ever matters
	static List<Waypoint> nearestFirst(List<Waypoint> points, double x, double y, double z) {
		List<Waypoint> left = new ArrayList<>(points);
		List<Waypoint> out = new ArrayList<>(points.size());
		double cx = x, cy = y, cz = z;
		while (!left.isEmpty()) {
			int best = 0;
			double bestSq = Double.MAX_VALUE;
			for (int i = 0; i < left.size(); i++) {
				Waypoint w = left.get(i);
				double dx = w.x() + 0.5 - cx, dy = w.y() + 0.5 - cy, dz = w.z() + 0.5 - cz;
				double sq = dx * dx + dy * dy + dz * dz;
				if (sq < bestSq) {
					bestSq = sq;
					best = i;
				}
			}
			Waypoint next = left.remove(best);
			out.add(next);
			cx = next.x() + 0.5;
			cy = next.y() + 0.5;
			cz = next.z() + 0.5;
		}
		return List.copyOf(out);
	}

	/** Self-check; needs nothing but this package on the classpath. */
	public static void main(String[] args) {
		Waypoint a = new Waypoint("a", 10, 0, 0, true, 0);
		Waypoint b = new Waypoint("b", 2, 0, 0, true, 0);
		Waypoint c = new Waypoint("c", 11, 0, 0, true, 0);
		// from the origin b is nearest; from b, a (8 away) beats c (9 away); c last
		List<Waypoint> order = nearestFirst(List.of(a, b, c), 0, 0.5, 0.5);
		if (!order.equals(List.of(b, a, c))) {
			throw new AssertionError(order);
		}
		if (!nearestFirst(List.of(), 0, 0, 0).isEmpty()) {
			throw new AssertionError("empty in, empty out");
		}
		System.out.println("ok");
	}
}
