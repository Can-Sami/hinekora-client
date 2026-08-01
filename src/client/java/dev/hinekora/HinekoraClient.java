package dev.hinekora;

import dev.hinekora.feature.Feature;
import dev.hinekora.feature.fishing.AutoFisher;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class HinekoraClient implements ClientModInitializer {
	public static final String MOD_ID = "hinekora";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	public static final List<Feature> FEATURES = List.of(new AutoFisher());

	@Override
	public void onInitializeClient() {
		FEATURES.forEach(f -> KeyMappingHelper.registerKeyMapping(f.keybind()));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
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
