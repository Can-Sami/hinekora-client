package dev.hinekora.feature.fishing;

import com.mojang.authlib.properties.Property;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.safety.Alert;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Timing;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plays the Year of the Seal Bouncy Beach Ball for Fishy Treats. Throws the
 * ball, sneak-walks to stay under it so it bounces off the head, and once the
 * treat cap is reached (40 bounces; nothing past it pays) steps aside to let
 * it drop, then throws the next one. The camera is never touched: the ball is
 * chased with the movement keys relative to wherever the player already looks.
 *
 * <p>The ball is the armor stand Hypixel dresses in the beach-ball skull, the
 * same texture SkyHanni's catch helper keys on. The bounce count is Hypixel's
 * own, read off the "Bounces: N" line it keeps on the action bar — guessing it
 * from the ball's motion over-counts on interpolation jitter and stopped rounds
 * short. Where the ball will come down is its current spot carried along its
 * horizontal drift for the ticks it still has in the air, from its measured
 * speed and pull.
 */
public class BeachBall extends Feature {
	/** Skin hash inside the ball skull's profile; the one thing that tells it from any other stand. */
	private static final String BALL_TEXTURE = "2adf9d71367cd6e505fb48caaa5acdcdff2a09f66c488daf04d045ee0bf528e1";
	private static final String ITEM_NAME = "Bouncy Beach Ball";
	private static final Logger LOGGER = LoggerFactory.getLogger("hinekora");
	private static final Pattern BOUNCES_LINE = Pattern.compile("Bounces:?\\s*(\\d+)");
	/** A fresh ball starts above the thrower's head; anything further off is someone else's. */
	private static final double ADOPT_RADIUS = 3;
	private static final double SCAN_HEIGHT = 30;
	/** Under the ball to within this, horizontally, counts as there. */
	private static final double UNDER = 0.2;
	/** Pull per tick² assumed until the ball has been watched long enough to measure it. */
	private static final double DEFAULT_GRAVITY = 0.04;
	/** Never chase further than this from where the ball was thrown. */
	private static final double LEASH = 8;
	/** Once this far to the side the ball cannot land on us; stop backing off. */
	private static final double CLEAR = 2;
	private static final long BALL_APPEAR_MS = 3000;
	private static final long ROUND_TIMEOUT_MS = 15_000;
	/** Longer than any round to the cap takes; past it the counter is not being read, so drop the ball. */
	private static final long TRACK_TIMEOUT_MS = 90_000;
	private static final int MAX_FAILED_THROWS = 3;

	/** The count Hypixel last put on the action bar, and when. Written on the main thread by the Gui hook. */
	private static int shownBounces;
	private static long shownAt;

	private final Setting.Num bounces = numSetting("Bounces",
			"Let the ball drop after this many; treats cap at 40", 40, 1, 200, 1, "");
	private final Setting.Num spread = numSetting("Spread",
			"Vary the stop point by up to this many bounces either way, picked fresh each ball", 2, 0, 10, 1, "±");
	private final Setting.Num reactionMs = numSetting("Reaction",
			"Stand still about this long after each bounce before moving under the ball again", 150, 0, 600, 10, "ms");
	private final Setting.Bool sneak = boolSetting("Sneak",
			"Hold sneak while chasing the ball", true);

	private enum State { THROW, TRACK, MISS }

	private State state = State.THROW;
	private final Keys keys = new Keys();
	private final Timing delay = new Timing();
	private final Timing reaction = new Timing();
	/** Entity id of the ball in play, or -1. */
	private int ballId = -1;
	private int bounceCount;
	/** Bounces to stop at this round: the setting, spread applied. */
	private int target;
	private long adoptedAt;
	private int failedThrows;
	private long thrownAt;
	private long missingSince;
	private double throwX;
	private double throwZ;
	/** Ball motion from the last tick: vertical speed and whether it was going up. */
	private double lastVy;
	private boolean rising;
	private double gravity = DEFAULT_GRAVITY;

	public BeachBall() {
		super("BeachBall", Category.FISHING, "Bounces the Bouncy Beach Ball to the treat cap, on a loop",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	/** The last count line logged, so each new one is written once. */
	private static String lastLogged = "";

	/**
	 * Every action bar line, from the Gui mixin; the count lives there, not in
	 * chat. Hypixel's text still carries legacy § colour codes inside the string,
	 * which getString() keeps, so they are stripped before the digits are read.
	 */
	public static void onActionBar(Component message) {
		String text = ChatFormatting.stripFormatting(message.getString());
		if (text == null || !text.contains("ounce")) {
			return;
		}
		if (!text.equals(lastLogged)) {
			LOGGER.info("BeachBall action bar: {}", message.getString());
			lastLogged = text;
		}
		Matcher matcher = BOUNCES_LINE.matcher(text);
		if (matcher.find()) {
			shownBounces = Integer.parseInt(matcher.group(1));
			shownAt = System.currentTimeMillis();
		}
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
			adoptedAt = System.currentTimeMillis();
			bounceCount = 0;
			int wobble = spread.get().intValue();
			target = Math.max(1, bounces.get().intValue() + (int) Timing.random(-wobble, wobble));
			lastVy = 0;
			rising = true;
			reaction.clear();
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
		if (rising && vy < 0) {
			// free flight from up to down is where the pull shows cleanly; settle on it
			gravity = Mth.lerp(0.2, gravity, Mth.clamp(lastVy - vy, 0.005, 0.15));
		}
		rising = vy > 0;
		lastVy = vy;

		// only a count put up since this ball went up is this ball's; the last
		// round's final line can linger on the bar for a moment
		if (shownAt > adoptedAt && shownBounces > bounceCount) {
			bounceCount = shownBounces;
			long pause = Math.round(reactionMs.get());
			reaction.schedule(pause * 6 / 10, pause * 14 / 10);
		}
		if (bounceCount >= target) {
			missingSince = System.currentTimeMillis();
			state = State.MISS;
			return;
		}
		if (System.currentTimeMillis() - adoptedAt > TRACK_TIMEOUT_MS) {
			Alert.soft(mc, "BeachBall: no bounce count seen on the action bar; dropping this ball");
			missingSince = System.currentTimeMillis();
			state = State.MISS;
			return;
		}
		keys.sneak(mc.options, sneak.get());
		if (Math.hypot(player.getX() - throwX, player.getZ() - throwZ) > LEASH) {
			keys.hold(mc.options, false, false, false, false); // wandered too far; let this one go
			return;
		}
		if (!reaction.ready()) {
			keys.hold(mc.options, false, false, false, false); // a person takes a beat after a hit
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
				state.name().toLowerCase(Locale.ROOT), bounceCount, state == State.THROW ? bounces.get().intValue() : target);
	}

	@Override
	protected void onToggle() {
		keys.release(Minecraft.getInstance().options);
		delay.clear();
		reaction.clear();
		state = State.THROW;
		ballId = -1;
		bounceCount = 0;
		failedThrows = 0;
		thrownAt = 0;
		gravity = DEFAULT_GRAVITY;
	}
}
