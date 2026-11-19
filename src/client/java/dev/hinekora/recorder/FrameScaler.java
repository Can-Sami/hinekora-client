package dev.hinekora.recorder;

/**
 * Shrinks a captured RGBA frame to the recording's RGB size. Box filtering:
 * every output pixel is the average of the source block it covers, so no
 * source pixel is skipped and thin things (a block outline, a waypoint line)
 * fade instead of flickering in and out between frames.
 */
public final class FrameScaler {
	private FrameScaler() {
	}

	/**
	 * The recording size for a {@code sourceWidth}x{@code sourceHeight} frame:
	 * {@code targetHeight} tall with the source's aspect, both sides even (the
	 * H.264 encoder wants that), and never larger than the source.
	 */
	public static int[] outputSize(int sourceWidth, int sourceHeight, int targetHeight) {
		int height = Math.min(targetHeight, sourceHeight);
		int width = (int) Math.round((double) sourceWidth * height / sourceHeight);
		return new int[] {Math.max(2, width & ~1), Math.max(2, height & ~1)};
	}

	/**
	 * Scales {@code rgba} ({@code sw}x{@code sh}, 4 bytes per pixel) into
	 * {@code rgb} ({@code dw}x{@code dh}, 3 bytes per pixel). {@code bottomUp}
	 * means the source's first row is the bottom of the image, which is how a
	 * GPU readback arrives; the output is always top row first.
	 */
	public static void scale(byte[] rgba, int sw, int sh, boolean bottomUp, byte[] rgb, int dw, int dh) {
		if (rgba.length < sw * sh * 4) {
			throw new IllegalArgumentException("source buffer smaller than " + sw + "x" + sh);
		}
		if (rgb.length < dw * dh * 3) {
			throw new IllegalArgumentException("output buffer smaller than " + dw + "x" + dh);
		}
		int[] x0 = new int[dw];
		int[] x1 = new int[dw];
		for (int x = 0; x < dw; x++) {
			x0[x] = (int) ((long) x * sw / dw);
			x1[x] = Math.max(x0[x] + 1, (int) ((long) (x + 1) * sw / dw));
		}
		long[] sums = new long[dw * 3];
		for (int y = 0; y < dh; y++) {
			int y0 = (int) ((long) y * sh / dh);
			int y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * sh / dh));
			java.util.Arrays.fill(sums, 0);
			for (int sy = y0; sy < y1; sy++) {
				int row = (bottomUp ? sh - 1 - sy : sy) * sw * 4;
				for (int x = 0; x < dw; x++) {
					long r = 0;
					long g = 0;
					long b = 0;
					for (int sx = x0[x]; sx < x1[x]; sx++) {
						int i = row + sx * 4;
						r += rgba[i] & 0xFF;
						g += rgba[i + 1] & 0xFF;
						b += rgba[i + 2] & 0xFF;
					}
					sums[x * 3] += r;
					sums[x * 3 + 1] += g;
					sums[x * 3 + 2] += b;
				}
			}
			int out = y * dw * 3;
			int rows = y1 - y0;
			for (int x = 0; x < dw; x++) {
				long count = (long) rows * (x1[x] - x0[x]);
				rgb[out + x * 3] = (byte) (sums[x * 3] / count);
				rgb[out + x * 3 + 1] = (byte) (sums[x * 3 + 1] / count);
				rgb[out + x * 3 + 2] = (byte) (sums[x * 3 + 2] / count);
			}
		}
	}
}
