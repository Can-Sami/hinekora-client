package dev.hinekora.recorder;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Packs a cube of block ids as a palette plus one index per voxel, base64'd.
 * A cube around the player is mostly the same handful of blocks, so this is a
 * fraction of the size of the ids spelled out, before gzip even starts.
 */
public final class VoxelCodec {
	/** {@code width} is bytes per index: 1 while the palette fits a byte, else 2 (big-endian). */
	public record Encoded(List<String> palette, int width, String indices) {
	}

	private VoxelCodec() {
	}

	/** Indices alone, for a caller that numbered its own palette. */
	public record Packed(int width, String indices) {
	}

	public static Encoded encode(List<String> ids) {
		Map<String, Integer> index = new HashMap<>();
		List<String> palette = new ArrayList<>();
		int[] codes = new int[ids.size()];
		for (int i = 0; i < codes.length; i++) {
			codes[i] = index.computeIfAbsent(ids.get(i), id -> {
				palette.add(id);
				return palette.size() - 1;
			});
		}
		Packed packed = pack(codes, palette.size());
		return new Encoded(List.copyOf(palette), packed.width(), packed.indices());
	}

	/** {@code codes} index a palette of {@code paletteSize} entries the caller keeps. */
	public static Packed pack(int[] codes, int paletteSize) {
		int width = paletteSize <= 256 ? 1 : 2;
		ByteBuffer bytes = ByteBuffer.allocate(codes.length * width);
		for (int code : codes) {
			if (width == 1) {
				bytes.put((byte) code);
			} else {
				bytes.putShort((short) code);
			}
		}
		return new Packed(width, Base64.getEncoder().encodeToString(bytes.array()));
	}

	/** The inverse of {@link #encode}; the reader side does the same in Python. */
	public static List<String> decode(Encoded encoded) {
		ByteBuffer bytes = ByteBuffer.wrap(Base64.getDecoder().decode(encoded.indices()));
		List<String> ids = new ArrayList<>();
		while (bytes.hasRemaining()) {
			int code = encoded.width() == 1 ? bytes.get() & 0xFF : bytes.getShort() & 0xFFFF;
			ids.add(encoded.palette().get(code));
		}
		return List.copyOf(ids);
	}
}
