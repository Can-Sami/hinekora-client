package dev.hinekora.safety;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Feature;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Watches for the signals a Hypixel staff check produces — forced camera
 * rotation, teleport, hotbar slot swap, velocity shove, a real player walking
 * up — and reacts the way V5's failsafes do: after a randomized human-looking
 * delay, re-validated at fire time, and never inside the grace window that
 * follows a world change, death or a command the user typed themselves.
 * Hard signals disable every feature; a nearby player only alerts.
 *
 * <p>The recent-state history exists to exonerate the two big false-positive
 * classes: a lag rubber-band lands the player back somewhere they just were,
 * and a server position correction echoes back the rotation the client itself
 * sent a moment ago, which looks like a forced rotation while our own
 * controller is mid-turn.
 */
public final class Watchdog {
	private static final long GRACE_MS = 1500;
	/** How long a warp may take to land before its teleport stops being expected. */
	public static final long COMMAND_GRACE_MS = 8000;
	private static final long REACT_MIN_MS = 400;
	private static final long REACT_MAX_MS = 900;
	private static final double NEARBY_RADIUS = 6;
	private static final int NEARBY_SCAN_TICKS = 20;
	/**
	 * Consecutive one-second scans a player must stay in range before they are
	 * worth interrupting the user for. Three seconds is longer than it takes to
	 * run past and far shorter than a staff member spends watching.
	 */
	private static final int LINGER_SCANS = 3;
	/** Ticks of position/rotation history; ~1s covers any plausible rubber-band. */
	private static final int HISTORY = 20;
	/** A teleport landing this close to somewhere we just were is a correction, not a check. */
	private static final double REBOUND_TOLERANCE = 1.0;
	/** Rotation echo match tolerance, in degrees. */
	private static final double ECHO_TOLERANCE = 1.5;
	/** How closely a jump must follow the player's gaze to count as their own travel item. */
	private static final double SELF_TELEPORT_DOT = 0.85;

	private static long graceUntil;
	private static String pending;
	private static long triggeredAt;
	private static long reactAt;
	private static int ticks;

	private static final Vec3[] POSITIONS = new Vec3[HISTORY];
	private static final float[] YAWS = new float[HISTORY];
	private static final float[] PITCHES = new float[HISTORY];
	private static int historyHead;
	private static int historyCount;
	/**
	 * Consecutive scans each nearby player has been seen for. Counting rather than
	 * flagging is what lets a lingerer be told apart from a passer-by; the entry is
	 * dropped the moment they leave, so a return starts the count again.
	 */
	private static final Map<UUID, Integer> sightings = new HashMap<>();

	private Watchdog() {
	}

	/** Any world/server switch is a moment of legitimate forced packets. */
	public static void onWorldChange() {
		grace();
		sightings.clear();
		historyCount = 0;
		historyHead = 0;
	}

	/** Death or respawn: forced movement is expected, and it lands immediately. */
	public static void grace() {
		grace(GRACE_MS);
	}

	/**
	 * Hold off for a specific window. A command is slow in a way a death is not —
	 * a warp's teleport can arrive seconds after the packet that asked for it, by
	 * which time the ordinary grace has expired and the teleport reads as a check.
	 */
	public static void grace(long millis) {
		// never let a short grace cut a long one short
		graceUntil = Math.max(graceUntil, System.currentTimeMillis() + millis);
	}

	/** A hard signal: a server-side action only a staff check plausibly explains. */
	public static void signal(String reason) {
		long now = System.currentTimeMillis();
		if (!Failsafe.active() || !armed() || now < graceUntil || pending != null) {
			return;
		}
		pending = reason;
		triggeredAt = now;
		reactAt = now + ThreadLocalRandom.current().nextLong(REACT_MIN_MS, REACT_MAX_MS + 1);
	}

	/** True if the point is somewhere the player stood in the last second. */
	public static boolean isRebound(Vec3 position) {
		for (int i = 0; i < historyCount; i++) {
			if (POSITIONS[i] != null && POSITIONS[i].distanceTo(position) <= REBOUND_TOLERANCE) {
				return true;
			}
		}
		return false;
	}

	/**
	 * True if a jump from {@code pre} to {@code post} looks like the player's own
	 * doing. Every teleport a player can trigger — an ender pearl, Aspect of the
	 * End, an etherwarp — lands them along the line they were pointing at, while
	 * a staff check drops them somewhere unrelated to their gaze. Without this
	 * test, using your own travel item while a feature is armed reads as a check
	 * and shuts everything down, which is exactly the false alarm that teaches
	 * someone to stop trusting the alarm.
	 */
	public static boolean isSelfTeleport(Vec3 pre, Vec3 post, float yaw, float pitch) {
		Vec3 travelled = post.subtract(pre);
		if (travelled.lengthSqr() < 1.0E-6) {
			return false;
		}
		return travelled.normalize().dot(Vec3.directionFromRotation(pitch, yaw)) > SELF_TELEPORT_DOT;
	}

	/** True if this rotation is one the client itself held in the last second. */
	public static boolean isRotationEcho(float yaw, float pitch) {
		for (int i = 0; i < historyCount; i++) {
			if (Math.abs(Mth.wrapDegrees(YAWS[i] - yaw)) <= ECHO_TOLERANCE
					&& Math.abs(PITCHES[i] - pitch) <= ECHO_TOLERANCE) {
				return true;
			}
		}
		return false;
	}

	/** Call once per client tick with a live player and level. */
	public static void tick(Minecraft mc) {
		long now = System.currentTimeMillis();
		if (mc.player.isDeadOrDying()) {
			grace();
		}
		record(mc);

		if (pending != null && now >= reactAt) {
			String reason = pending;
			pending = null;
			// exonerated if a world change, death or user command landed during the delay
			if (graceUntil <= triggeredAt && armed()) {
				for (Feature feature : HinekoraClient.FEATURES) {
					if (feature.enabled() && feature.automates()) {
						feature.toggle(mc);
					}
				}
				Alert.hard(mc, "Check suspected — " + reason + ". Features disabled.");
			}
		}

		if (armed() && Failsafe.active() && Failsafe.nearbyEnabled()
				&& ++ticks % NEARBY_SCAN_TICKS == 0) {
			scanNearby(mc);
		}
	}

	private static void record(Minecraft mc) {
		POSITIONS[historyHead] = mc.player.position();
		YAWS[historyHead] = mc.player.getYRot();
		PITCHES[historyHead] = mc.player.getXRot();
		historyHead = (historyHead + 1) % HISTORY;
		if (historyCount < HISTORY) {
			historyCount++;
		}
	}

	/** Alert once per player who settles in nearby; someone passing through stays quiet. */
	private static void scanNearby(Minecraft mc) {
		Set<UUID> inRange = new HashSet<>();
		for (AbstractClientPlayer other : mc.level.players()) {
			// Hypixel NPCs and fake entities carry version-2 UUIDs; real players are version 4
			if (other == mc.player
					|| other.getUUID().version() != 4
					|| other.distanceToSqr(mc.player) > NEARBY_RADIUS * NEARBY_RADIUS) {
				continue;
			}
			UUID id = other.getUUID();
			inRange.add(id);
			// Someone walking past is not why this exists — a staff member checking you
			// stands there. Requiring them to still be here several scans later is what
			// separates the two, and it is also what keeps a busy lobby from firing the
			// siren at every passer-by until the user stops hearing it.
			int seen = sightings.merge(id, 1, Integer::sum);
			if (seen == LINGER_SCANS) {
				Alert.soft(mc, "Player nearby: " + other.getName().getString());
			}
		}
		sightings.keySet().retainAll(inRange); // left the area: they start over if they return
	}

	/** True only while something is acting in the world; a HUD must not arm the alarm. */
	private static boolean armed() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature.enabled() && feature.automates()) {
				return true;
			}
		}
		return false;
	}
}
