package dev.hinekora.mixin.client;

import dev.hinekora.feature.mining.BlockSkips;
import dev.hinekora.feature.mining.ChestAura;
import dev.hinekora.feature.mining.HollowsFinder;
import dev.hinekora.route.NativePath;
import dev.hinekora.safety.Watchdog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Locale;

/**
 * Feeds the {@link Watchdog} the packet-level signals a staff check produces,
 * and {@link BlockSkips} the server's block changes before the client world has
 * them. Every handler here runs first on the netty thread, where it re-queues
 * onto the main thread and throws; the isSameThread guards keep all of our work
 * — including touching our own fields — on the main thread, where reading
 * player state is safe and there is no cross-thread race.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
	@Unique
	private Vec3 hinekora$prePos;
	@Unique
	private float hinekora$preYaw;
	@Unique
	private float hinekora$prePitch;

	@Inject(method = "handleMovePlayer", at = @At("HEAD"))
	private void hinekora$beforeMovePlayer(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.isSameThread()) {
			return; // netty pass: never touch our fields, the main-thread pass owns them
		}
		if (mc.player == null) {
			hinekora$prePos = null;
			return;
		}
		hinekora$prePos = mc.player.position();
		hinekora$preYaw = mc.player.getYRot();
		hinekora$prePitch = mc.player.getXRot();
	}

	@Inject(method = "handleMovePlayer", at = @At("TAIL"))
	private void hinekora$afterMovePlayer(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		if (hinekora$prePos == null || mc.player == null) {
			return;
		}
		Vec3 pre = hinekora$prePos;
		hinekora$prePos = null;

		// vanilla skips applying the packet entirely while riding, so player state
		// shows no change; a position packet arriving at all is the anomaly there
		if (mc.player.isPassenger()) {
			Watchdog.signal("moved by the server while riding");
			return;
		}

		Vec3 post = mc.player.position();
		double moved = post.distanceTo(pre);
		double yawDelta = Math.abs(Mth.wrapDegrees(mc.player.getYRot() - hinekora$preYaw));
		double pitchDelta = Math.abs(mc.player.getXRot() - hinekora$prePitch);

		// position packets only arrive on teleports and corrections, never normal movement
		if (moved >= 2) {
			// a lag correction snaps back to somewhere we just stood, and the player's own
			// travel item lands them along the line they were pointing at; a check does neither
			if (!Watchdog.isRebound(post)
					&& !Watchdog.isSelfTeleport(pre, post, hinekora$preYaw, hinekora$prePitch)) {
				Watchdog.signal(String.format(Locale.ROOT, "teleported %.1f blocks", moved));
			}
		} else if (moved < 0.05 && (yawDelta > 3 || pitchDelta > 3)) {
			// a correction echoes back the rotation we ourselves sent a moment ago, which
			// looks like a forced turn whenever our own controller is mid-rotation
			if (!Watchdog.isRotationEcho(mc.player.getYRot(), mc.player.getXRot())) {
				Watchdog.signal("camera rotated by the server");
			}
		}
	}

	@Inject(method = "handleSetHeldSlot", at = @At("HEAD"))
	private void hinekora$onSetHeldSlot(ClientboundSetHeldSlotPacket packet, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		// vanilla ignores out-of-range slots outright, so those change nothing to react to
		if (mc.isSameThread() && mc.player != null
				&& Inventory.isHotbarSlot(packet.slot())
				&& packet.slot() != mc.player.getInventory().getSelectedSlot()) {
			Watchdog.signal("hotbar slot changed by the server");
		}
	}

	@Inject(method = "handleSetEntityMotion", at = @At("TAIL"))
	private void hinekora$onSetEntityMotion(ClientboundSetEntityMotionPacket packet, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || packet.id() != mc.player.getId()) {
			return;
		}
		// hurtTime > 0 means ordinary knockback from damage, not a staff shove
		if (mc.player.hurtTime == 0 && packet.movement().length() >= 0.4) {
			Watchdog.signal("shoved by the server");
		}
	}

	@Inject(method = "handleSetHealth", at = @At("HEAD"))
	private void hinekora$onSetHealth(ClientboundSetHealthPacket packet, CallbackInfo ci) {
		// SkyBlock respawns instantly, so the death is often never visible in tick state;
		// grace here or every death reads as a teleport check
		if (packet.getHealth() <= 0 && Minecraft.getInstance().isSameThread()) {
			Watchdog.grace();
		}
	}

	@Inject(method = "handleRespawn", at = @At("HEAD"))
	private void hinekora$onRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			Watchdog.grace();
		}
	}

	/**
	 * Every packet the native pathfinder's voxel mirror cares about — chunk loads
	 * and block changes — handed over before the client world applies them. It
	 * plans against its own copy, so a copy that misses an update plans through
	 * terrain that is not there any more.
	 */
	@Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
	private void hinekora$onChunk(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			NativePath.onPacket(packet);
			HollowsFinder.onChunk(packet);
		}
	}

	/** Positioned sounds; the lair's dragon gives its place away with every wing flap, a chest lock with its click. */
	@Inject(method = "handleSoundEvent", at = @At("HEAD"))
	private void hinekora$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			HollowsFinder.onSound(packet);
			ChestAura.onSound(packet);
		}
	}

	/** Particles; a treasure chest's lock is marked by one. */
	@Inject(method = "handleParticleEvent", at = @At("HEAD"))
	private void hinekora$onParticle(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			ChestAura.onParticle(packet);
		}
	}

	/**
	 * Single-block changes: the packet Skyblock's ore regeneration arrives on.
	 * Read at HEAD, ahead of the world write vanilla may defer behind a pending
	 * break prediction — the deferral is what makes reading the client world
	 * too late for the one position the miner cares about.
	 */
	@Inject(method = "handleBlockUpdate", at = @At("HEAD"))
	private void hinekora$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			BlockSkips.serverUpdate(packet.getPos(), packet.getBlockState());
			ChestAura.onBlockUpdate(packet.getPos(), packet.getBlockState());
			NativePath.onPacket(packet);
		}
	}

	/** The same changes batched per section, which is how a collapsing vein arrives. */
	@Inject(method = "handleChunkBlocksUpdate", at = @At("HEAD"))
	private void hinekora$onSectionBlocksUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
		if (Minecraft.getInstance().isSameThread()) {
			packet.runUpdates(BlockSkips::serverUpdate);
			NativePath.onPacket(packet);
		}
	}
}
