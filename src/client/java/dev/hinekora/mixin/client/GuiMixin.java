package dev.hinekora.mixin.client;

import dev.hinekora.feature.fishing.BeachBall;
import net.minecraft.client.gui.Gui;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands every action bar line to {@link BeachBall}. Hooking the setter rather
 * than a packet event catches the text whichever packet carried it and after
 * any other mod has had its say — which is what actually ends up on screen.
 */
@Mixin(Gui.class)
public abstract class GuiMixin {
	@Inject(method = "setOverlayMessage", at = @At("HEAD"))
	private void hinekora$onOverlayMessage(Component message, boolean animateColor, CallbackInfo ci) {
		BeachBall.onActionBar(message);
	}
}
