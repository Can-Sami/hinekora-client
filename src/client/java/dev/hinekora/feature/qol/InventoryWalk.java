package dev.hinekora.feature.qol;

import com.mojang.blaze3d.platform.Window;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Keys;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.lwjgl.glfw.GLFW;

/**
 * Keeps the player walking while a container GUI is open. Opening any screen
 * makes vanilla call {@link KeyMapping#releaseAll()}, so every movement bind
 * unlatches and the player stops dead the moment a chest pops up. This reads
 * the physical GLFW state of the vanilla movement binds each tick and holds
 * the matching KeyMappings down for as long as a container is on screen, so
 * what the server sees is a player who simply never stopped walking.
 *
 * <p>V5's version additionally dropped every key around each container-click
 * packet, so movement and an item move never left the client in the same
 * instant. We have no packet-send hook here, so that masking is omitted; if a
 * send hook ever lands, that is where it goes.
 */
public class InventoryWalk extends Feature {
	private final Setting.Bool includeJump = boolSetting("Include jump",
			"Also hold jump, so you can keep hopping with a container open", true);
	private final Setting.Bool includeSprint = boolSetting("Include sprint",
			"Also hold sprint, so you keep running rather than dropping to a walk", true);

	private final Keys keys = new Keys();

	public InventoryWalk() {
		super("InventoryWalk", Category.QOL,
				"Keeps moving while a container GUI is open", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public void tick(Minecraft mc) {
		// chat and the hinekora menu are not container screens, so they fall through to idle
		if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen)
				|| screen.getFocused() instanceof EditBox) {
			stop(mc);
			return;
		}

		Window window = mc.getWindow();
		Options options = mc.options;
		keys.hold(options,
				Keys.physicallyDown(window, options.keyUp),
				Keys.physicallyDown(window, options.keyDown),
				Keys.physicallyDown(window, options.keyRight),
				Keys.physicallyDown(window, options.keyLeft));
		if (includeSprint.get()) {
			keys.sprint(options, Keys.physicallyDown(window, options.keySprint));
		}
		if (includeJump.get()) {
			// Keys has no jump hold of its own, but its release() clears keyJump
			// too, and hold() above has already marked us as holding
			options.keyJump.setDown(Keys.physicallyDown(window, options.keyJump));
		}
	}

	@Override
	protected void onToggle() {
		stop(Minecraft.getInstance());
	}

	/**
	 * Let go of everything we pressed, then hand back whatever the player is
	 * still physically holding. Vanilla re-latches held keys after the mouse is
	 * re-grabbed only off macOS ({@code InputQuirks
	 * .RESTORE_KEY_STATE_AFTER_MOUSE_GRAB}), and our tick can land either side of
	 * that; without the hand-back, closing a chest mid-stride leaves the player
	 * frozen until they release W and press it again.
	 */
	private void stop(Minecraft mc) {
		if (!keys.holding()) {
			return; // the keys are the player's own; touching them would freeze them
		}
		Options options = mc.options;
		keys.release(options);
		if (mc.gui.screen() != null) {
			return; // some other screen has focus, where vanilla wants movement released
		}

		Window window = mc.getWindow();
		for (KeyMapping mapping : new KeyMapping[] {
				options.keyUp, options.keyDown, options.keyLeft, options.keyRight,
				options.keySprint, options.keyJump }) {
			if (Keys.physicallyDown(window, mapping)) {
				mapping.setDown(true);
			}
		}
	}
}
