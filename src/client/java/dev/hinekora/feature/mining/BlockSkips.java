package dev.hinekora.feature.mining;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The positions {@link AutoMiner} must not target right now, each mapped to the
 * time it stops being skipped. Two sources feed it: the miner itself, giving up
 * on a block it cannot get onto, and the server's own block updates, which is
 * the half the client's world state cannot answer in time.
 * <p>
 * A client-state test — is what stands here breakable? — only sees a block the
 * server turned to bedrock once the update has been applied to the client world,
 * and vanilla defers exactly that write for any position with a pending break
 * prediction: {@code ClientLevel.setServerVerifiedBlockState} stashes the state
 * in the prediction handler and applies it only when the matching ack arrives,
 * a round trip later. The position we are digging is always such a position, so
 * the case that matters most is precisely the case the world lies about. Reading
 * the packet gives us the server's answer at the moment it lands.
 * <p>
 * Skyblock regenerates a mined ore as bedrock, so a skip must expire: the ore
 * comes back, and a permanent skip would blacklist a vein the miner could have
 * kept farming. It is also dropped early — the server sending a breakable block
 * for a skipped position is that position becoming worth mining again.
 * <p>
 * Main thread only: written from the packet handlers after their isSameThread
 * guard and from the miner's tick, both of which are the client thread.
 */
public final class BlockSkips {
	/**
	 * How long a server-declared unbreakable position stays skipped. Long enough
	 * to cover an ore's regeneration window without holding a stale entry once it
	 * is over; the ore's own update drops the skip sooner anyway.
	 */
	private static final long UNBREAKABLE_MS = 30_000;
	/**
	 * How long a position we just finished breaking stays skipped. The bedrock
	 * placeholder lands a few ticks after the break is confirmed, and in that gap
	 * the position is air, prediction rollback can flash the ore back, and the
	 * miner would re-aim at a block the server has already taken.
	 */
	private static final long BROKEN_MS = 1_500;

	private static final Map<BlockPos, Long> until = new HashMap<>();
	/** The position the miner is holding attack on, or null. */
	private static BlockPos digging;
	/** Whether the miner is on; the packet handlers run regardless of that. */
	private static boolean armed;

	private BlockSkips() {
	}

	/** Follow the miner's enabled state, so nothing accumulates while it is off. */
	public static void arm(boolean on) {
		armed = on;
		until.clear();
		digging = null;
		BreakTimes.clear();
	}

	public static void digging(BlockPos pos) {
		digging = pos;
	}

	public static void skip(BlockPos pos, long ms) {
		until.put(pos.immutable(), System.currentTimeMillis() + ms);
	}

	public static boolean skipped(BlockPos pos) {
		Long expiry = until.get(pos);
		return expiry != null && expiry > System.currentTimeMillis();
	}

	/** Live skips, for the target scan's exclusion set; call {@link #expire} first. */
	public static Set<BlockPos> positions() {
		return until.keySet();
	}

	public static void expire() {
		long now = System.currentTimeMillis();
		until.values().removeIf(expiry -> expiry <= now);
	}

	/**
	 * A block change straight off the wire, ahead of the client world seeing it.
	 * The position is the packet's own cursor and may be reused, so it is only
	 * ever looked up or copied here, never stored as-is.
	 */
	// ponytail: every update in render distance is inspected; it is two map ops on a packet we already pay for
	public static void serverUpdate(BlockPos pos, BlockState state) {
		Minecraft mc = Minecraft.getInstance();
		if (!armed || mc.level == null) {
			return;
		}
		BreakTimes.serverChanged(pos, state);
		if (state.getDestroySpeed(mc.level, pos) < 0) {
			skip(pos, UNBREAKABLE_MS); // regenerating ore, or a block nobody may break
		} else if (state.isAir() && pos.equals(digging)) {
			skip(pos, BROKEN_MS); // our own break, confirmed
		} else {
			until.remove(pos); // something breakable stands here again
		}
	}
}
