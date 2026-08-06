package dev.hinekora.feature.visual;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Mobs;
import dev.hinekora.util.Presets;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.EntityHitResult;

import java.util.List;

/**
 * {@code /hesp} — edit which mobs {@link EntityEsp} picks out by name. Bare, it
 * takes the name of whatever the crosshair is on: on a server that names its
 * mobs instead of typing them, looking at the thing is the only reliable way to
 * find out what it is called.
 */
public final class EspCommand {
	private EspCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
				ClientCommands.literal("hesp")
						.executes(ctx -> toggleLookedAt(ctx.getSource()))
						.then(ClientCommands.literal("add")
								.then(ClientCommands.argument("name", StringArgumentType.greedyString())
										.executes(ctx -> toggle(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("preset")
								.then(ClientCommands.argument("name", StringArgumentType.word())
										.executes(ctx -> preset(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("list")
								.executes(ctx -> list(ctx.getSource())))
						.then(ClientCommands.literal("clear")
								.executes(ctx -> clear(ctx.getSource())))));
	}

	private static int toggleLookedAt(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		if (!(mc.hitResult instanceof EntityHitResult hit)) {
			return say(source, "look at a mob first, or /hesp add <name>");
		}
		return toggle(source, Mobs.nameOf(mc, hit.getEntity()));
	}

	private static int toggle(FabricClientCommandSource source, String name) {
		Setting.Names names = names();
		if (names == null) {
			return say(source, "EntityESP is not loaded");
		}
		boolean added = names.toggle(name);
		return say(source, (added ? "highlighting \"" : "no longer highlighting \"") + name.trim()
				+ "\" (" + names.get().size() + " on the list)");
	}

	private static int preset(FabricClientCommandSource source, String preset) {
		Setting.Names names = names();
		List<String> fragments = Presets.mobs(preset);
		if (names == null) {
			return say(source, "EntityESP is not loaded");
		}
		if (fragments.isEmpty()) {
			return say(source, "no preset called " + preset + " — try: " + String.join(", ", Presets.names()));
		}
		names.get().addAll(fragments);
		return say(source, "highlighting " + preset + ": " + String.join(", ", fragments));
	}

	private static int list(FabricClientCommandSource source) {
		Setting.Names names = names();
		if (names == null || names.get().isEmpty()) {
			return say(source, "no highlight names — ESP is showing whole categories");
		}
		return say(source, "highlighting: " + String.join(", ", names.get()));
	}

	private static int clear(FabricClientCommandSource source) {
		Setting.Names names = names();
		if (names == null) {
			return say(source, "EntityESP is not loaded");
		}
		names.get().clear();
		return say(source, "highlight list cleared");
	}

	private static Setting.Names names() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof EntityEsp esp) {
				return esp.highlight();
			}
		}
		return null;
	}

	private static int say(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("Hinekora ▸ " + message));
		return 1;
	}
}
