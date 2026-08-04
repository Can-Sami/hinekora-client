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
	/** Enough candidates to pick well; scoring every block in a 12-block box is not free. */
	private static final int MAX_CANDIDATES = 64;
	/** Eye drift sampled by {@link #stability}, in blocks: about one walking wobble. */
	private static final double JITTER = 0.18;

	private MinerTargeting() {
	}

	/**
	 * The cheapest block of {@code type} within {@code radius} of the eye, or
	 * null if there is none. Cost is {@link Targets#cost}, which weights camera
	 * swing far above distance, so consecutive targets need only small turns.
	 * Anything in {@code excluded} is skipped, and scoring stops after
	 * {@value #MAX_CANDIDATES} candidates so a wide radius costs no more per
	 * tick than a narrow one.
	 */
	// ponytail: first 64 in iteration order, not the best 64; good enough while blocks come in veins
	public static BlockPos best(Minecraft mc, Block type, double radius, Set<BlockPos> excluded) {
		LocalPlayer player = mc.player;
		Vec3 eye = player.getEyePosition();
		Vec3 look = player.getLookAngle();
		int r = (int) Math.ceil(radius);
		double radiusSq = radius * radius;
		BlockPos base = BlockPos.containing(eye);

		BlockPos best = null;
		double bestCost = Double.MAX_VALUE;
		int scored = 0;
		for (BlockPos pos : BlockPos.betweenClosed(base.offset(-r, -r, -r), base.offset(r, r, r))) {
			Vec3 center = Vec3.atCenterOf(pos);
			// cheapest rejections first; the state lookup is the expensive one
			if (center.distanceToSqr(eye) > radiusSq
					|| excluded.contains(pos)
					|| !mc.level.getBlockState(pos).is(type)) {
				continue;
			}
			double cost = Targets.cost(eye, look, center, 0);
			if (cost < bestCost) {
				bestCost = cost;
				best = pos.immutable();
			}
			if (++scored >= MAX_CANDIDATES) {
				break;
			}
		}
		return best;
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
