package dev.hinekora.route;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * {@code /hroute} — record and inspect the circuits {@link RouteWalker} replays.
 * Recording is a command rather than a menu because every point is captured by
 * standing where it should be, which is a thing you do in the world, not in a
 * screen.
 */
public final class RouteCommand {
	private RouteCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
				ClientCommands.literal("hroute")
						.then(ClientCommands.literal("add")
								.then(ClientCommands.argument("name", StringArgumentType.word())
										.executes(ctx -> add(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("undo")
								.then(ClientCommands.argument("name", StringArgumentType.word())
										.executes(ctx -> undo(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("clear")
								.then(ClientCommands.argument("name", StringArgumentType.word())
										.executes(ctx -> clear(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("run")
								.then(ClientCommands.argument("name", StringArgumentType.word())
										.executes(ctx -> run(ctx.getSource(),
												StringArgumentType.getString(ctx, "name")))))
						.then(ClientCommands.literal("list")
								.executes(ctx -> list(ctx.getSource())))));
	}

	private static int add(FabricClientCommandSource source, String name) {
		Route route = Route.of(name);
		Vec3 at = source.getPlayer().position();
		route.add(at);
		Route.save();
		return say(source, String.format("%s: point %d at %.1f %.1f %.1f",
				name, route.size(), at.x, at.y, at.z));
	}

	private static int undo(FabricClientCommandSource source, String name) {
		Route route = Route.find(name);
		if (route == null || !route.removeLast()) {
			return say(source, "nothing to undo on " + name);
		}
		Route.save();
		return say(source, name + ": " + route.size() + " points left");
	}

	private static int clear(FabricClientCommandSource source, String name) {
		boolean removed = Route.delete(name);
		Route.save();
		return say(source, removed ? "deleted " + name : "no route called " + name);
	}

	private static int run(FabricClientCommandSource source, String name) {
		Route route = Route.find(name);
		if (route == null || route.size() == 0) {
			return say(source, "no route called " + name);
		}
		RouteRunner.select(name);
		return say(source, "selected " + name + " (" + route.size()
				+ " points) — enable RouteWalk in the menu to start");
	}

	private static int list(FabricClientCommandSource source) {
		if (Route.names().isEmpty()) {
			return say(source, "no routes yet — stand somewhere and /hroute add <name>");
		}
		StringBuilder line = new StringBuilder("routes:");
		Route.names().forEach(name -> line.append(' ')
				.append(name).append('(').append(Route.of(name).size()).append(')'));
		return say(source, line.toString());
	}

	private static int say(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("Hinekora ▸ " + message));
		return 1;
	}
}
