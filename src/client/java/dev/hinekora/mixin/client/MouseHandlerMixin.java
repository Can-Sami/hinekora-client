package dev.hinekora.mixin.client;

import dev.hinekora.feature.qol.InputLock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Puts back the view angles the mouse just moved, when {@link InputLock} says the
 * view is held.
 *
 * <p>Restoring around the turn rather than cancelling it keeps the rest of what
 * the method does — the smoothing state it advances, the accumulators it drains
 * — running exactly as vanilla does, so turning the lock off leaves the mouse
 * behaving normally instead of jumping on the first movement afterwards.
 *
 * <p>The previous-tick angles are put back too: vanilla moves those alongside
 * the live ones, and the camera interpolates between the pair, so leaving them
 * moved would show as a wobble on a view that is supposed to be nailed down.
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
	@Unique
	private float hinekora$yRot;
	@Unique
	private float hinekora$xRot;
	@Unique
	private float hinekora$yRotO;
	@Unique
	private float hinekora$xRotO;
	@Unique
	private boolean hinekora$held;

	@Inject(method = "turnPlayer", at = @At("HEAD"))
	private void hinekora$beforeTurn(double sensitivity, CallbackInfo ci) {
		LocalPlayer player = Minecraft.getInstance().player;
		hinekora$held = player != null && InputLock.holding();
		if (hinekora$held) {
			hinekora$yRot = player.getYRot();
			hinekora$xRot = player.getXRot();
			hinekora$yRotO = player.yRotO;
			hinekora$xRotO = player.xRotO;
		}
	}

	// RETURN rather than TAIL: the same single exit today, but it stays correct if
	// a later version grows an early one, which TAIL would miss and leave the
	// snapshot armed into the next call
	@Inject(method = "turnPlayer", at = @At("RETURN"))
	private void hinekora$afterTurn(double sensitivity, CallbackInfo ci) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (hinekora$held && player != null) {
			player.setYRot(hinekora$yRot);
			player.setXRot(hinekora$xRot);
			player.yRotO = hinekora$yRotO;
			player.xRotO = hinekora$xRotO;
		}
		hinekora$held = false;
	}
}
