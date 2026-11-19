package dev.hinekora.mixin.client;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The client's own dig progress on the block it is breaking, 0 to 1. Written so
 * the miner can push a dig over its finish line when it leaves a block early —
 * see AutoMiner's early release.
 */
@Mixin(MultiPlayerGameMode.class)
public interface MultiPlayerGameModeAccessor {
	@Accessor("destroyProgress")
	void hinekora$setDestroyProgress(float progress);
}
