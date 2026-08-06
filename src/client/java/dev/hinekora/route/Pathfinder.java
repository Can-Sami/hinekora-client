package dev.hinekora.route;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * A* over the blocks the client already has, producing the point list
 * {@link RouteWalker} walks. Nothing clever: four-way steps, one block of climb,
 * a survivable drop, and a node budget so a hopeless search costs a known
 * amount of one tick rather than a freeze.
 *
 * <p>It exists because a recorded route cannot be the answer to everything. A
 * fixed circuit is the right tool for a lap you run a thousand times, but a
 * commission sends you somewhere new each time, and asking the player to record
 * a leg before the macro will attempt it defeats the point of the macro.
 *
 * <p>The output is deliberately sparse: corners only. The walker steers between
 * points and has its own recovery when it snags, so handing it every block on
 * the path would only make it stutter through a straight corridor.
 */
public final class Pathfinder {
	/** Nodes expanded before the search gives up. A few milliseconds at most. */
	private static final int MAX_NODES = 12_000;
	/** How far from the goal counts as arrived, when the goal itself is unstandable. */
	private static final int GOAL_SLACK = 2;
	/** Longest survivable drop the path is allowed to use. */
	private static final int MAX_DROP = 3;
	/** Blocks of headroom a standable position needs. */
	private static final int HEADROOM = 2;

	private Pathfinder() {
	}

	/**
	 * A sparse list of points from the player to {@code goal}, or null when no
	 * route was found inside the budget. The first point is the next corner, not
	 * the player's own position.
	 */
	public static List<Vec3> find(Minecraft mc, Vec3 goal) {
		BlockPos start = mc.player.blockPosition();
		BlockPos target = BlockPos.containing(goal);
		if (start.equals(target)) {
			return List.of();
		}

		Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
		Map<BlockPos, Integer> cost = new HashMap<>();
		Set<BlockPos> seen = new HashSet<>();
		PriorityQueue<BlockPos> open = new PriorityQueue<>(
				Comparator.comparingInt(pos -> cost.getOrDefault(pos, Integer.MAX_VALUE) + heuristic(pos, target)));
		cost.put(start, 0);
		open.add(start);

		BlockPos best = null;
		int bestHeuristic = Integer.MAX_VALUE;
		int expanded = 0;

		while (!open.isEmpty() && expanded++ < MAX_NODES) {
			BlockPos current = open.poll();
			if (!seen.add(current)) {
				continue;
			}
			int distance = heuristic(current, target);
			if (distance < bestHeuristic) {
				bestHeuristic = distance;
				best = current;
			}
			if (distance <= GOAL_SLACK) {
				return simplify(trace(cameFrom, current));
			}
			for (BlockPos next : neighbours(mc.level, current)) {
				if (seen.contains(next)) {
					continue;
				}
				int step = cost.get(current) + 1 + Math.abs(next.getY() - current.getY());
				if (step < cost.getOrDefault(next, Integer.MAX_VALUE)) {
					cost.put(next, step);
					cameFrom.put(next, current);
					open.add(next);
				}
			}
		}
		// Out of budget or boxed in. The closest node reached is still progress, and
		// walking it puts the player somewhere a fresh search can see further from.
		return best == null || best.equals(start) ? null : simplify(trace(cameFrom, best));
	}

	/** Standable positions one step from {@code from}. */
	private static List<BlockPos> neighbours(BlockGetter level, BlockPos from) {
		List<BlockPos> found = new ArrayList<>(8);
		for (Direction side : Direction.Plane.HORIZONTAL) {
			BlockPos level0 = from.relative(side);
			if (standable(level, level0)) {
				found.add(level0);
				continue;
			}
			// a single step up, but only with room above the block being climbed
			BlockPos up = level0.above();
			if (standable(level, up) && open(level, from.above(HEADROOM))) {
				found.add(up);
				continue;
			}
			// A drop is stepping off an edge, so the column being stepped into has to be
			// clear first. Without this the search happily routes through a wall that
			// happens to have a hole under it: standable() only inspects the landing.
			if (!open(level, level0) || !open(level, level0.above())) {
				continue;
			}
			for (int drop = 1; drop <= MAX_DROP; drop++) {
				BlockPos down = level0.below(drop);
				if (standable(level, down)) {
					found.add(down);
					break;
				}
			}
		}
		return found;
	}

	/** Somewhere a player can stand: solid floor, and room for them above it. */
	private static boolean standable(BlockGetter level, BlockPos pos) {
		if (!level.getBlockState(pos.below()).blocksMotion()) {
			return false;
		}
		for (int y = 0; y < HEADROOM; y++) {
			if (!open(level, pos.above(y))) {
				return false;
			}
		}
		return true;
	}

	private static boolean open(BlockGetter level, BlockPos pos) {
		return !level.getBlockState(pos).blocksMotion();
	}

	/** Manhattan distance, which never over-estimates a four-way grid. */
	private static int heuristic(BlockPos from, BlockPos to) {
		return Math.abs(from.getX() - to.getX())
				+ Math.abs(from.getY() - to.getY())
				+ Math.abs(from.getZ() - to.getZ());
	}

	private static List<BlockPos> trace(Map<BlockPos, BlockPos> cameFrom, BlockPos end) {
		List<BlockPos> path = new ArrayList<>();
		for (BlockPos at = end; at != null; at = cameFrom.get(at)) {
			path.add(at);
		}
		java.util.Collections.reverse(path);
		return path;
	}

	/**
	 * Corners only. The walker steers toward a point and recovers on its own, so
	 * every block of a straight corridor would just make it re-aim each tick.
	 */
	private static List<Vec3> simplify(List<BlockPos> path) {
		List<Vec3> points = new ArrayList<>();
		for (int i = 1; i < path.size(); i++) {
			BlockPos previous = path.get(i - 1);
			BlockPos at = path.get(i);
			boolean last = i == path.size() - 1;
			boolean turn = i + 1 < path.size() && !inLine(previous, at, path.get(i + 1));
			if (last || turn) {
				points.add(Vec3.atBottomCenterOf(at));
			}
		}
		return points;
	}

	private static boolean inLine(BlockPos a, BlockPos b, BlockPos c) {
		return (b.getX() - a.getX()) == (c.getX() - b.getX())
				&& (b.getY() - a.getY()) == (c.getY() - b.getY())
				&& (b.getZ() - a.getZ()) == (c.getZ() - b.getZ());
	}
}
