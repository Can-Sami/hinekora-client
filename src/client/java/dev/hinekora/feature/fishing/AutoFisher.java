package dev.hinekora.feature.fishing;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Auto-caster for Hypixel SkyBlock fishing. On a bite Hypixel spawns an armor
 * stand named "!!!" above the bobber (the same signal SkyHanni reads); this
 * watches for it, reels in, and recasts. Only reads entity state already sent
 * to the client and only issues normal use-item actions. Delays are drawn in
 * continuous milliseconds rather than tick counts, and between bites the
 * camera drifts a little around the cast point so it never sits frozen.
 */
public class AutoFisher extends Feature {
	private static final double MARKER_RANGE = 3.5;
	private static final String BITE_MARKER = "!!!";
	/** How far around the anchor the idle gaze wanders, in blocks. */
	private static final double DRIFT_JITTER = 0.25;

	/** Longest SkyBlock wait is ~30s; raise if you fish somewhere slower. */
	private final Setting.Num stallSeconds = numSetting("Stall timeout",
			"Reel in and recast if nothing bites for this long", 40, 10, 90, 5, "s");
	private final Setting.Bool gazeDrift = boolSetting("Gaze drift",
			"Every so often re-aim near the bobber so the camera never freezes", true);

	private final Rotations rotations = new Rotations(() -> 140);

	private enum State { WAITING, BITTEN }

	private State state = State.WAITING;
	/** No action before this wall-clock time; replaces the old tick cooldown. */
	private long actAt;
	/** When the current wait for a bite began; stall check compares against it. */
	private long waitingSince;
	/** Stays false until the player casts the first line themselves; only then do we take over. */
	private boolean started;
	private Vec3 gazeAnchor;
	private long nextDriftAt;

	public AutoFisher() {
		super("AutoFish", Category.FISHING, "Reels in on the bite marker and recasts", GLFW.GLFW_KEY_O);
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (mc.screen != null || !player.getMainHandItem().is(Items.FISHING_ROD)) {
			return;
		}
		long now = System.currentTimeMillis();
		rotations.tick(player); // no-op unless a gaze drift is in progress
		if (rotations.done(player)) {
			rotations.stop(); // release the view; a live target would fight the user's mouse
		}
		if (now < actAt) {
			return;
		}

		FishingHook hook = player.fishing;
		switch (state) {
			case WAITING -> {
				if (hook == null) {
					if (!started) {
						return; // idle until the player casts the first line
					}
					useRod(mc); // recast
					waitingSince = now;
					actAt = now + between(300, 620);
				} else if (biteMarkerNear(mc, hook)) {
					begin(mc, now);
					state = State.BITTEN;
					// the tick clock only lets us act on 50ms boundaries, so keep the floor
					// at 100ms rather than letting a third of bites land at an inhuman 50ms
					actAt = now + (ThreadLocalRandom.current().nextInt(10) == 0
							? between(160, 260) : between(60, 90));
				} else if (started && (hook.getHookedIn() != null || now - waitingSince > stallSeconds.get() * 1000)) {
					// snagged a mob, or landed somewhere nothing will ever bite: reel in and retry
					useRod(mc);
					waitingSince = now;
					actAt = now + between(350, 620);
				} else {
					begin(mc, now); // the player's own cast is in the water; take it from here
					driftGaze(now);
				}
			}
			case BITTEN -> {
				if (hook != null) {
					useRod(mc); // reel in
				}
				state = State.WAITING;
				waitingSince = now;
				actAt = now + between(350, 620); // pause before recast
			}
		}
	}

	@Override
	protected void onToggle() {
		state = State.WAITING;
		actAt = 0;
		waitingSince = 0;
		started = false;
		gazeAnchor = null;
		nextDriftAt = 0;
		rotations.stop();
	}

	/** First arming: remember where the player was aiming so gaze drift stays near it. */
	private void begin(Minecraft mc, long now) {
		if (started) {
			return;
		}
		started = true;
		waitingSince = now;
		LocalPlayer player = mc.player;
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getLookAngle().scale(20));
		BlockHitResult hit = mc.level.clip(new ClipContext(
				eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
		gazeAnchor = hit.getLocation(); // a MISS still carries the ray end point
		nextDriftAt = now + between(10_000, 15_000);
	}

	/** Cobalt's anti-AFK trick: every 10-15s re-aim at the anchor ± a small jitter. */
	private void driftGaze(long now) {
		if (!gazeDrift.get() || gazeAnchor == null || now < nextDriftAt || otherFeatureRotating()) {
			return;
		}
		ThreadLocalRandom random = ThreadLocalRandom.current();
		rotations.start(gazeAnchor.add(
				random.nextDouble(-DRIFT_JITTER, DRIFT_JITTER),
				random.nextDouble(-DRIFT_JITTER, DRIFT_JITTER),
				random.nextDouble(-DRIFT_JITTER, DRIFT_JITTER)));
		nextDriftAt = now + between(10_000, 15_000);
	}

	/** Two features aiming the same camera would just fight; yield to the other one. */
	private boolean otherFeatureRotating() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature != this && feature.enabled() && feature.drivesView()) {
				return true;
			}
		}
		return false;
	}

	private boolean biteMarkerNear(Minecraft mc, FishingHook hook) {
		return !mc.level.getEntitiesOfClass(
				ArmorStand.class,
				hook.getBoundingBox().inflate(MARKER_RANGE),
				as -> as.hasCustomName() && as.getCustomName().getString().contains(BITE_MARKER)
		).isEmpty();
	}

	private void useRod(Minecraft mc) {
		if (mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND).consumesAction()) {
			mc.player.swing(InteractionHand.MAIN_HAND);
		}
	}

	private static long between(long minInclusive, long maxInclusive) {
		return ThreadLocalRandom.current().nextLong(minInclusive, maxInclusive + 1);
	}
}
