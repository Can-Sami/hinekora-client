package dev.hinekora.feature.mining;

import dev.hinekora.util.Targets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.Set;

/**
 * Target picking for {@link AutoMiner}, ported from V5's mining loop. Three
 * choices separate it from a plain nearest-block scan, and all three are
 * anti-detection: the next block is the one that costs the least camera
 * movement rather than the closest one (picking by distance produces the wide
 * camera whips that read as a bot), the aim point is a visible point on the
 * block's face rather than its center, and reach is measured against the
 * block's box the way the server measures it.
 */
public final class MinerTargeting {
	/** Eye drift sampled by {@link #stability}, in blocks: about one walking wobble. */
	private static final double JITTER = 0.18;

	private MinerTargeting() {
	}

	/**
	 * The cheapest block of {@code type} within {@code radius} of the eye, or
	 * null if there is none. Cost is {@link Targets#cost}, which weights camera
	 * swing far above distance, so consecutive targets need only small turns.
	 * Anything in {@code excluded} or {@link #unbreakable} is skipped.
	 *
	 * <p>Every survivor is scored rather than the first handful: the scan walks
	 * the box from its lowest corner, so capping it would always keep the
	 * candidates on one side of the player and pick from those regardless of
	 * where they are looking. The two rejections ahead of the state lookup are
	 * what keep this cheap.
	 */
	public static BlockPos best(Minecraft mc, Block type, double radius, Set<BlockPos> excluded) {
		LocalPlayer player = mc.player;
		Vec3 eye = player.getEyePosition();
		Vec3 look = player.getLookAngle();
		int r = (int) Math.ceil(radius);
		double radiusSq = radius * radius;
		BlockPos base = BlockPos.containing(eye);

		BlockPos best = null;
		double bestCost = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(base.offset(-r, -r, -r), base.offset(r, r, r))) {
			Vec3 center = Vec3.atCenterOf(pos);
			// cheapest rejections first; the state lookup is the expensive one
			if (center.distanceToSqr(eye) > radiusSq
					|| excluded.contains(pos)
					|| !mc.level.getBlockState(pos).is(type)
					|| unbreakable(mc, pos)) {
				continue;
			}
			double cost = Targets.cost(eye, look, center, 0);
			if (cost < bestCost) {
				bestCost = cost;
				best = pos.immutable();
			}
		}
		return best;
	}

	/**
	 * Whether nothing a player does can ever break what stands at {@code pos}.
	 * A negative destroy speed is the game's own definition of that: vanilla's
	 * getDestroyProgress returns 0 for it, so dig progress never accumulates no
	 * matter how long the attack key is held. Testing the state rather than the
	 * block identity covers barriers and command blocks alongside bedrock, and
	 * catches a block the server made unbreakable in only some of its states.
	 * <p>
	 * Skyblock-style servers regenerate a mined ore as bedrock and collapse its
	 * neighbours with it, so any block — including the one currently being dug —
	 * can turn unbreakable between two ticks.
	 */
	public static boolean unbreakable(Minecraft mc, BlockPos pos) {
		return mc.level.getBlockState(pos).getDestroySpeed(mc.level, pos) < 0;
	}

	/**
	 * The same test for a block type with no position yet, for filter entries.
	 * The level and position arguments go unused by the default implementation,
	 * which reads the state's own destroy speed.
	 */
	public static boolean unbreakable(Minecraft mc, Block type) {
		return type.defaultBlockState().getDestroySpeed(mc.level, BlockPos.ZERO) < 0;
	}

	/**
	 * Where to aim to hit {@code pos}: a point on it the player can actually
	 * see, or the block center when none is visible. Callers are mid-rotation
	 * and always need somewhere to point; a fully occluded block is handled by
	 * sidestepping toward line of sight, not by having no aim at all.
	 */
	public static Vec3 aimPoint(Minecraft mc, BlockPos pos) {
		Vec3 visible = Targets.visiblePoint(mc, pos);
		return visible != null ? visible : Vec3.atCenterOf(pos);
	}

	/**
	 * Whether the server would let the player break {@code pos} from where they
	 * stand. Measures to the nearest point of the block's box rather than its
	 * center, which over-estimates by up to half a cube diagonal and hides
	 * blocks that are perfectly legal to mine.
	 */
	public static boolean inReach(LocalPlayer player, BlockPos pos) {
		return Targets.inReach(player, pos);
	}

	/**
	 * The fraction (0..1) of jittered eye positions that still see {@code pos}.
	 * A block visible only through a sliver passes one visibility check and then
	 * loses line of sight the moment the player drifts a few centimetres, and
	 * the miner answers that with a robotic re-aim; a low score marks the target
	 * as one to skip before it costs a rotation. Raycast-heavy, so score a
	 * chosen target once rather than every candidate every tick.
	 */
	public static double stability(Minecraft mc, BlockPos pos) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 point = aimPoint(mc, pos);
		int visible = 0;
		for (int corner = 0; corner < 4; corner++) {
			double x = (corner & 1) == 0 ? JITTER : -JITTER;
			double z = (corner & 2) == 0 ? JITTER : -JITTER;
			if (Targets.canSee(mc, eye.add(x, 0, z), point, pos)) {
				visible++;
			}
		}
		return visible / 4.0;
	}
}
