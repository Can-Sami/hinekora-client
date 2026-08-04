package dev.hinekora;

import com.mojang.blaze3d.platform.InputConstants;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.fishing.AutoFisher;
import dev.hinekora.feature.mining.AutoMiner;
import dev.hinekora.gui.HinekoraScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class HinekoraClient implements ClientModInitializer {
	public static final String MOD_ID = "hinekora";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	public static final List<Feature> FEATURES = List.of(new AutoFisher(), new AutoMiner());
	public static final KeyMapping MENU_KEY = new KeyMapping(
			"key.hinekora.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, KeyMapping.Category.MISC);

	@Override
	public void onInitializeClient() {
		HinekoraConfig.load(FEATURES);
		FEATURES.forEach(f -> KeyMappingHelper.registerKeyMapping(f.keybind()));
		KeyMappingHelper.registerKeyMapping(MENU_KEY);

		// an armed feature must not carry over into the next world or server
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			for (Feature feature : FEATURES) {
				if (feature.enabled()) {
					feature.toggle(client);
				}
			}
		});

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (MENU_KEY.consumeClick()) {
				if (mc.screen == null && mc.player != null) {
					mc.setScreen(new HinekoraScreen(FEATURES));
				}
			}
			for (Feature feature : FEATURES) {
				while (feature.keybind().consumeClick()) {
					feature.toggle(mc);
				}
				if (feature.enabled() && mc.player != null && mc.level != null && mc.gameMode != null) {
					try {
						feature.tick(mc);
					} catch (Exception e) {
						// one broken feature should glitch, not crash the client
						LOGGER.error("Feature {} threw during tick; disabling it", feature.name(), e);
						feature.toggle(mc);
					}
				}
			}
		});
	}
}
