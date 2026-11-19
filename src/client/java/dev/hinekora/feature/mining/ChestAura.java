package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Targets;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Lockpicks Crystal Hollows treasure chests. Hypixel's mechanic, as
 * Skyblocker's chest highlighter and May2Beez's Powder Chest macro read it:
 * "You uncovered a treasure chest!" and a chest block appears within a few
 * blocks; a single crit particle marks the lock; hitting the chest while
 * looking at that spot picks the lock (an orb sound), hitting anywhere else
 * resets it (a villager's "no"); "CHEST LOCKPICKED" ends it. The server works
 * the spot out from where the player is looking, so the camera really has to
 * turn there: this aims with the shared rotation engine and clicks the way the
 * miner does. Other view-driving features yield while a chest is being worked.
 * At max level there is no lock: the chest opens on one right-click, so that
 * mode only faces the chest and uses it. Chests are remembered whether or not
 * this is on, so a batch can be stacked up first and opened together later.
 */
public class ChestAura extends Feature {
	private static final String SPAWN_LINE = "You uncovered a treasure chest!";
	private static final String DONE_LINE = "CHEST LOCKPICKED";
	/** A chest further away than this when it appears is someone else's (Skyblocker). */
	private static final double SPAWN_RANGE = 10;
	/** How close to a chest's centre its lock particle sits (Skyblocker). */
	private static final double LOCK_RANGE = 0.8;
	/** The lock particle is re-sent while the lock stands; one older than this is gone. */
	private static final long LOCK_TTL_MS = 500;
	/** The crosshair must land this close to the lock before a click; a miss resets the chest. */
	private static final double HIT_TOLERANCE = 0.12;
	/** Re-aim only when the target moved by more than this; every start restarts the flick curve. */
	private static final double REAIM = 0.05;
	private static final long CLICK_MIN_MS = 140;
	private static final long CLICK_MAX_MS = 320;
	/** Between right-clicks at max level; a chest still standing after one gets another, as a person would. */
	private static final long OPEN_MIN_MS = 500;
	private static final long OPEN_MAX_MS = 900;

	/** The one instance, for the packet and chat hooks. */
	private static ChestAura instance;

	private final Setting.Bool maxLevel = boolSetting("Max level",
			"At max level a chest opens on one right-click: just face it and use it, no lock to pick", false);
	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns to the lock", 400, 180, 540, 20, "°/s");
	private final Rotations rotations = new Rotations(() -> rotationSpeed.get());
	private final Timing delay = new Timing();

	private Object level;
	/** Spawn messages seen whose chest block has not appeared yet. */
	private int waiting;
	private final Set<BlockPos> chests = new LinkedHashSet<>();
	private BlockPos target;
	private Vec3 lock;
	private long lockAt;
	private Vec3 aim;
	private int picked;

	public ChestAura() {
		super("ChestAura", Category.MINING, "Lockpick Crystal Hollows treasure chests that spawn next to you",
				GLFW.GLFW_KEY_UNKNOWN);
		instance = this;
	}

	@Override
	public boolean drivesView() {
		return target != null;
	}

	@Override
	public String status() {
		if (target != null) {
			return maxLevel.get() ? "opening" : "lockpicking, " + picked + " picked";
		}
		return chests.isEmpty() ? "" : chests.size() + " out of reach";
	}

	@Override
	protected void onToggle() {
		Minecraft mc = Minecraft.getInstance();
		sync(mc);
		drop();
		if (enabled()) {
			scan(mc);
		}
	}

	@Override
	public void tick(Minecraft mc) {
		sync(mc);
		LocalPlayer player = mc.player;
		target = mc.gui.screen() == null ? pick(mc, player) : null;
		if (target == null) {
			rotations.stop();
			aim = null;
			return;
		}
		if (maxLevel.get()) {
			open(mc, player);
			return;
		}
		boolean lockKnown = lock != null && System.currentTimeMillis() - lockAt <= LOCK_TTL_MS;
		aimAt(lockKnown ? lock : Vec3.atCenterOf(target)); // face the chest until its lock shows
		if (!lockKnown || !rotations.done(player) || !delay.ready()) {
			return;
		}
		if (mc.hitResult instanceof BlockHitResult hit && hit.getBlockPos().equals(target)
				&& hit.getLocation().closerThan(lock, HIT_TOLERANCE)) {
			// one tap: vanilla's continueAttack aborts the dig next tick, as after a real click
			mc.gameMode.startDestroyBlock(target, hit.getDirection());
			player.swing(InteractionHand.MAIN_HAND);
			delay.schedule(CLICK_MIN_MS, CLICK_MAX_MS);
		}
	}

	/** Max level: use the chest once the crosshair is on it. The block going away is what says it opened. */
	private void open(Minecraft mc, LocalPlayer player) {
		aimAt(Vec3.atCenterOf(target));
		// no settling on the centre first: any face point opens it, and at tick end
		// hitResult is from the same view this tick's movement packet carried
		if (delay.ready() && mc.hitResult instanceof BlockHitResult hit && hit.getBlockPos().equals(target)) {
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
			player.swing(InteractionHand.MAIN_HAND);
			delay.schedule(OPEN_MIN_MS, OPEN_MAX_MS);
		}
	}

	/** Re-aim only when the point moved; every start restarts the flick curve. */
	private void aimAt(Vec3 point) {
		if (aim == null || aim.distanceTo(point) > REAIM) {
			aim = point;
			rotations.start(point);
		}
	}

	/** Every chat line, from the chat mixin; recorded even while off. */
	public static void onChat(Component message) {
		ChestAura self = instance;
		if (self == null) {
			return;
		}
		self.sync(Minecraft.getInstance());
		String line = message.getString();
		if (line.contains(SPAWN_LINE)) {
			self.waiting++;
		} else if (line.contains(DONE_LINE)) {
			self.chests.remove(self.target);
			self.drop();
		}
	}

	/** Every single-block change the server sends, on the main thread; recorded even while off. */
	public static void onBlockUpdate(BlockPos pos, BlockState state) {
		ChestAura self = instance;
		Minecraft mc = Minecraft.getInstance();
		if (self == null || mc.player == null) {
			return;
		}
		self.sync(mc);
		if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) {
			if (self.waiting > 0 && pos.distToCenterSqr(mc.player.position()) <= SPAWN_RANGE * SPAWN_RANGE) {
				self.chests.add(pos.immutable());
				self.waiting--;
			}
		} else if (state.isAir() && self.chests.remove(pos) && pos.equals(self.target)) {
			self.drop();
		}
	}

	/** Every particle the server sends, on the main thread. */
	public static void onParticle(ClientboundLevelParticlesPacket packet) {
		ChestAura self = instance;
		if (self == null || !self.enabled() || self.target == null) {
			return;
		}
		// the lock is one crit particle with no spread and no motion (May2Beez)
		if (packet.getParticle().getType() != ParticleTypes.CRIT || packet.getCount() != 1
				|| packet.getMaxSpeed() != 0) {
			return;
		}
		Vec3 at = new Vec3(packet.getX(), packet.getY(), packet.getZ());
		if (at.closerThan(Vec3.atCenterOf(self.target), LOCK_RANGE)) {
			self.lock = at;
			self.lockAt = System.currentTimeMillis();
		}
	}

	/** Every sound the server plays, on the main thread. */
	public static void onSound(ClientboundSoundPacket packet) {
		ChestAura self = instance;
		if (self == null || !self.enabled() || self.target == null) {
			return;
		}
		Identifier sound = packet.getSound().value().location();
		if (sound.equals(SoundEvents.EXPERIENCE_ORB_PICKUP.location()) && packet.getPitch() == 1) {
			self.picked++;
			self.lock = null; // the next lock's particle names the next spot
		} else if (sound.equals(SoundEvents.VILLAGER_NO.location())) {
			self.lock = null; // a miss; wait for the particle again rather than trust a stale spot
		}
	}

	/**
	 * The chest to work: the current one while it still stands in reach and in
	 * sight, else the reachable, visible one nearest the crosshair. Where you look
	 * picks, not what happens to be closest; and a target is kept so the turn
	 * towards it cannot hand the pick to whatever the camera sweeps past on the way.
	 * A chest behind a block is left alone until mining opens the way to it.
	 */
	private BlockPos pick(Minecraft mc, LocalPlayer player) {
		Vec3 eye = player.getEyePosition();
		if (target != null && chests.contains(target) && workable(mc, player, eye, target)) {
			return target;
		}
		Vec3 look = player.getLookAngle();
		return chests.stream()
				.filter(pos -> workable(mc, player, eye, pos))
				.max(Comparator.comparingDouble(pos -> look.dot(Vec3.atCenterOf(pos).subtract(eye).normalize())))
				.orElse(null);
	}

	/** In reach, and the ray to its centre (where the aim goes) lands on the chest itself. */
	private static boolean workable(Minecraft mc, LocalPlayer player, Vec3 eye, BlockPos pos) {
		return player.isWithinBlockInteractionRange(pos, 0) && Targets.canSee(mc, eye, Vec3.atCenterOf(pos), pos);
	}

	/** Forget a previous world's chests. The hooks run whether or not this is on, so they call it too. */
	private void sync(Minecraft mc) {
		if (mc.level != level) {
			level = mc.level;
			reset();
		}
	}

	/** Chests already standing around the player, for the ones that appeared before this was switched on. */
	private void scan(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			return;
		}
		int r = (int) SPAWN_RANGE;
		BlockPos centre = mc.player.blockPosition();
		for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-r, -r, -r), centre.offset(r, r, r))) {
			BlockState state = mc.level.getBlockState(pos);
			if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) {
				chests.add(pos.immutable());
			}
		}
	}

	private void drop() {
		target = null;
		lock = null;
		aim = null;
		picked = 0;
		delay.clear(); // the re-click wait belongs to the chest just finished, not the next one
		rotations.stop();
	}

	private void reset() {
		waiting = 0;
		chests.clear();
		drop();
	}
}
