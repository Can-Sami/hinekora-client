package dev.hinekora.feature.mining;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * How long the server takes to break each block type, learned by watching: from
 * the first tick the miner digs a position to the server's update that takes the
 * block away. Skyblock breaks a block on its own clock — block strength over the
 * player's mining speed, neither visible to the client — and the client's own
 * estimate is wrong in both directions: instant for an ore that renders as
 * prismarine, a minute for one that renders as wool. Lag only ever makes a
 * sample longer, so the shortest of the recent samples is the clock itself, and
 * keeping only recent ones lets a new drill or a lost haste show up within a
 * few blocks.
 * <p>
 * Main thread only, like {@link BlockSkips}, which feeds it the server's updates.
 */
final class BreakTimes {
	/** Samples kept per block type; a gear change is forgotten after this many blocks. */
	private static final int SAMPLES = 8;
	/** A dig older than this never got its update: the block was left, or the server refused it. */
	private static final long STALE_TICKS = 600;
	private static final int PRUNE_AT = 64;

	private record Start(Block block, long tick) {
	}

	private static final Map<BlockPos, Start> digs = new HashMap<>();
	private static final Map<Block, Deque<Integer>> samples = new HashMap<>();
	private static long now;

	private BreakTimes() {
	}

	static void tick() {
		now++;
	}

	/**
	 * The miner is digging {@code pos}. Only the first call for a position starts
	 * its clock: the client may show the block gone and back several times before
	 * the server's word arrives, and the miner re-picks it each time.
	 */
	static void digging(BlockPos pos, Block block) {
		if (digs.size() > PRUNE_AT) {
			digs.values().removeIf(start -> now - start.tick() > STALE_TICKS);
		}
		digs.putIfAbsent(pos.immutable(), new Start(block, now));
	}

	/** Ticks since the miner first dug {@code pos}, or 0 if it has not. */
	static int elapsed(BlockPos pos) {
		Start start = digs.get(pos);
		return start == null ? 0 : (int) (now - start.tick());
	}

	/** The server changed {@code pos}; if it was being dug and is no longer that block, that was one break. */
	static void serverChanged(BlockPos pos, BlockState state) {
		Start start = digs.get(pos);
		if (start == null || state.getBlock() == start.block()) {
			return;
		}
		digs.remove(pos);
		int ticks = (int) (now - start.tick());
		if (ticks > STALE_TICKS) {
			return;
		}
		Deque<Integer> recent = samples.computeIfAbsent(start.block(), b -> new ArrayDeque<>(SAMPLES));
		if (recent.size() == SAMPLES) {
			recent.removeFirst();
		}
		recent.addLast(ticks);
	}

	/** Shortest recent break of this block type, in ticks; 0 while none has been seen. */
	static int estimate(Block block) {
		Deque<Integer> recent = samples.get(block);
		return recent == null ? 0 : recent.stream().mapToInt(Integer::intValue).min().orElse(0);
	}

	/** Forget the digs in flight; the learned times are kept, gear does not change with a toggle. */
	static void clear() {
		digs.clear();
	}
}
