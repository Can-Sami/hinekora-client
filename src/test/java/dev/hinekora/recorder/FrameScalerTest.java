package dev.hinekora.recorder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FrameScalerTest {
	/** RGBA pixels, one int per pixel as 0xRRGGBB (alpha is always opaque). */
	private static byte[] rgba(int... pixels) {
		byte[] out = new byte[pixels.length * 4];
		for (int i = 0; i < pixels.length; i++) {
			out[i * 4] = (byte) (pixels[i] >> 16);
			out[i * 4 + 1] = (byte) (pixels[i] >> 8);
			out[i * 4 + 2] = (byte) pixels[i];
			out[i * 4 + 3] = (byte) 0xFF;
		}
		return out;
	}

	private static byte[] rgb(int... pixels) {
		byte[] out = new byte[pixels.length * 3];
		for (int i = 0; i < pixels.length; i++) {
			out[i * 3] = (byte) (pixels[i] >> 16);
			out[i * 3 + 1] = (byte) (pixels[i] >> 8);
			out[i * 3 + 2] = (byte) pixels[i];
		}
		return out;
	}

	@Test
	void sameSizeTopDownCopiesAndDropsAlpha() {
		byte[] out = new byte[2 * 2 * 3];
		FrameScaler.scale(rgba(0x010203, 0x040506, 0x070809, 0x0A0B0C), 2, 2, false, out, 2, 2);
		assertArrayEquals(rgb(0x010203, 0x040506, 0x070809, 0x0A0B0C), out);
	}

	@Test
	void bottomUpSourceIsFlippedUpright() {
		byte[] out = new byte[2 * 2 * 3];
		// rows arrive bottom row first, the way the GPU readback hands them over
		FrameScaler.scale(rgba(0x000003, 0x000004, 0x000001, 0x000002), 2, 2, true, out, 2, 2);
		assertArrayEquals(rgb(0x000001, 0x000002, 0x000003, 0x000004), out);
	}

	@Test
	void downscaleAveragesEachBlock() {
		byte[] out = new byte[2 * 1 * 3];
		FrameScaler.scale(rgba(
				0x000000, 0x0A0A0A, 0xFF0000, 0xFF0000,
				0x141414, 0x1E1E1E, 0xFF0000, 0xFF0000), 4, 2, false, out, 2, 1);
		assertArrayEquals(rgb(0x0F0F0F, 0xFF0000), out);
	}

	@Test
	void unevenRatioStillCoversEverySourcePixel() {
		// 5 wide into 2: blocks are 2 and 3 pixels wide, and none is skipped
		byte[] out = new byte[2 * 3];
		FrameScaler.scale(rgba(0x0A0000, 0x0A0000, 0x1E0000, 0x1E0000, 0x1E0000), 5, 1, false, out, 2, 1);
		assertArrayEquals(rgb(0x0A0000, 0x1E0000), out);
	}

	@Test
	void outputSizeKeepsAspectAndEvenDimensions() {
		assertArrayEquals(new int[] {640, 360}, FrameScaler.outputSize(1708, 960, 360));
		assertArrayEquals(new int[] {576, 360}, FrameScaler.outputSize(2880, 1800, 360));
		int[] odd = FrameScaler.outputSize(1001, 999, 361);
		assertEquals(0, odd[0] % 2);
		assertEquals(0, odd[1] % 2);
	}

	@Test
	void outputSizeNeverUpscales() {
		assertArrayEquals(new int[] {320, 180}, FrameScaler.outputSize(320, 180, 720));
	}

	@Test
	void undersizedBuffersAreRejected() {
		assertThrows(IllegalArgumentException.class,
				() -> FrameScaler.scale(new byte[4], 2, 2, false, new byte[3], 1, 1));
		assertThrows(IllegalArgumentException.class,
				() -> FrameScaler.scale(new byte[16], 2, 2, false, new byte[2], 1, 1));
	}
}
