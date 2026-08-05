package dev.hinekora.safety;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Clip;
import javax.sound.sampled.AudioSystem;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Gets an away user's attention. Chat is not enough for someone alt-tabbed
 * with game volume at zero, so this also requests OS window attention
 * (taskbar flash / dock bounce) and plays a synthesized two-tone siren
 * through javax.sound — deliberately outside Minecraft's sound engine.
 */
public final class Alert {
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	private static final float SAMPLE_RATE = 22050;
	/** The siren thread currently sounding, so a hard alert can cut a soft one short. */
	private static final AtomicReference<Thread> SIREN = new AtomicReference<>();

	private Alert() {
	}

	/** Full siren; a check is suspected and the user must come back now. */
	public static void hard(Minecraft mc, String reason) {
		notify(mc, reason, 4, true);
	}

	/** One short cycle; worth a look, not an emergency. */
	public static void soft(Minecraft mc, String reason) {
		notify(mc, reason, 1, false);
	}

	private static void notify(Minecraft mc, String reason, int sirenCycles, boolean preempt) {
		if (mc.player != null) {
			mc.player.sendSystemMessage(Component.literal("Hinekora ▸ " + reason));
			mc.player.sendOverlayMessage(Component.literal("Hinekora ▸ " + reason));
		}
		GLFW.glfwRequestWindowAttention(mc.getWindow().handle());

		if (!Failsafe.sirenEnabled()) {
			return; // the chat line and the window flash still land; only the noise is off
		}
		Thread siren = Thread.ofVirtual().unstarted(() -> siren(sirenCycles));
		if (preempt) {
			// an emergency must never be swallowed by a courtesy beep already sounding
			Thread previous = SIREN.getAndSet(siren);
			if (previous != null) {
				previous.interrupt();
			}
			siren.start();
		} else if (SIREN.compareAndSet(null, siren)) {
			siren.start();
		}
	}

	private static void siren(int cycles) {
		try {
			byte[] pcm = twoToneSecond();
			Clip clip = AudioSystem.getClip();
			try {
				clip.open(new AudioFormat(SAMPLE_RATE, 16, 1, true, false), pcm, 0, pcm.length);
				clip.loop(cycles - 1);
				Thread.sleep(cycles * 1000L + 200);
			} finally {
				clip.close();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt(); // preempted by a hard alert; its clip is closing
		} catch (Exception e) {
			LOGGER.warn("Alert siren failed", e);
		} finally {
			SIREN.compareAndSet(Thread.currentThread(), null);
		}
	}

	/** One second of 880 Hz then 660 Hz sine, with short fades so segments don't click. */
	private static byte[] twoToneSecond() {
		int samples = (int) SAMPLE_RATE;
		int half = samples / 2;
		int fade = (int) (SAMPLE_RATE * 0.01);
		byte[] out = new byte[samples * 2];
		for (int i = 0; i < samples; i++) {
			double freq = i < half ? 880 : 660;
			int intoSegment = i < half ? i : i - half;
			int segmentLength = i < half ? half : samples - half;
			double envelope = Math.min(1,
					Math.min(intoSegment, segmentLength - intoSegment) / (double) fade);
			short s = (short) (0.6 * envelope * Math.sin(2 * Math.PI * freq * i / SAMPLE_RATE) * Short.MAX_VALUE);
			out[2 * i] = (byte) s;
			out[2 * i + 1] = (byte) (s >> 8);
		}
		return out;
	}
}
