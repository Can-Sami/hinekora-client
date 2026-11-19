package dev.hinekora.mixin.client;

import dev.hinekora.recorder.RecorderHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * What the server tells the client about the world, for the recorder: chunks,
 * block changes, crack stages, sounds, particles, pushes and position sets. As in
 * ClientPacketListenerMixin, each handler first runs on the netty thread and
 * re-queues itself; only the main-thread pass is recorded.
 */
@Mixin(ClientPacketListener.class)
public abstract class RecorderPacketMixin {
	@Inject(method = "handleBlockUpdate", at = @At("HEAD"))
	private void hinekora$recordBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.block(packet.getPos(), packet.getBlockState());
		}
	}

	@Inject(method = "handleChunkBlocksUpdate", at = @At("HEAD"))
	private void hinekora$recordSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			packet.runUpdates(RecorderHooks::block);
		}
	}

	/** After the client world has the chunk, so the recorder reads what the game will show. */
	@Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
	private void hinekora$recordChunk(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.chunk(packet.getX(), packet.getZ());
		}
	}

	@Inject(method = "handleBlockDestruction", at = @At("HEAD"))
	private void hinekora$recordBreakStage(ClientboundBlockDestructionPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.breakStage(packet);
		}
	}

	@Inject(method = "handleSoundEvent", at = @At("HEAD"))
	private void hinekora$recordSound(ClientboundSoundPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.sound(packet);
		}
	}

	@Inject(method = "handleSoundEntityEvent", at = @At("HEAD"))
	private void hinekora$recordEntitySound(ClientboundSoundEntityPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.sound(packet);
		}
	}

	@Inject(method = "handleParticleEvent", at = @At("HEAD"))
	private void hinekora$recordParticle(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.particle(packet);
		}
	}

	@Inject(method = "handleSetEntityMotion", at = @At("HEAD"))
	private void hinekora$recordMotion(ClientboundSetEntityMotionPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.motion(packet);
		}
	}

	@Inject(method = "handleMovePlayer", at = @At("HEAD"))
	private void hinekora$beforeTeleport(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.teleporting();
		}
	}

	@Inject(method = "handleMovePlayer", at = @At("TAIL"))
	private void hinekora$recordTeleport(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			RecorderHooks.teleported();
		}
	}
}
