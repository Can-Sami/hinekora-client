package dev.hinekora.feature.mining;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.hinekora.HinekoraClient;
import dev.hinekora.HinekoraConfig;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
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
 * unrelated vanilla name. {@code /hmine early} tunes that block's early
 * release the same way — while the miner runs, the crosshair is on the block
 * it is digging, so the one that keeps lagging can be fixed without stopping.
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
								.executes(ctx -> clear(ctx.getSource())))
						.then(ClientCommands.literal("early")
								.executes(ctx -> early(ctx.getSource(), null, false))
								.then(ClientCommands.literal("default")
										.executes(ctx -> early(ctx.getSource(), null, true)))
								.then(ClientCommands.argument("ticks", IntegerArgumentType.integer(0))
										.executes(ctx -> early(ctx.getSource(),
												IntegerArgumentType.getInteger(ctx, "ticks"), false))))));
	}

	/** Show, set ({@code ticks}) or reset the early release of the block under the crosshair. */
	private static int early(FabricClientCommandSource source, Integer ticks, boolean reset) {
		Minecraft mc = Minecraft.getInstance();
		AutoMiner miner = miner();
		if (miner == null) {
			return say(source, "AutoMine is not loaded");
		}
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return say(source, "look at a block first");
		}
		Block block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
		Setting.PerBlock setting = miner.earlyReleaseByBlock();
		if (reset) {
			setting.clear(block);
		} else if (ticks != null) {
			setting.put(block, ticks);
		}
		if (reset || ticks != null) {
			HinekoraConfig.save(HinekoraClient.FEATURES);
		}
		String value = setting.fallback.display(setting.effective(block));
		String origin = setting.own(block) == null ? "follows " + setting.fallback.name : "its own";
		String listed = miner.blocks().contains(block) ? "" : "; not on the mining list";
		return say(source, block.getName().getString() + ": early release " + value + " (" + origin + listed + ")");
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
		HinekoraConfig.save(HinekoraClient.FEATURES); // the menu saves on close; a command has no close
		return say(source, (had ? "removed " : "added ") + block.getName().getString()
				+ " (" + miner.blocks().get().size() + " on the list)");
	}

	private static int list(FabricClientCommandSource source) {
		AutoMiner miner = miner();
		if (miner == null || miner.blocks().get().isEmpty()) {
			return say(source, "the mining list is empty — look at a block and /hmine");
		}
		StringBuilder line = new StringBuilder("mining:");
		Setting.PerBlock early = miner.earlyReleaseByBlock();
		miner.blocks().get().forEach(block -> {
			line.append(' ').append(block.getName().getString());
			if (early.own(block) != null) {
				line.append(" [").append(early.fallback.display(early.own(block))).append(']');
			}
			line.append(',');
		});
		line.setLength(line.length() - 1);
		return say(source, line.toString());
	}

	private static int clear(FabricClientCommandSource source) {
		AutoMiner miner = miner();
		if (miner == null) {
			return say(source, "AutoMine is not loaded");
		}
		miner.blocks().get().clear();
		HinekoraConfig.save(HinekoraClient.FEATURES);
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
