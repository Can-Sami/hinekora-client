package dev.hinekora.recorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Writes the world the client has loaded into the recording, a few chunks a
 * tick, as "chunk" events. With these and the "blk" changes a reader can
 * rebuild every block at any tick, so what the player could see (line of
 * sight, the blocks around a target, how far the next vein was) is worked out
 * afterwards instead of being decided now. Main thread only.
 */
final class ChunkDumper {
	/** Enough to write a 12-chunk view in a few seconds, little enough not to be felt. */
	private static final int CHUNKS_PER_TICK = 4;
	private static final int SECTION_SIDE = 16;
	private static final int SECTION_BLOCKS = SECTION_SIDE * SECTION_SIDE * SECTION_SIDE;

	private final LinkedHashSet<Long> queue = new LinkedHashSet<>();
	private final Map<BlockState, String> names = new IdentityHashMap<>();
	private Object lastLevel;

	/** A chunk the server just sent or replaced. */
	void queue(int x, int z) {
		queue.add(key(x, z));
	}

	/** Emits the next few queued chunks; on a new world, first queues everything already loaded. */
	void drain(Minecraft mc, Consumer<JsonObject> emit) {
		ClientLevel level = mc.level;
		if (level != lastLevel) {
			lastLevel = level;
			queueLoaded(mc);
		}
		Iterator<Long> next = queue.iterator();
		for (int written = 0; written < CHUNKS_PER_TICK && next.hasNext(); ) {
			long key = next.next();
			next.remove();
			// not loaded any more means the player left before its turn came
			LevelChunk chunk = level.getChunkSource().getChunk(x(key), z(key), ChunkStatus.FULL, false);
			if (chunk != null) {
				emit.accept(encode(chunk, x(key), z(key)));
				written++;
			}
		}
	}

	int pending() {
		return queue.size();
	}

	/** Chunks from the world before are gone; the ones around the player now go nearest first. */
	private void queueLoaded(Minecraft mc) {
		queue.clear();
		int radius = mc.options.getEffectiveRenderDistance() + 1;
		int centreX = mc.player.chunkPosition().x();
		int centreZ = mc.player.chunkPosition().z();
		List<long[]> found = new ArrayList<>();
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				if (mc.level.getChunkSource().getChunk(centreX + dx, centreZ + dz, ChunkStatus.FULL, false) != null) {
					found.add(new long[] {(long) dx * dx + (long) dz * dz, key(centreX + dx, centreZ + dz)});
				}
			}
		}
		found.sort(Comparator.comparingLong(entry -> entry[0]));
		found.forEach(entry -> queue.add(entry[1]));
	}

	private JsonObject encode(LevelChunk chunk, int x, int z) {
		JsonArray sections = new JsonArray();
		LevelChunkSection[] all = chunk.getSections();
		for (int i = 0; i < all.length; i++) {
			if (all[i] != null && !all[i].hasOnlyAir()) {
				sections.add(encode(all[i], chunk.getSectionYFromSectionIndex(i)));
			}
		}
		JsonObject event = GameSampler.event("chunk");
		event.addProperty("x", x);
		event.addProperty("z", z);
		event.add("s", sections);
		return event;
	}

	/** One 16-cube: x fastest, then z, then y, the same order as "vox". */
	private JsonObject encode(LevelChunkSection section, int sectionY) {
		Map<BlockState, Integer> index = new IdentityHashMap<>();
		JsonArray palette = new JsonArray();
		int[] codes = new int[SECTION_BLOCKS];
		int at = 0;
		for (int y = 0; y < SECTION_SIDE; y++) {
			for (int z = 0; z < SECTION_SIDE; z++) {
				for (int x = 0; x < SECTION_SIDE; x++) {
					BlockState state = section.getBlockState(x, y, z);
					Integer code = index.get(state);
					if (code == null) {
						code = index.size();
						index.put(state, code);
						palette.add(name(state));
					}
					codes[at++] = code;
				}
			}
		}
		JsonObject out = new JsonObject();
		out.addProperty("y", sectionY);
		out.add("pal", palette);
		if (index.size() > 1) { // one entry: the whole section is that block
			VoxelCodec.Packed packed = VoxelCodec.pack(codes, index.size());
			out.addProperty("w", packed.width());
			out.addProperty("idx", packed.indices());
		}
		return out;
	}

	/** "minecraft:oak_stairs[facing=north,half=bottom]"; the properties decide the shape, so they are kept. */
	String name(BlockState state) {
		return names.computeIfAbsent(state, ChunkDumper::spell);
	}

	static String spell(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()) + properties(state);
	}

	/** "[facing=north,half=bottom]", or empty for a block with no properties. */
	static String properties(BlockState state) {
		String text = state.toString(); // Block{minecraft:oak_stairs}[facing=north,...]
		int open = text.indexOf('[', text.indexOf('}') + 1);
		return open < 0 ? "" : text.substring(open);
	}

	private static long key(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	private static int x(long key) {
		return (int) (key >> 32);
	}

	private static int z(long key) {
		return (int) key;
	}
}
