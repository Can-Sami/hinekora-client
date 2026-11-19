package dev.hinekora.mixin.client;

import dev.hinekora.recorder.RecorderHooks;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Physical mouse buttons, wheel and movement, for the recorder. */
@Mixin(MouseHandler.class)
public abstract class RecorderMouseMixin {
	@Shadow
	private double xpos;
	@Shadow
	private double ypos;
	@Shadow
	private boolean ignoreFirstMove;

	@Inject(method = "onButton", at = @At("HEAD"))
	private void hinekora$recordButton(long handle, MouseButtonInfo info, int action, CallbackInfo ci) {
		RecorderHooks.button(info.button(), action);
	}

	@Inject(method = "onScroll", at = @At("HEAD"))
	private void hinekora$recordScroll(long handle, double x, double y, CallbackInfo ci) {
		RecorderHooks.scroll(x, y);
	}

	/** Read before vanilla stores the new position; the first move after a grab is a recentre, not a turn. */
	@Inject(method = "onMove", at = @At("HEAD"))
	private void hinekora$recordMove(long handle, double x, double y, CallbackInfo ci) {
		if (!ignoreFirstMove) {
			RecorderHooks.move(x - xpos, y - ypos);
		}
	}
}
