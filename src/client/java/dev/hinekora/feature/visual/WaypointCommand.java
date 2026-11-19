package dev.hinekora.feature.visual;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Feature;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;

/**
 * {@code /hwp} — import, export and prune {@link Waypoints}. A Skytils share
 * string is far longer than the 256 characters chat accepts, so the bare
 * {@code /hwp import} reads the clipboard; typing the string only works for
 * tiny sets.
 */
public final class WaypointCommand {
	private WaypointCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
				ClientCommands.literal("hwp")
						.then(ClientCommands.literal("import")
								.executes(ctx -> importText(ctx.getSource(),
										Minecraft.getInstance().keyboardHandler.getClipboard()))
								.then(ClientCommands.argument("data", StringArgumentType.greedyString())
										.executes(ctx -> importText(ctx.getSource(),
												StringArgumentType.getString(ctx, "data")))))
						.then(ClientCommands.literal("export")
								.executes(ctx -> export(ctx.getSource())))
						.then(ClientCommands.literal("list")
								.executes(ctx -> list(ctx.getSource())))
						.then(ClientCommands.literal("remove")
								.then(ClientCommands.argument("category", StringArgumentType.greedyString())
										.executes(ctx -> remove(ctx.getSource(),
												StringArgumentType.getString(ctx, "category")))))
						.then(ClientCommands.literal("clear")
								.executes(ctx -> clear(ctx.getSource())))));
	}

	private static int importText(FabricClientCommandSource source, String text) {
		Waypoints waypoints = waypoints();
		if (text == null || text.isBlank()) {
			return say(source, "copy a Skytils waypoint string first, then /hwp import");
		}
		try {
			int added = waypoints.importString(text);
			return say(source, "imported " + added + " waypoints (" + waypoints.groups().size() + " categories now)");
		} catch (IOException | RuntimeException e) {
			return say(source, "that is not a Skytils waypoint string: " + e.getMessage());
		}
	}

	private static int export(FabricClientCommandSource source) {
		Waypoints waypoints = waypoints();
		try {
			Minecraft.getInstance().keyboardHandler.setClipboard(waypoints.exportString());
			return say(source, "copied " + waypoints.groups().size() + " categories to the clipboard");
		} catch (IOException e) {
			return say(source, "export failed: " + e.getMessage());
		}
	}

	private static int list(FabricClientCommandSource source) {
		Waypoints waypoints = waypoints();
		if (waypoints.groups().isEmpty()) {
			return say(source, "no waypoints — copy a Skytils string and /hwp import");
		}
		StringBuilder line = new StringBuilder("waypoints:");
		waypoints.groups().forEach(group -> line.append(' ').append(group.name())
				.append('[').append(group.island().isEmpty() ? "any" : group.island()).append("](")
				.append(group.waypoints().size()).append(')'));
		return say(source, line.toString());
	}

	private static int remove(FabricClientCommandSource source, String name) {
		return say(source, waypoints().remove(name) ? "removed " + name : "no category called " + name);
	}

	private static int clear(FabricClientCommandSource source) {
		waypoints().clear();
		return say(source, "all waypoints removed");
	}

	private static Waypoints waypoints() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof Waypoints waypoints) {
				return waypoints;
			}
		}
		throw new IllegalStateException("Waypoints feature is not registered");
	}

	private static int say(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("Hinekora ▸ " + message));
		return 1;
	}
}
