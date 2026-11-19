package dev.hinekora.mixin.client;

import dev.hinekora.recorder.RecorderHooks;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every physical key event, for the recorder; the macros' key presses never come through here. */
@Mixin(KeyboardHandler.class)
public abstract class RecorderKeyboardMixin {
	@Inject(method = "keyPress", at = @At("HEAD"))
	private void hinekora$recordKey(long handle, int action, KeyEvent event, CallbackInfo ci) {
		RecorderHooks.key(event.key(), action);
	}
}
