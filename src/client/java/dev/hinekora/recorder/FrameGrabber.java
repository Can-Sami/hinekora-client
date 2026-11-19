package dev.hinekora.recorder;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Copies the frame on screen off the GPU for the {@link VideoEncoder}, the way
 * vanilla's screenshot does but without its per-pixel loop on the render
 * thread: the GPU copy is asynchronous, and the only render-thread cost is
 * one bulk copy out of the mapped buffer when it lands.
 *
 * <p>Copies complete in the order they were asked for, which is what keeps
 * frame N of a video file the Nth grab of its segment. A grab that was
 * accepted but fails later is filled with a duplicate frame for the same
 * reason. Render thread only.
 */
final class FrameGrabber {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	/** GPU copies in flight at once; a grab beyond that is skipped, not queued. */
	private static final int SLOTS = 3;
	private static final int RGBA = 4;

	private static final class Slot {
		private GpuBuffer buffer;
		private long size;
		private boolean busy;
	}

	private final VideoEncoder encoder;
	private final List<Slot> slots = new ArrayList<>();
	private int inFlight;
	private boolean closed;
	private Runnable onDrained;
	private volatile String failure;

	FrameGrabber(VideoEncoder encoder) {
		this.encoder = encoder;
	}

	/** Why capture stopped, or null while it works. */
	String failure() {
		return failure;
	}

	/**
	 * Asks for a copy of the last finished frame for {@code segment}. True means
	 * the frame is promised to the encoder and takes the segment's next frame
	 * index; false means no frame was taken this time.
	 */
	boolean grab(Minecraft mc, int segment) {
		if (closed || failure != null || encoder.failure().isPresent()) {
			return false; // a failed encoder writes nothing more, so no index may be promised
		}
		RenderTarget target = mc.gameRenderer.mainRenderTarget();
		GpuTexture texture = target.getColorTexture();
		if (texture == null || texture.isClosed()) {
			return false;
		}
		if (texture.getFormat().blockSize() != RGBA) {
			fail("unexpected framebuffer format " + texture.getFormat(), null);
			return false;
		}
		int width = target.width;
		int height = target.height;
		long size = (long) width * height * RGBA;
		if (size > Integer.MAX_VALUE) {
			fail("framebuffer too large to capture: " + width + "x" + height, null);
			return false;
		}
		Slot slot = freeSlot(size);
		if (slot == null) {
			return false;
		}
		byte[] raw = encoder.borrow((int) size);
		if (raw == null) {
			return false; // the encoder is behind; skip rather than queue up full frames
		}
		GpuBuffer buffer = slot.buffer;
		slot.busy = true;
		inFlight++;
		try {
			RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(texture, buffer, 0,
					() -> landed(slot, buffer, raw, width, height, segment), 0);
		} catch (RuntimeException e) {
			slot.busy = false;
			inFlight--;
			encoder.giveBack(raw);
			fail("could not request a frame copy", e);
			return false;
		}
		return true;
	}

	/** Stops grabbing; {@code then} runs once every copy already asked for has landed. */
	void closeThen(Runnable then) {
		closed = true;
		onDrained = then;
		for (Slot slot : slots) {
			if (!slot.busy) {
				release(slot);
			}
		}
		drainedCheck();
	}

	private void landed(Slot slot, GpuBuffer buffer, byte[] raw, int width, int height, int segment) {
		boolean copied = false;
		try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
			view.data().get(0, raw, 0, width * height * RGBA);
			copied = true;
		} catch (RuntimeException e) {
			fail("could not read a frame back", e);
		} finally {
			slot.busy = false;
			inFlight--;
			if (closed) {
				release(slot);
			}
		}
		if (copied) {
			encoder.submit(segment, raw, width, height, true);
		} else {
			encoder.giveBack(raw);
			encoder.duplicate(segment); // the index was promised; keep the file in step
		}
		drainedCheck();
	}

	private Slot freeSlot(long size) {
		for (Slot slot : slots) {
			if (!slot.busy && slot.size == size && slot.buffer != null && !slot.buffer.isClosed()) {
				return slot;
			}
		}
		Slot reuse = null;
		if (slots.size() < SLOTS) {
			reuse = new Slot();
			slots.add(reuse);
		} else {
			for (Slot slot : slots) {
				if (!slot.busy) {
					reuse = slot; // the window was resized: this one is the wrong size now
					break;
				}
			}
		}
		if (reuse == null) {
			return null;
		}
		release(reuse);
		try {
			reuse.buffer = RenderSystem.getDevice().createBuffer(() -> "hinekora recorder frame",
					GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, size);
			reuse.size = size;
			return reuse;
		} catch (RuntimeException e) {
			fail("could not allocate a frame buffer", e);
			return null;
		}
	}

	private static void release(Slot slot) {
		if (slot.buffer != null && !slot.buffer.isClosed()) {
			slot.buffer.close();
		}
		slot.buffer = null;
		slot.size = 0;
	}

	private void drainedCheck() {
		if (closed && inFlight == 0 && onDrained != null) {
			Runnable then = onDrained;
			onDrained = null;
			then.run();
		}
	}

	private void fail(String why, Exception cause) {
		if (failure == null) {
			failure = why;
			LOGGER.error("Recorder video capture stopped: {}", why, cause);
		}
	}
}
