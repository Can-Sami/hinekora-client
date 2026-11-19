package dev.hinekora.mixin.client;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The block being dug and how far along, 0 to 1, for the recorder. */
@Mixin(MultiPlayerGameMode.class)
public interface RecorderGameModeAccessor {
	@Accessor("destroyBlockPos")
	BlockPos hinekora$destroyBlockPos();

	@Accessor("destroyProgress")
	float hinekora$destroyProgress();
}
