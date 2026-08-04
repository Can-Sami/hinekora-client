package dev.hinekora.util;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.function.Predicate;

/** Finding things to aim at: blocks to break, entities to hit, points to look at. */
public final class Targets {
	/**
	 * Sample offsets across a block face, from the middle outward. Kept to three
	 * per axis because the miner now rays every candidate it ranks: a visible
	 * block is found on the first sample either way, while a buried one costs the
	 * whole sweep, and that worst case is the one multiplied by the candidate
	 * budget. A denser grid only buys sliver-thin gaps, which are exactly the
	 * targets the stability check throws away again.
	 */
	private static final double[] FACE_SAMPLES = { 0.5, 0.25, 0.75 };

	private Targets() {
	}

	/**
	 * Distance from the eye to the nearest point of a block, which is what the
	 * server uses to decide reach. Measuring to the block's center instead
	 * over-estimates by up to half a cube diagonal (~0.87 blocks) and makes
	 * blocks look out of range that the server would happily let you break.
	 */
	public static double reachDistanceSq(Vec3 eye, BlockPos pos) {
		return new AABB(pos).distanceToSqr(eye);
	}

	public static boolean inReach(LocalPlayer player, BlockPos pos) {
		double reach = player.blockInteractionRange();
		return reachDistanceSq(player.getEyePosition(), pos) <= reach * reach;
	}

	/**
	 * A point on {@code pos} the player can actually see, or null if none is.
	 * Aiming at block centers fails whenever anything clips the middle of the
	 * block even though a corner of the face is wide open; sampling the visible
	 * face finds that corner, and varies the aim point so it is never the exact
	 * center twice in a row.
	 */
	public static Vec3 visiblePoint(Minecraft mc, BlockPos pos) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 center = Vec3.atCenterOf(pos);
		// try the face we approach from first, then the rest
		Direction primary = Direction.getApproximateNearest(
				eye.x - center.x, eye.y - center.y, eye.z - center.z);
		Vec3 hit = sampleFace(mc, pos, primary, eye);
		if (hit != null) {
			return hit;
		}
		for (Direction face : Direction.values()) {
			if (face != primary) {
				Vec3 point = sampleFace(mc, pos, face, eye);
				if (point != null) {
					return point;
				}
			}
		}
		return null;
	}

	/** First visible sample point on one face of a block, or null. */
	private static Vec3 sampleFace(Minecraft mc, BlockPos pos, Direction face, Vec3 eye) {
		// inset slightly so a sample never lands exactly on a shared edge
		double inset = 0.06;
		for (double u : FACE_SAMPLES) {
			for (double v : FACE_SAMPLES) {
				Vec3 point = facePoint(pos, face, clampInset(u, inset), clampInset(v, inset));
				if (canSee(mc, eye, point, pos)) {
					return point;
				}
			}
		}
		return null;
	}

	private static double clampInset(double value, double inset) {
		return Math.min(1 - inset, Math.max(inset, value));
	}

	/** A point on the given face of a block, at (u, v) across that face. */
	private static Vec3 facePoint(BlockPos pos, Direction face, double u, double v) {
		double x = pos.getX();
		double y = pos.getY();
		double z = pos.getZ();
		return switch (face.getAxis()) {
			case X -> new Vec3(x + (face == Direction.EAST ? 1 : 0), y + u, z + v);
			case Y -> new Vec3(x + u, y + (face == Direction.UP ? 1 : 0), z + v);
			case Z -> new Vec3(x + u, y + v, z + (face == Direction.SOUTH ? 1 : 0));
		};
	}

	/** True if a ray from the eye to the point lands on the intended block. */
	public static boolean canSee(Minecraft mc, Vec3 eye, Vec3 point, BlockPos pos) {
		BlockHitResult hit = mc.level.clip(new ClipContext(
				eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos);
	}

	/**
	 * How much this block costs to go for. V5's scoring: distance matters, but
	 * how far the camera has to swing matters far more, so the next block is
	 * almost always the one already closest to where we are looking. Choosing
	 * by raw distance instead produces the big camera whips that read as a bot.
	 */
	public static double cost(Vec3 eye, Vec3 look, Vec3 target, double baseCost) {
		Vec3 toTarget = target.subtract(eye);
		double distance = toTarget.length();
		double alignment = distance < 1.0E-4 ? 1 : toTarget.scale(1 / distance).dot(look);
		return baseCost + distance * 2 - alignment * 50;
	}

	/** Nearest living entity within range matching the filter, or null. */
	public static LivingEntity nearestEntity(Minecraft mc, double range, Predicate<LivingEntity> filter) {
		LocalPlayer player = mc.player;
		AABB box = player.getBoundingBox().inflate(range);
		LivingEntity best = null;
		double bestDistSq = range * range;
		for (Entity entity : mc.level.getEntities(player, box)) {
			if (!(entity instanceof LivingEntity living) || !living.isAlive() || !filter.test(living)) {
				continue;
			}
			double distSq = living.distanceToSqr(player);
			if (distSq < bestDistSq) {
				bestDistSq = distSq;
				best = living;
			}
		}
		return best;
	}

	/** The point on an entity to aim at: the middle of its body, not its feet. */
	public static Vec3 aimPoint(Entity entity) {
		return entity.position().add(0, entity.getBbHeight() * 0.6, 0);
	}
}
