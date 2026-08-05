package dev.hinekora.feature.mining;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Feature;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * {@code /hmine} — put whatever the crosshair is on into {@link AutoMiner}'s
 * filter, or take it out again if it is already there. Editing the list by
 * looking at the block beats finding it in a picker of a thousand entries,
 * especially on a server where the ore you want renders as something with an
 * unrelated vanilla name.
 */
public final class MineCommand {
	private MineCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
				ClientCommands.literal("hmine")
						.executes(ctx -> toggleLookedAt(ctx.getSource()))
						.then(ClientCommands.literal("list")
								.executes(ctx -> list(ctx.getSource())))
						.then(ClientCommands.literal("clear")
								.executes(ctx -> clear(ctx.getSource())))));
	}

	private static int toggleLookedAt(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		AutoMiner miner = miner();
		if (miner == null) {
			return say(source, "AutoMine is not loaded");
		}
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return say(source, "look at a block first");
		}
		Block block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
		if (MinerTargeting.unbreakable(mc, hit.getBlockPos())) {
			return say(source, block.getName().getString() + " can never be broken — not added");
		}
		boolean had = miner.blocks().contains(block);
		miner.blocks().toggle(block);
		return say(source, (had ? "removed " : "added ") + block.getName().getString()
				+ " (" + miner.blocks().get().size() + " on the list)");
	}

	private static int list(FabricClientCommandSource source) {
		AutoMiner miner = miner();
		if (miner == null || miner.blocks().get().isEmpty()) {
			return say(source, "the mining list is empty — look at a block and /hmine");
		}
		StringBuilder line = new StringBuilder("mining:");
		miner.blocks().get().forEach(block -> line.append(' ').append(block.getName().getString()).append(','));
		line.setLength(line.length() - 1);
		return say(source, line.toString());
	}

	private static int clear(FabricClientCommandSource source) {
		AutoMiner miner = miner();
		if (miner == null) {
			return say(source, "AutoMine is not loaded");
		}
		miner.blocks().get().clear();
		return say(source, "mining list cleared");
	}

	private static AutoMiner miner() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof AutoMiner autoMiner) {
				return autoMiner;
			}
		}
		return null;
	}

	private static int say(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("Hinekora ▸ " + message));
		return 1;
	}
}
