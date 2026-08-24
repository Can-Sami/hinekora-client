package dev.hinekora.feature.fishing;

import com.mojang.authlib.properties.Property;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.safety.Alert;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.Locale;

/**
 * Plays the Year of the Seal Bouncy Beach Ball for Fishy Treats. Throws the
 * ball, sneak-walks to stay under it so it bounces off the head, and once the
 * treat cap is reached (40 bounces; nothing past it pays) steps aside to let
 * it drop, then throws the next one. The camera is never touched: the ball is
 * chased with the movement keys relative to wherever the player already looks.
 *
 * <p>The ball is the armor stand Hypixel dresses in the beach-ball skull, the
 * same texture SkyHanni's catch helper keys on, and bounces are counted the way
 * it counts them: the ball's motion turning from falling to rising. Where it
 * will come down is the current spot carried along its horizontal drift for
 * the ticks it still has in the air, from its measured speed and pull.
 */
public class BeachBall extends Feature {
	/** Skin hash inside the ball skull's profile; the one thing that tells it from any other stand. */
	private static final String BALL_TEXTURE = "2adf9d71367cd6e505fb48caaa5acdcdff2a09f66c488daf04d045ee0bf528e1";
	private static final String ITEM_NAME = "Bouncy Beach Ball";
	/** A fresh ball starts above the thrower's head; anything further off is someone else's. */
	private static final double ADOPT_RADIUS = 3;
	private static final double SCAN_HEIGHT = 30;
	/** Under the ball to within this, horizontally, counts as there. */
	private static final double UNDER = 0.2;
	/** Ticks between two motion reversals for the second to count as its own bounce. */
	private static final int BOUNCE_GAP_TICKS = 10;
	/** Pull per tick² assumed until the ball has been watched long enough to measure it. */
	private static final double DEFAULT_GRAVITY = 0.04;
	/** Never chase further than this from where the ball was thrown. */
	private static final double LEASH = 8;
	/** Once this far to the side the ball cannot land on us; stop backing off. */
	private static final double CLEAR = 2;
	private static final long BALL_APPEAR_MS = 3000;
	private static final long ROUND_TIMEOUT_MS = 15_000;
	private static final int MAX_FAILED_THROWS = 3;

	private final Setting.Num bounces = numSetting("Bounces",
			"Let the ball drop after this many; treats cap at 40", 40, 1, 200, 1, "");
	private final Setting.Bool sneak = boolSetting("Sneak",
			"Hold sneak while chasing the ball", true);

	private enum State { THROW, TRACK, MISS }

	private State state = State.THROW;
	private final Keys keys = new Keys();
	private final Timing delay = new Timing();
	/** Entity id of the ball in play, or -1. */
	private int ballId = -1;
	private int bounceCount;
	private int failedThrows;
	private long thrownAt;
	private long missingSince;
	private double throwX;
	private double throwZ;
	/** Ball motion from the last tick: vertical speed, whether it was going up, ticks since the last bounce. */
	private double lastVy;
	private boolean rising;
	private int ticksSinceBounce;
	private double gravity = DEFAULT_GRAVITY;

	public BeachBall() {
		super("BeachBall", Category.FISHING, "Bounces the Bouncy Beach Ball to the treat cap, on a loop",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.screen != null) {
			keys.release(mc.options);
			return;
		}
		ArmorStand ball = ball(mc);
		switch (state) {
			case THROW -> tickThrow(mc, ball);
			case TRACK -> tickTrack(mc, ball);
			case MISS -> tickMiss(mc, ball);
		}
	}

	private void tickThrow(Minecraft mc, ArmorStand ball) {
		LocalPlayer player = mc.player;
		if (ball != null) {
			ballId = ball.getId();
			bounceCount = 0;
			lastVy = 0;
			rising = true;
			ticksSinceBounce = BOUNCE_GAP_TICKS;
			failedThrows = 0;
			state = State.TRACK;
			return;
		}
		if (!delay.ready()) {
			return;
		}
		if (thrownAt != 0) {
			if (System.currentTimeMillis() - thrownAt < BALL_APPEAR_MS) {
				return; // the ball is on its way from the server
			}
			thrownAt = 0;
			if (++failedThrows >= MAX_FAILED_THROWS) {
				toggle(mc);
				Alert.soft(mc, "BeachBall: no ball appeared after throwing — off");
				return;
			}
		}
		int slot = hotbarSlot(player.getInventory());
		if (slot < 0) {
			toggle(mc);
			Alert.soft(mc, "BeachBall: no " + ITEM_NAME + " in the hotbar — off");
			return;
		}
		if (player.getInventory().getSelectedSlot() != slot) {
			player.getInventory().setSelectedSlot(slot);
			delay.schedule(150, 350); // a hand moving to the key, then to the mouse
			return;
		}
		keys.sneak(mc.options, sneak.get());
		if (mc.gameMode.useItem(player, InteractionHand.MAIN_HAND).consumesAction()) {
			player.swing(InteractionHand.MAIN_HAND);
		}
		thrownAt = System.currentTimeMillis();
		throwX = player.getX();
		throwZ = player.getZ();
		delay.schedule(200, 400);
	}

	private void tickTrack(Minecraft mc, ArmorStand ball) {
		LocalPlayer player = mc.player;
		if (ball == null) {
			endRound(mc); // dropped early; try again
			return;
		}
		double vy = ball.getY() - ball.yo;
		// a bounce is the ball turning upward; a reversal right after one is the
		// interpolation settling, not a second hit
		if (vy > 0 && !rising && ticksSinceBounce >= BOUNCE_GAP_TICKS) {
			bounceCount++;
			ticksSinceBounce = 0;
		} else if (rising && vy < 0) {
			// free flight from up to down is where the pull shows cleanly; settle on it
			gravity = Mth.lerp(0.2, gravity, Mth.clamp(lastVy - vy, 0.005, 0.15));
		}
		rising = vy > 0;
		lastVy = vy;
		ticksSinceBounce++;

		if (bounceCount >= bounces.get().intValue()) {
			missingSince = System.currentTimeMillis();
			state = State.MISS;
			return;
		}
		if (Math.hypot(player.getX() - throwX, player.getZ() - throwZ) > LEASH) {
			keys.release(mc.options); // wandered too far; let this one go
			return;
		}
		double ticksLeft = ticksUntilHeadHeight(ball, player);
		double dx = ball.getX() + (ball.getX() - ball.xo) * ticksLeft - player.getX();
		double dz = ball.getZ() + (ball.getZ() - ball.zo) * ticksLeft - player.getZ();
		if (Math.hypot(dx, dz) > UNDER) {
			keys.moveToward(dx, dz, player.getYRot(), mc.options);
		} else {
			keys.hold(mc.options, false, false, false, false);
		}
		keys.sneak(mc.options, sneak.get());
	}

	/** Ticks until the ball is back down at head height, on its last measured speed and pull. */
	private double ticksUntilHeadHeight(ArmorStand ball, LocalPlayer player) {
		double h = ball.getY() - (player.getY() + player.getBbHeight());
		if (h <= 0) {
			return 0;
		}
		// h + vy·t − ½g·t² = 0, the positive root
		double t = (lastVy + Math.sqrt(lastVy * lastVy + 2 * gravity * h)) / gravity;
		return Mth.clamp(t, 0, 200);
	}

	private void tickMiss(Minecraft mc, ArmorStand ball) {
		LocalPlayer player = mc.player;
		if (ball == null || System.currentTimeMillis() - missingSince > ROUND_TIMEOUT_MS) {
			endRound(mc);
			return;
		}
		keys.sneak(mc.options, false);
		double dx = player.getX() - ball.getX();
		double dz = player.getZ() - ball.getZ();
		double away = Math.hypot(dx, dz);
		if (away >= CLEAR) {
			keys.hold(mc.options, false, false, false, false);
			return;
		}
		if (away < 0.05) {
			// dead under it: any direction clears it, so step backward
			dx = Math.sin(Math.toRadians(player.getYRot()));
			dz = -Math.cos(Math.toRadians(player.getYRot()));
			away = 1;
		}
		keys.moveToward(dx / away * CLEAR, dz / away * CLEAR, player.getYRot(), mc.options);
	}

	/** The ball has gone, one way or the other: let go of everything and line up the next throw. */
	private void endRound(Minecraft mc) {
		keys.release(mc.options);
		ballId = -1;
		thrownAt = 0;
		state = State.THROW;
		delay.schedule(900, 1800);
	}

	/**
	 * The ball in play, or — while none is — a fresh one that has just appeared
	 * over our head after our own throw. Tracking by id from then on keeps
	 * someone else's ball drifting past from being taken up mid-round.
	 */
	private ArmorStand ball(Minecraft mc) {
		if (ballId >= 0) {
			Entity entity = mc.level.getEntity(ballId);
			if (entity instanceof ArmorStand stand && !stand.isRemoved()) {
				return stand;
			}
			return null;
		}
		if (thrownAt == 0) {
			return null;
		}
		LocalPlayer player = mc.player;
		AABB around = player.getBoundingBox().inflate(ADOPT_RADIUS, SCAN_HEIGHT, ADOPT_RADIUS);
		return mc.level.getEntitiesOfClass(ArmorStand.class, around, BeachBall::isBall).stream()
				.min(Comparator.comparingDouble(stand -> stand.distanceToSqr(player)))
				.orElse(null);
	}

	/** Whether the stand wears the beach-ball skull. */
	private static boolean isBall(ArmorStand stand) {
		ResolvableProfile profile = stand.getItemBySlot(EquipmentSlot.HEAD).get(DataComponents.PROFILE);
		if (profile == null || profile.partialProfile() == null) {
			return false;
		}
		for (Property property : profile.partialProfile().properties().get("textures")) {
			try {
				String skin = new String(Base64.getDecoder().decode(property.value()), StandardCharsets.UTF_8);
				if (skin.contains(BALL_TEXTURE)) {
					return true;
				}
			} catch (IllegalArgumentException e) {
				// not a Mojang skin blob; not our ball
			}
		}
		return false;
	}

	/** Hotbar index holding the ball, or -1. The Giant one is a different game. */
	private static int hotbarSlot(Inventory inventory) {
		for (int slot = 0; slot < Inventory.SELECTION_SIZE; slot++) {
			String name = inventory.getItem(slot).getHoverName().getString();
			if (name.contains(ITEM_NAME) && !name.contains("Giant")) {
				return slot;
			}
		}
		return -1;
	}

	@Override
	public String status() {
		return String.format(Locale.ROOT, "%s %d/%d",
				state.name().toLowerCase(Locale.ROOT), bounceCount, bounces.get().intValue());
	}

	@Override
	protected void onToggle() {
		keys.release(Minecraft.getInstance().options);
		delay.clear();
		state = State.THROW;
		ballId = -1;
		bounceCount = 0;
		failedThrows = 0;
		thrownAt = 0;
		gravity = DEFAULT_GRAVITY;
	}
}
