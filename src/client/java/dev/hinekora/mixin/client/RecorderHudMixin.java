package dev.hinekora.mixin.client;

import dev.hinekora.recorder.RecorderHooks;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Action bar, title and subtitle text as it reaches the screen, for the recorder. */
@Mixin(Hud.class)
public abstract class RecorderHudMixin {
	@Inject(method = "setOverlayMessage", at = @At("HEAD"))
	private void hinekora$recordActionBar(Component message, boolean animateColor, CallbackInfo ci) {
		RecorderHooks.actionBar(message);
	}

	@Inject(method = "setTitle", at = @At("HEAD"))
	private void hinekora$recordTitle(Component title, CallbackInfo ci) {
		RecorderHooks.title(title);
	}

	@Inject(method = "setSubtitle", at = @At("HEAD"))
	private void hinekora$recordSubtitle(Component subtitle, CallbackInfo ci) {
		RecorderHooks.subtitle(subtitle);
	}
}
