package dev.hinekora.feature;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * A toggleable client-side feature. Subclasses implement per-tick behavior;
 * keybind registration and toggle feedback are handled here and in HinekoraClient.
 */
public abstract class Feature {
	private final String name;
	private final KeyMapping keybind;
	private boolean enabled;

	protected Feature(String name, int defaultKey) {
		this.name = name;
		// ponytail: vanilla MISC category; make a custom "Hinekora" category once there are enough features
		this.keybind = new KeyMapping(
				"key.hinekora." + name.toLowerCase().replace(' ', '_'),
				InputConstants.Type.KEYSYM,
				defaultKey,
				KeyMapping.Category.MISC);
	}

	public String name() {
		return name;
	}

	public KeyMapping keybind() {
		return keybind;
	}

	public boolean enabled() {
		return enabled;
	}

	public void toggle(Minecraft mc) {
		enabled = !enabled;
		onToggle();
		if (mc.player != null) {
			mc.player.sendOverlayMessage(
					Component.literal("Hinekora ▸ " + name + (enabled ? " ON" : " OFF")));
		}
	}

	/** Called every client tick while enabled; mc.player, mc.level and mc.gameMode are non-null. */
	public abstract void tick(Minecraft mc);

	/** Reset internal state when toggled. */
	protected void onToggle() {
	}
}
