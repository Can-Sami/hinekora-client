package dev.hinekora.feature.fishing;

import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Auto-caster for Hypixel SkyBlock fishing. On a bite Hypixel spawns an armor
 * stand named "!!!" above the bobber (the same signal SkyHanni reads); this
 * watches for it, reels in, and recasts. Only reads entity state already sent
 * to the client and only issues normal use-item actions.
 */
public class AutoFisher extends Feature {
	private static final double MARKER_RANGE = 3.5;
	private static final String BITE_MARKER = "!!!";

	/** Longest SkyBlock wait is ~30s; raise if you fish somewhere slower. */
	private final Setting.Num stallSeconds = numSetting("Stall timeout",
			"Reel in and recast if nothing bites for this long", 40, 10, 90, 5, "s");

	private enum State { WAITING, BITTEN }

	private State state = State.WAITING;
	private int cooldown;
	private int ticksWaiting;
	/** Stays false until the player casts the first line themselves; only then do we take over. */
	private boolean started;

	public AutoFisher() {
		super("AutoFish", "Reels in on the bite marker and recasts", GLFW.GLFW_KEY_O);
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (mc.screen != null || !player.getMainHandItem().is(Items.FISHING_ROD)) {
			return;
		}
		if (cooldown > 0) {
			cooldown--;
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
					ticksWaiting = 0;
					cooldown = between(6, 12);
				} else if (biteMarkerNear(mc, hook)) {
					started = true;
					state = State.BITTEN;
					ticksWaiting = 0;
					// 1 tick (50ms, the tick clock's floor) reaction; 1 in 10 a slower 100-200ms
					cooldown = ThreadLocalRandom.current().nextInt(10) == 0 ? between(2, 4) : 1;
				} else if (started && (hook.getHookedIn() != null || ++ticksWaiting > stallSeconds.get() * 20)) {
					// snagged a mob, or landed somewhere nothing will ever bite: reel in and retry
					useRod(mc);
					ticksWaiting = 0;
					cooldown = between(7, 12);
				} else {
					started = true; // the player's own cast is in the water; take it from here
				}
			}
			case BITTEN -> {
				if (hook != null) {
					useRod(mc); // reel in
				}
				state = State.WAITING;
				cooldown = between(7, 12); // pause before recast (350-600ms)
			}
		}
	}

	@Override
	protected void onToggle() {
		state = State.WAITING;
		cooldown = 0;
		ticksWaiting = 0;
		started = false;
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

	private static int between(int minInclusive, int maxInclusive) {
		return ThreadLocalRandom.current().nextInt(minInclusive, maxInclusive + 1);
	}
}
