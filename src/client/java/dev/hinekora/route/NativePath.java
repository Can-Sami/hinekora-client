package dev.hinekora.route;

import com.chattriggers.ctjs.api.world.pathfinding.CachedWorld;
import com.chattriggers.ctjs.api.world.pathfinding.NativePathResult;
import com.chattriggers.ctjs.api.world.pathfinding.NativePathfinderBridge;
import dev.hinekora.HinekoraClient;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * The native pathfinder from V5Loader, wired into this mod.
 *
 * <p>It keeps its own voxel copy of the world rather than reading Minecraft's,
 * which is what makes it fast enough to search off-thread — and what makes this
 * class necessary: every chunk and every block change has to be handed to it or
 * it plans against a world that no longer exists. Chunks arrive as packets and
 * are encoded a budgeted few per tick; single block changes go straight through.
 *
 * <p>Everything degrades to null when the native library will not load, which
 * happens on any platform it was not built for. Callers fall back to the Java
 * search, so an unsupported machine loses path quality and nothing else.
 */
public final class NativePath {
	private static final Logger LOGGER = LoggerFactory.getLogger(HinekoraClient.MOD_ID);
	/** Iterations the native search may spend before giving up. */
	private static final int MAX_ITERATIONS = 500_000;
	/** Weight above 1 trades optimality for speed; V5 runs the search this way. */
	private static final double HEURISTIC_WEIGHT = 1.2;

	private static boolean announced;
	private static Object level;

	private NativePath() {
	}

	/** Load the library and start mirroring. Safe to call when it is unavailable. */
	public static void init() {
		if (!NativePathfinderBridge.isAvailable()) {
			LOGGER.warn("Native pathfinder unavailable, falling back to the Java search: {}",
					NativePathfinderBridge.getLastError());
			return;
		}
		CachedWorld.INSTANCE.setWorldKey(null);
	}

	public static boolean available() {
		return NativePathfinderBridge.isAvailable();
	}

	/** Feed the mirror. Called from the packet mixin, on the client thread. */
	public static void onPacket(Packet<?> packet) {
		if (available()) {
			CachedWorld.INSTANCE.onPacketReceive(packet);
		}
	}

	/**
	 * Encode a few queued chunks and notice a world swap. The budget is why this
	 * is a tick job: encoding one chunk walks 4096 blocks, and a fresh area
	 * queues hundreds at once.
	 */
	public static void tick(Minecraft mc) {
		if (!available() || mc.level == null) {
			return;
		}
		if (mc.level != level) {
			// a new world is a new voxel space; the old one would send paths into terrain
			// that is no longer there
			level = mc.level;
			CachedWorld.INSTANCE.clear();
			NativePathfinderBridge.setWorld("hinekora",
					mc.level.getMinY(), mc.level.getMaxY());
			if (!announced) {
				announced = true;
				LOGGER.info("Native pathfinder ready");
			}
		}
		CachedWorld.INSTANCE.processPendingChunks();
	}

	/**
	 * A sparse point list from the player to {@code goal}, or null when the
	 * native search is unavailable or found nothing. The key path is used rather
	 * than every node: it is already the corner list the walker wants.
	 */
	public static List<Vec3> find(Minecraft mc, Vec3 goal) {
		if (!available()) {
			return null;
		}
		BlockPos start = mc.player.blockPosition();
		BlockPos target = BlockPos.containing(goal);
		NativePathResult result = NativePathfinderBridge.findPath(
				new NativePathfinderBridge.NativePathSearchRequest(
						new int[] { start.getX(), start.getY(), start.getZ() },
						new int[] { target.getX(), target.getY(), target.getZ() },
						false,
						MAX_ITERATIONS,
						HEURISTIC_WEIGHT,
						0,
						0,
						new int[0],
						new double[0]));
		if (result == null) {
			return null;
		}
		int[] points = result.keyPath.length >= 3 ? result.keyPath : result.path;
		List<Vec3> path = new ArrayList<>(points.length / 3);
		for (int i = 0; i + 2 < points.length; i += 3) {
			path.add(new Vec3(points[i] + 0.5, points[i + 1], points[i + 2] + 0.5));
		}
		// the first node is where the player already stands
		if (!path.isEmpty()) {
			path.removeFirst();
		}
		return path.isEmpty() ? null : path;
	}
}
