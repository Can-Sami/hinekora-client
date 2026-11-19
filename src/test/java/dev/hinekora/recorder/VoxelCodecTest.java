package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VoxelCodecTest {
	@Test
	void paletteIsInOrderOfFirstAppearance() {
		VoxelCodec.Encoded encoded = VoxelCodec.encode(List.of("stone", "air", "stone", "glass"));
		assertEquals(List.of("stone", "air", "glass"), encoded.palette());
	}

	@Test
	void smallPaletteRoundTrips() {
		List<String> ids = List.of("air", "air", "minecraft:light_blue_wool", "air", "minecraft:bedrock");
		VoxelCodec.Encoded encoded = VoxelCodec.encode(ids);
		assertEquals(1, encoded.width());
		assertEquals(ids, VoxelCodec.decode(encoded));
	}

	@Test
	void paletteOver256EntriesUsesTwoBytesAndRoundTrips() {
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < 300; i++) {
			ids.add("block_" + i);
		}
		ids.add("block_299");
		VoxelCodec.Encoded encoded = VoxelCodec.encode(ids);
		assertEquals(2, encoded.width());
		assertEquals(ids, VoxelCodec.decode(encoded));
	}

	@Test
	void emptyInputEncodesToNothing() {
		VoxelCodec.Encoded encoded = VoxelCodec.encode(List.of());
		assertEquals(List.of(), encoded.palette());
		assertEquals(List.of(), VoxelCodec.decode(encoded));
	}

	@Test
	void packedIndicesMatchEncodeForTheSamePalette() {
		List<String> ids = List.of("stone", "air", "stone", "glass");
		VoxelCodec.Packed packed = VoxelCodec.pack(new int[] {0, 1, 0, 2}, 3);
		VoxelCodec.Encoded encoded = VoxelCodec.encode(ids);
		assertEquals(encoded.width(), packed.width());
		assertEquals(encoded.indices(), packed.indices());
	}

	@Test
	void packUsesTwoBytesPastAByteSizedPalette() {
		VoxelCodec.Packed packed = VoxelCodec.pack(new int[] {0, 299}, 300);
		assertEquals(2, packed.width());
		assertEquals(List.of("a", "b"), VoxelCodec.decode(
				new VoxelCodec.Encoded(paletteOf(300, "a", "b"), packed.width(), packed.indices())));
	}

	private static List<String> paletteOf(int size, String first, String last) {
		List<String> palette = new ArrayList<>();
		for (int i = 0; i < size; i++) {
			palette.add(i == 0 ? first : i == size - 1 ? last : "x" + i);
		}
		return palette;
	}
}
