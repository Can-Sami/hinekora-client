package dev.hinekora.feature.mining;

import net.minecraft.core.BlockPos;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The Dragon's Lair floor as Pigeon and skydiao recognise it: a 5x5 around a
 * smooth sandstone block holding at least eight sandstone, with at least eight
 * red terracotta in the 5x5 directly above. Nothing else in the hollows pairs
 * those two. Pure so it can be checked without a world; the caller says which
 * blocks are which.
 */
final class LairFloor {
	static final int RADIUS = 2;
	private static final int MIN_MATCHES = 8;

	private LairFloor() {
	}

	static boolean matches(BlockPos floor, Predicate<BlockPos> isFloor, Predicate<BlockPos> isRoof) {
		return count(floor, isFloor) >= MIN_MATCHES && count(floor.above(), isRoof) >= MIN_MATCHES;
	}

	private static int count(BlockPos center, Predicate<BlockPos> match) {
		int n = 0;
		for (int dx = -RADIUS; dx <= RADIUS; dx++) {
			for (int dz = -RADIUS; dz <= RADIUS; dz++) {
				if (match.test(center.offset(dx, 0, dz))) {
					n++;
				}
			}
		}
		return n;
	}

	/** Self-check; needs only the Minecraft jar for BlockPos. */
	public static void main(String[] args) {
		BlockPos floor = new BlockPos(600, 100, 300);
		Set<BlockPos> sandstone = new HashSet<>();
		Set<BlockPos> terracotta = new HashSet<>();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				sandstone.add(floor.offset(dx, 0, dz)); // a 3x3 of each: nine, over the eight needed
				terracotta.add(floor.offset(dx, 1, dz));
			}
		}
		if (!matches(floor, sandstone::contains, terracotta::contains)) {
			throw new AssertionError("nine of each should match");
		}
		terracotta.remove(floor.offset(1, 1, 1));
		terracotta.remove(floor.offset(-1, 1, -1));
		if (matches(floor, sandstone::contains, terracotta::contains)) {
			throw new AssertionError("seven terracotta must not match");
		}
		if (matches(floor.above(), sandstone::contains, terracotta::contains)) {
			throw new AssertionError("the roof layer is not a floor");
		}
		System.out.println("ok");
	}
}
