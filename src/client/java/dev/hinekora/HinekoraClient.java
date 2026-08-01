package dev.hinekora;

import dev.hinekora.feature.Feature;
import dev.hinekora.feature.fishing.AutoFisher;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

import java.util.List;

public class HinekoraClient implements ClientModInitializer {
	public static final String MOD_ID = "hinekora";
	public static final List<Feature> FEATURES = List.of(new AutoFisher());

	@Override
	public void onInitializeClient() {
		FEATURES.forEach(f -> KeyMappingHelper.registerKeyMapping(f.keybind()));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			for (Feature feature : FEATURES) {
				while (feature.keybind().consumeClick()) {
					feature.toggle(mc);
				}
				if (feature.enabled() && mc.player != null && mc.level != null) {
					feature.tick(mc);
				}
			}
		});
	}
}
