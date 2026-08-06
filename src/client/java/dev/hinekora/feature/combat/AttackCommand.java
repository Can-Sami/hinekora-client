package dev.hinekora.feature.combat;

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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;

import java.util.List;

/**
 * {@code /hattack} — edit which mobs {@link AutoAttack} fights. Bare, it takes
 * the name of whatever the crosshair is on, which is the only practical way to
 * learn what a server actually calls a creature; the rest is presets and
 * hand-typed fragments.
 */
public final class AttackCommand {
	private AttackCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
				ClientCommands.literal("hattack")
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
			return say(source, "look at a mob first, or /hattack add <name>");
		}
		Entity entity = hit.getEntity();
		if (Mobs.isRealPlayer(entity)) {
			return say(source, "that is a real player — never a target");
		}
		return toggle(source, Mobs.nameOf(mc, entity));
	}

	private static int toggle(FabricClientCommandSource source, String name) {
		Setting.Names names = names();
		if (names == null) {
			return say(source, "AutoAttack is not loaded");
		}
		boolean added = names.toggle(name);
		return say(source, (added ? "now fighting \"" : "no longer fighting \"") + name.trim()
				+ "\" (" + names.get().size() + " on the list)");
	}

	private static int preset(FabricClientCommandSource source, String preset) {
		Setting.Names names = names();
		List<String> fragments = Presets.mobs(preset);
		if (names == null) {
			return say(source, "AutoAttack is not loaded");
		}
		if (fragments.isEmpty()) {
			return say(source, "no preset called " + preset + " — try: " + String.join(", ", Presets.names()));
		}
		names.get().addAll(fragments);
		return say(source, "added " + preset + ": " + String.join(", ", fragments));
	}

	private static int list(FabricClientCommandSource source) {
		Setting.Names names = names();
		if (names == null || names.get().isEmpty()) {
			return say(source, "no name filter — AutoAttack falls back to any hostile mob");
		}
		return say(source, "fighting: " + String.join(", ", names.get()));
	}

	private static int clear(FabricClientCommandSource source) {
		Setting.Names names = names();
		if (names == null) {
			return say(source, "AutoAttack is not loaded");
		}
		names.get().clear();
		return say(source, "name filter cleared — back to any hostile mob");
	}

	private static Setting.Names names() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof AutoAttack attack) {
				return attack.targetNames();
			}
		}
		return null;
	}

	private static int say(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("Hinekora ▸ " + message));
		return 1;
	}
}
