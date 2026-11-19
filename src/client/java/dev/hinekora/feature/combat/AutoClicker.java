package dev.hinekora.feature.combat;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Holds a click for you at a chosen rate. The interval is redrawn from a range
 * after every click rather than being a fixed period, because a perfectly
 * constant CPS is the single easiest autoclicker tell there is — real hands
 * scatter by tens of milliseconds and never repeat an interval exactly.
 *
 * <p>Two more things keep it from looking mechanical: it can be told to only
 * attack when an entity is actually under the crosshair (a player who swings at
 * empty air at exactly 10 CPS is advertising), and to wait out the vanilla
 * attack cooldown, which also stops it throwing away most of its own damage.
 *
 * <p>Clicks go through {@code mc.gameMode} directly rather than through
 * {@code Options.keyAttack}: {@link net.minecraft.client.KeyMapping#setDown}
 * only sets the held flag, while the vanilla click path is driven by
 * {@code consumeClick()}, whose counter is only ever bumped by real input.
 */
public class AutoClicker extends Feature {
	/** Spread around the nominal interval, in milliseconds, each way. */
	private static final long JITTER_MS = 30;

	private final Setting.Num cps = numSetting("CPS",
			"Clicks per second, before jitter", 8, 4, 16, 0.5, "cps");
	private final Setting.Bool rightClick = boolSetting("Right click",
			"Use/right-click instead of attacking", false);
	private final Setting.Bool onlyOnTarget = boolSetting("Only on target",
			"Only attack when an entity is under the crosshair", true);
	private final Setting.Bool respectCooldown = boolSetting("Respect cooldown",
			"Only attack at full attack strength", true);

	private final Timing nextClick = new Timing();

	public AutoClicker() {
		super("AutoClick", Category.COMBAT, "Clicks at a jittered rate while enabled", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		// vanilla refuses to click while eating or drawing a bow; don't outdo it
		if (mc.gui.screen() != null || player.isHandsBusy() || !nextClick.ready()) {
			return;
		}
		if (!(rightClick.get() ? use(mc, player) : attack(mc, player))) {
			return; // gated this tick; retry next tick rather than burning the interval
		}
		long interval = Math.round(1000 / cps.get());
		nextClick.schedule(Math.max(1, interval - JITTER_MS), interval + JITTER_MS);
	}

	@Override
	protected void onToggle() {
		nextClick.clear();
	}

	/** True if a click was actually issued. */
	private boolean attack(Minecraft mc, LocalPlayer player) {
		if (respectCooldown.get() && player.getAttackStrengthScale(0f) < 1.0f) {
			return false;
		}
		if (mc.hitResult instanceof EntityHitResult hit) {
			mc.gameMode.attack(player, hit.getEntity());
			player.swing(InteractionHand.MAIN_HAND);
			return true;
		}
		if (onlyOnTarget.get()) {
			return false;
		}
		// ponytail: swing only, no startDestroyBlock — digging is AutoMine's job, and a
		// clicker that mines whatever you glance at is a griefing accident waiting to happen
		player.resetAttackStrengthTicker();
		player.swing(InteractionHand.MAIN_HAND);
		return true;
	}

	private boolean use(Minecraft mc, LocalPlayer player) {
		InteractionResult result = useOnCrosshair(mc, player);
		if (!result.consumesAction() && !player.getMainHandItem().isEmpty()) {
			// vanilla falls through to plain item use when the target refuses the interaction
			result = mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
		}
		if (result.consumesAction()) {
			player.swing(InteractionHand.MAIN_HAND);
		}
		return true;
	}

	private static InteractionResult useOnCrosshair(Minecraft mc, LocalPlayer player) {
		if (mc.hitResult instanceof EntityHitResult hit) {
			return mc.gameMode.interact(player, hit.getEntity(), hit, InteractionHand.MAIN_HAND);
		}
		// a MISS is still a BlockHitResult, so the type check has to carry the decision
		if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
			return mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
		}
		return InteractionResult.PASS;
	}
}
