package dev.hinekora.mixin.client;

import dev.hinekora.recorder.RecorderHooks;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Container clicks, for the recorder; the one funnel every slot click goes through. */
@Mixin(MultiPlayerGameMode.class)
public abstract class RecorderGameModeMixin {
	@Inject(method = "handleContainerInput", at = @At("HEAD"))
	private void hinekora$recordClick(int containerId, int slot, int button, ContainerInput input, Player player,
			CallbackInfo ci) {
		RecorderHooks.click(containerId, slot, button, input.name());
	}
}
