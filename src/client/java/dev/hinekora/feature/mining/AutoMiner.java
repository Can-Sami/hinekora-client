package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.mixin.client.MultiPlayerGameModeAccessor;
import dev.hinekora.util.Keys;
import dev.hinekora.util.Targets;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Basic auto-miner ported from V5's mining loop: rotation, strafing and mining
 * only, no pathfinding or route waypoints. Repeatedly picks a block from the
 * "Blocks" filter, smooth-rotates to it and digs. When nothing is in reach it
 * falls back to V5's approach targets: a matching block within a wider radius,
 * walked toward until it comes into reach. A block that is aimed at but
 * occluded gets one attempt to sidestep somewhere with line of sight before
 * being skipped.
 * <p>
 * Three rules keep the digging from stalling: the aim point is tracked every
 * tick a target is held rather than only while the crosshair is off the block
 * (vanilla throws away all accumulated dig progress the tick the crosshair
 * leaves the block, and a camera parked at a fixed world point slides off it as
 * soon as the player drifts), reach is measured to the block's box the way the
 * server measures it so a target never flickers in and out of range while the
 * player stands still, and no target is held forever — every one of them is on
 * a clock.
 * <p>
 * Nothing unbreakable is ever seeded, chosen or held: on servers that regenerate
 * a mined ore as bedrock and collapse its neighbours, the block under the
 * crosshair can turn into something no player can break at any moment, and
 * holding attack on it would stall the miner for a whole target timeout. The
 * client's own state answers that a round trip late — see {@link BlockSkips},
 * which reads the server's block updates off the wire — so the two tests run
 * together: the cheap client-side one first, the server's word behind it.
 */
public class AutoMiner extends Feature {
	/** Ticks staring at a block we can't hit before re-picking the point we aim at. */
	private static final int REAIM_TICKS = 10;
	/** Ticks staring at an aimed-but-occluded block before trying to sidestep. */
	private static final int BLOCKED_GRACE_TICKS = 25;
	/** Give up on a sidestep that hasn't arrived in this long; sneaking is slow. */
	private static final int STRAFE_TIMEOUT_TICKS = 60;
	/** Horizontal search radius, in blocks, for somewhere with line of sight. */
	private static final int STRAFE_RADIUS = 4;
	/** Give up on an approach walk that hasn't gotten the block in reach by then. */
	private static final int APPROACH_TIMEOUT_TICKS = 100;
	/**
	 * How long a target may be held WITHOUT the crosshair ever reaching it. Time
	 * spent actually digging does not count: abandoning a slow block mid-dig would
	 * throw its progress away and re-pick it from zero, so a hard enough block
	 * could never finish. This is the give-up for a block we cannot get onto.
	 */
	private static final int TARGET_TIMEOUT_TICKS = 300;
	/**
	 * The floor under {@link #diggingBudget}, and the ceiling for any block the
	 * client thinks is instant. Servers mine slower than the client predicts —
	 * Skyblock computes its own mining speed and the client cannot see it — so
	 * this has to cover a real break the client thinks takes no time. Three
	 * seconds is well past any Skyblock ore and still an order of magnitude below
	 * the half minute the miner used to spend leaning on one refusal.
	 */
	private static final int MIN_DIGGING_TICKS = 60;
	/**
	 * How much longer than the client's own estimate a block may take before we
	 * call it refused. Generous, because the cost of being wrong is asymmetric:
	 * too low throws away real dig progress on a slow block, too high only wastes
	 * the tail of one stall.
	 */
	private static final int DIGGING_SLACK = 3;
	/**
	 * How long a block stays skipped. Permanent skips accumulate until the miner
	 * has blacklisted a whole vein it could have finished; the world moves (blocks
	 * break, the player shifts), so a skip is only ever a guess about right now.
	 */
	private static final long UNREACHABLE_TTL_MS = 30_000;
	/** Fewest ticks between start packets of our own while vanilla shows no dig in progress. */
	private static final int RESTART_TICKS = 10;
	/**
	 * How long a block left early stays skipped. The server's own break lands
	 * within the "Early release" ticks plus a round trip and its update lifts the
	 * skip; if the server refused the dig and sends the ore back, that lifts it
	 * too, and if it sends nothing at all the miner comes back after this.
	 */
	private static final long EARLY_RELEASE_TTL_MS = 3_000;

	private final Setting.Blocks blocks = blockSetting("Blocks",
			"Which blocks to mine; empty adds whatever you look at first");
	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns toward the next block", 400, 180, 540, 20, "°/s");
	private final Setting.Bool approachWalk = boolSetting("Approach walk",
			"Walk toward matching blocks that are out of reach", true);
	/** V5's approachScanReach: how far past reach to look for a block worth walking toward. */
	private final Setting.Num approachRadius = numSetting("Approach radius",
			"How far away a block can be and still be walked to", 8, 5, 12, 1, "blocks");
	/**
	 * Some harvests are a right click rather than a break — azalea, lilac and the
	 * rest of the foraging blocks are picked, not mined. Everything else about
	 * finding and aiming at them is identical, so it is the same loop with the
	 * other key held.
	 */
	private final Setting.Bool harvest = boolSetting("Harvest instead of break",
			"Right-click the block rather than mining it, for pickable crops and foliage", false);
	private final Setting.Bool showTargets = boolSetting("Show targets",
			"Draw the current and next block, and the turn between them", false);
	/**
	 * Skyblock breaks a block on its own clock and tells the client afterwards, a
	 * round trip and whatever the server's lag adds later. So the block need not
	 * be watched all the way down: once it is this close to done by that clock —
	 * as {@link BreakTimes} has watched it, the client's own estimate being no
	 * guide here — the miner turns to the next block and lets the server finish
	 * this one. Zero waits for the server's word as before; too high leaves before
	 * the server is done and the block comes back unbroken.
	 */
	private final Setting.Num earlyRelease = numSetting("Early release",
			"Turn to the next block this many ticks before the server is expected to break this one; 0 waits for it",
			0, 0, 20, 1, "ticks");
	/** Every ore lags the server by its own amount, so a block can carry its own value over the shared one. */
	private final Setting.PerBlock earlyReleaseByBlock = perBlockSetting("Early release per block",
			"Blocks with their own early release; the rest follow Early release", blocks, earlyRelease);

	private final Rotations rotations = new Rotations(() -> rotationSpeed.get());
	private final StrafeWalker walker = new StrafeWalker();
	/** Owns only the attack key, so a release can never clear the player's own click. */
	private final Keys attackKey = new Keys();
	private BlockPos target;
	/** What the target was when picked, to notice it regenerating into something else. */
	private Block targetBlock;
	/** Ticks the crosshair may stay on the current target before we call it refused. */
	private int diggingBudget = MIN_DIGGING_TICKS;
	/** Ticks the current target has been held without the crosshair reaching it. */
	private int targetTicks;
	/** Ticks spent with the crosshair on the current target, i.e. actually digging. */
	private int diggingTicks;
	private int blockedTicks;
	private int strafeTicks;
	private int approachTicks;
	/** True while the walker is being used to close distance, not to sidestep. */
	private boolean approaching;
	/** Whether the filter has been checked for entries that can never break. */
	private boolean filterReported;
	/** Ticks since we last sent a start packet ourselves. */
	private int sinceStart = RESTART_TICKS;
	/** Blocks left before the server's word this session, so the HUD shows the setting doing something. */
	private int leftEarly;
	/** What the miner is on right now, for the HUD; written on the tick, read on the render thread. */
	private volatile String status = "";

	public AutoMiner() {
		super("AutoMine", Category.MINING, "Digs every block on the filter list around you", GLFW.GLFW_KEY_I);
		MinerDebug.attach(this);
	}

	/** Attack to mine, use to harvest; vanilla drives both off the held key. */
	private KeyMapping actionKey(Minecraft mc) {
		return harvest.get() ? mc.options.keyUse : mc.options.keyAttack;
	}

	/** Let go of both, since the setting can flip between them mid-run. */
	private void releaseAction(Minecraft mc) {
		attackKey.set(mc.options.keyAttack, false);
		attackKey.set(mc.options.keyUse, false);
	}

	/** The mining filter, so /hmine can edit it from what the crosshair is on. */
	public Setting.Blocks blocks() {
		return blocks;
	}

	/** Early release per block, so /hmine can tune the block under the crosshair. */
	public Setting.PerBlock earlyReleaseByBlock() {
		return earlyReleaseByBlock;
	}

	public boolean showTargets() {
		return showTargets.get();
	}

	/** The block being dug right now, or null; read by {@link MinerDebug}. */
	public BlockPos target() {
		return target;
	}

	/**
	 * What {@link #nextTarget} would pick if the current target were gone — the
	 * same scan, with that one position excluded. A radius scan, so callers must
	 * ask at most once a tick, and only while something wants to draw it.
	 */
	public BlockPos preview(Minecraft mc) {
		if (target == null) {
			return null;
		}
		Set<BlockPos> excluded = new HashSet<>(BlockSkips.positions());
		excluded.add(target);
		BlockPos best = bestInRadius(mc, mc.player.blockInteractionRange(), excluded);
		return best == null && approachWalk.get() ? bestInRadius(mc, approachRadius.get(), excluded) : best;
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public String status() {
		return status;
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (mc.gui.screen() != null) {
			idle(mc);
			return;
		}
		if (otherDrivesView()) {
			// a chest being lockpicked needs the crosshair; pick a block afresh when it is done
			idle(mc);
			target = null;
			rotations.stop();
			return;
		}
		if (blocks.get().isEmpty() && !seedFilterFromCrosshair(mc)) {
			idle(mc);
			return;
		}
		if (!filterReported) {
			filterReported = true;
			reportUnbreakableFilter(mc);
		}

		BlockSkips.expire();
		BreakTimes.tick();

		if (target == null || !matches(mc, target)) {
			// The block may have just regenerated into bedrock or collapsed with a
			// neighbour, so let go of attack before picking again: vanilla's
			// continueAttack digs whatever the crosshair finds while the key is
			// down, and one tick of holding it too long digs the wrong block.
			idle(mc);
			nextTarget(mc);
			if (target == null) {
				return;
			}
		}
		Block now = mc.level.getBlockState(target).getBlock();
		if (now != targetBlock) {
			// Regenerated into another ore under the crosshair — mithril into titanium.
			// The client only sends a fresh start-digging packet when the POSITION
			// changes, so it keeps "continuing" the old dig while the server, tracking
			// the new block, waits for a start that never comes. Let go for one tick;
			// the next hold starts over, the way moving the mouse off and back does.
			idle(mc);
			targetBlock = now;
			diggingTicks = 0;
			diggingBudget = diggingBudget(mc, target);
			return;
		}
		if (++targetTicks > TARGET_TIMEOUT_TICKS) {
			idle(mc);
			abandonTarget();
			return;
		}

		if (!Targets.inReach(player, target)) {
			if (approachWalk.get()) {
				approach(mc, player);
			} else {
				// Walking is off, so closing the distance is not ours to do: drop the
				// target and take something already in reach instead of walking anyway.
				idle(mc);
				target = null;
				rotations.stop();
			}
			return;
		}
		if (approaching) {
			// the walk brought it into reach; stop before the mining logic takes over
			approaching = false;
			approachTicks = 0;
			walker.release(mc.options);
		}

		// The target stays live the whole time the block is breaking, so the per-frame
		// driver keeps tracking the aim point. Vanilla's continueAttack calls
		// stopDestroyBlock — wiping all accumulated dig progress — on any tick the
		// crosshair is not on the block, so what matters is that it never leaves: a
		// camera parked on a fixed world point slides off the block as soon as the
		// player drifts (mob push, the walker, a server position correction), and the
		// miner then ping-pongs on/off target and never finishes a block. The
		// controller cannot overshoot, so a step can only keep the crosshair there,
		// and its deadzone emits nothing at all once settled rather than jittering
		// the aim a GCD unit back and forth every frame.
		if (crosshairOn(mc, target)) {
			if (walker.walking()) {
				walker.release(mc.options); // sidestep worked, we can see it now
			}
			blockedTicks = 0;
			// This is the productive case, so it must not count against the timeout:
			// a slow block would otherwise be abandoned with its progress thrown away
			// and re-picked from zero, forever on a hard enough one. The timeout is
			// there for a target we cannot get onto, not one we are actively digging.
			targetTicks = 0;
			if (++diggingTicks > diggingBudget) {
				idle(mc);
				abandonTarget(); // aimed at it this long and it still has not broken
				return;
			}
			BlockSkips.digging(target);
			BreakTimes.digging(target, targetBlock);
			report();
			if (leaveEarly(mc)) {
				return;
			}
			// Hold the attack key and let vanilla do the digging rather than calling
			// continueDestroyBlock ourselves. Vanilla runs continueAttack every tick from
			// the key state: with the key up it calls stopDestroyBlock (costing the first
			// tick of every block), and with anything else holding the key our extra call
			// would land a second time in the same tick and break blocks at twice the
			// legal rate. Owning the key is the only way to get exactly one dig per tick.
			attackKey.set(actionKey(mc), true);
			ensureStarted(mc);
			digWhenVanillaWont(mc);
			return;
		}
		releaseAction(mc);

		if (walker.walking()) {
			walker.tick(player, mc.options);
			if (walker.arrived(player) || ++strafeTicks > STRAFE_TIMEOUT_TICKS) {
				walker.release(mc.options);
				abandonTarget(); // walked over and it's still occluded
			}
			return;
		}

		// Counted from every tick the crosshair is off the block, not from the
		// rotation reporting itself finished: a target whose aim point keeps moving
		// under a walking player never reports done, and the miner used to stare at
		// such a block forever instead of sidestepping or skipping it.
		if (++blockedTicks == REAIM_TICKS) {
			mc.gameMode.stopDestroyBlock();
			rotations.start(MinerTargeting.aimPoint(mc, target)); // whatever hid it may have moved
		} else if (blockedTicks > BLOCKED_GRACE_TICKS) {
			mc.gameMode.stopDestroyBlock();
			Vec3 spot = findStrafeSpot(mc, target);
			if (spot == null) {
				abandonTarget();
			} else {
				walker.walkTo(spot);
				strafeTicks = 0;
			}
		}
	}

	@Override
	protected void onToggle() {
		status = "";
		leftEarly = 0;
		target = null;
		targetTicks = 0;
		diggingTicks = 0;
		blockedTicks = 0;
		strafeTicks = 0;
		approachTicks = 0;
		approaching = false;
		filterReported = false;
		BlockSkips.arm(enabled());
		rotations.stop();
		Minecraft mc = Minecraft.getInstance();
		attackKey.release(mc.options);
		walker.release(mc.options);
		if (mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
	}

	/**
	 * Vanilla only ever sends START_DESTROY_BLOCK from startDestroyBlock, and a
	 * held key on the block it was already digging goes through sameDestroyTarget
	 * instead — which compares position and item only, not whether a dig is still
	 * in progress. So after any abort (ours on a regenerated block or a re-aim,
	 * vanilla's own) the key accumulates client-side progress on that block for
	 * ever while the server never hears a new start, and the block never breaks;
	 * a real click, which does go through startDestroyBlock, is what "fixes" it.
	 * Send the start ourselves whenever nothing is in progress. Blocks the client
	 * would insta-mine are left to vanilla, which handles those in one step.
	 */
	private void ensureStarted(Minecraft mc) {
		sinceStart++;
		if (harvest.get() || mc.gameMode.isDestroying() || sinceStart < RESTART_TICKS) {
			return;
		}
		if (!(mc.hitResult instanceof BlockHitResult hit) || !hit.getBlockPos().equals(target)) {
			return;
		}
		if (mc.level.getBlockState(target).getDestroyProgress(mc.player, mc.level, target) >= 1) {
			return;
		}
		mc.gameMode.startDestroyBlock(target, hit.getDirection());
		sinceStart = 0;
	}

	/**
	 * Vanilla's continueAttack digs on the held key only while the mouse is
	 * grabbed, and grabMouse is a no-op while the window is unfocused — so a menu
	 * closed while the player is tabbed out leaves the cursor free and the held
	 * key ignored until they click back in. This is the exact complement of
	 * vanilla's gate, so the block is still dug exactly once per tick.
	 */
	private void digWhenVanillaWont(Minecraft mc) {
		if (harvest.get() || mc.mouseHandler.isMouseGrabbed() || mc.gui.screen() != null) {
			return;
		}
		if (mc.hitResult instanceof BlockHitResult hit
				&& mc.gameMode.continueDestroyBlock(hit.getBlockPos(), hit.getDirection())) {
			mc.player.swing(InteractionHand.MAIN_HAND);
		}
	}

	/**
	 * Turn to the next block before the server's update confirms this one, if the
	 * block's early release says so. "Expected" is the server's own break time as
	 * {@link BreakTimes} has watched it; a block type not yet seen breaking is
	 * waited out as before, so the first block of each kind teaches the rest. A
	 * dig vanilla still thinks is in progress is pushed over its finish line on
	 * the way out, so the finish packet goes out instead of the abort the
	 * crosshair leaving would send — an abort is what cancels the server's dig.
	 * The position is skipped meanwhile; see {@link #EARLY_RELEASE_TTL_MS}.
	 */
	private boolean leaveEarly(Minecraft mc) {
		int early = (int) earlyReleaseByBlock.effective(targetBlock);
		int expected = BreakTimes.estimate(targetBlock);
		if (early == 0 || harvest.get() || expected == 0 || BreakTimes.elapsed(target) < expected - early) {
			return false;
		}
		if (mc.gameMode.isDestroying() && mc.hitResult instanceof BlockHitResult hit) {
			((MultiPlayerGameModeAccessor) mc.gameMode).hinekora$setDestroyProgress(1);
			mc.gameMode.continueDestroyBlock(target, hit.getDirection());
		}
		BlockSkips.skip(target, EARLY_RELEASE_TTL_MS);
		leftEarly++;
		target = null;
		rotations.stop();
		return true;
	}

	/** "Mithril 12/24t · left early 3": where this block is on the server's clock, as far as we know it. */
	private void report() {
		int expected = BreakTimes.estimate(targetBlock);
		status = targetBlock.getName().getString() + " " + BreakTimes.elapsed(target) + "/"
				+ (expected == 0 ? "?" : String.valueOf(expected)) + "t"
				+ (leftEarly == 0 ? "" : " · left early " + leftEarly);
	}

	/** Stop digging and let go of every key we hold, without forgetting the target. */
	private void idle(Minecraft mc) {
		// Only abort a dig we started. This runs every tick there is nothing to do,
		// and stopDestroyBlock aborts whatever is being dug — with the key never
		// ours, that is the player's own block, cancelled tick after tick.
		if (attackKey.holding()) {
			releaseAction(mc);
			mc.gameMode.stopDestroyBlock();
		}
		walker.release(mc.options);
		BlockSkips.digging(null);
	}

	/** Skip this block for a while and take another; every caller is a dead end. */
	private void abandonTarget() {
		BlockSkips.skip(target, UNREACHABLE_TTL_MS);
		target = null;
		approaching = false;
		rotations.stop();
	}

	/**
	 * Still worth digging: on the filter, breakable, and not skipped. The last
	 * test is the one that catches a block the server turned to bedrock, which
	 * the client state may not show for another round trip; running it here means
	 * a target that dies mid-dig is dropped on the tick the packet lands, and the
	 * caller's idle() lets go of attack before anything else is aimed at.
	 */
	private boolean matches(Minecraft mc, BlockPos pos) {
		return blocks.contains(mc.level.getBlockState(pos).getBlock())
				&& !MinerTargeting.unbreakable(mc, pos)
				&& !BlockSkips.skipped(pos);
	}

	/** V5's vein movement: keep walking toward an out-of-reach target while aiming at it. */
	// ponytail: no jump over 1-block obstacles like V5 has; add when flat terrain stops being enough
	private void approach(Minecraft mc, LocalPlayer player) {
		releaseAction(mc); // nothing in reach to be working on
		mc.gameMode.stopDestroyBlock();
		approaching = true;
		walker.walkTo(Vec3.atCenterOf(target), false);
		walker.tick(player, mc.options);
		if (++approachTicks > APPROACH_TIMEOUT_TICKS) {
			walker.release(mc.options);
			approaching = false;
			approachTicks = 0;
			abandonTarget();
		}
	}

	/** True if the crosshair is currently on {@code block}. */
	private static boolean crosshairOn(Minecraft mc, BlockPos block) {
		return mc.hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				&& hit.getBlockPos().equals(block);
	}

	/**
	 * With an empty filter, put the block under the crosshair on it so the feature
	 * works the moment it is switched on. It goes into the setting rather than a
	 * hidden field, so the user can see it in the menu, remove it, and add more.
	 */
	private boolean seedFilterFromCrosshair(Minecraft mc) {
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return false;
		}
		BlockPos pos = hit.getBlockPos();
		Block block = mc.level.getBlockState(pos).getBlock();
		// A mined ore stands as bedrock until it regenerates, and seeding that
		// would pin a block nothing can break onto the filter permanently — after
		// which the miner aims at bedrock and looks broken while behaving.
		if (MinerTargeting.unbreakable(mc, pos)) {
			say(mc, block.getName().getString() + " can't be mined — look at an ore, not the bedrock it left");
			return false;
		}
		blocks.get().add(block);
		say(mc, "added " + block.getName().getString() + " to Blocks");
		return true;
	}

	/**
	 * Name every filter entry that can never break. Targeting skips them anyway,
	 * but a miner that silently does nothing reads as broken, and quietly editing
	 * a saved filter the user cannot see change is worse than telling them. Said
	 * once per enable rather than per tick, since it asks them to open the menu.
	 */
	private void reportUnbreakableFilter(Minecraft mc) {
		String names = blocks.get().stream()
				.filter(block -> MinerTargeting.unbreakable(mc, block))
				.map(block -> block.getName().getString())
				.collect(Collectors.joining(", "));
		if (!names.isEmpty()) {
			say(mc, "skipping " + names + " — can't be mined, remove it in the menu");
		}
	}

	private static void say(Minecraft mc, String message) {
		mc.player.sendOverlayMessage(Component.literal("Hinekora ▸ AutoMine: " + message));
	}

	private void nextTarget(Minecraft mc) {
		BlockPos best = bestInRadius(mc, mc.player.blockInteractionRange(), BlockSkips.positions());
		if (best == null && approachWalk.get()) {
			// out of reach; walk into range of it
			best = bestInRadius(mc, approachRadius.get(), BlockSkips.positions());
		}

		target = best;
		targetTicks = 0;
		diggingTicks = 0;
		blockedTicks = 0;
		approachTicks = 0;
		approaching = false;
		if (best != null) {
			targetBlock = mc.level.getBlockState(best).getBlock();
			diggingBudget = diggingBudget(mc, best);
			rotations.start(MinerTargeting.aimPoint(mc, best));
		} else {
			rotations.stop();
		}
	}

	/**
	 * How long to keep the crosshair on a block before deciding the server is
	 * refusing it. Scaled to what the client itself thinks the block needs, so
	 * one constant does not have to be both short enough to abandon bedrock
	 * quickly and long enough to finish obsidian. The estimate is the client's,
	 * which a server is free to disagree with in either direction; the slack and
	 * the floor absorb that, and guessing low only costs one re-pick.
	 */
	private static int diggingBudget(Minecraft mc, BlockPos pos) {
		float perTick = mc.level.getBlockState(pos).getDestroyProgress(mc.player, mc.level, pos);
		// zero means it can never break here — the floor is then the whole budget
		int ticks = perTick <= 0 ? 0 : Mth.ceil(1 / perTick);
		return Math.max(MIN_DIGGING_TICKS, ticks * DIGGING_SLACK);
	}

	/** Cheapest block of any filtered type within {@code radius} of the eye, or null. */
	// ponytail: one scan per filtered type; filters hold a handful of ores, not the registry
	private BlockPos bestInRadius(Minecraft mc, double radius, Set<BlockPos> excluded) {
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getLookAngle();

		BlockPos best = null;
		double bestCost = Double.MAX_VALUE;
		for (Block type : blocks.get()) {
			// skip the whole scan for a type that can never break; on Skyblock a
			// polluted filter would otherwise sweep the radius for bedrock every tick
			if (MinerTargeting.unbreakable(mc, type)) {
				continue;
			}
			BlockPos pos = MinerTargeting.best(mc, type, radius, excluded);
			if (pos == null) {
				continue;
			}
			double cost = Targets.cost(eye, look, Vec3.atCenterOf(pos), 0);
			if (cost < bestCost) {
				bestCost = cost;
				best = pos;
			}
		}
		return best;
	}

	/**
	 * Nearest standable spot within {@link #STRAFE_RADIUS} that can actually see
	 * {@code block}, or null if there isn't one.
	 */
	// ponytail: brute-force scan, but it only runs when a block turns out to be occluded
	private Vec3 findStrafeSpot(Minecraft mc, BlockPos block) {
		LocalPlayer player = mc.player;
		double reach = player.blockInteractionRange();
		Vec3 blockCenter = Vec3.atCenterOf(block);
		BlockPos base = player.blockPosition();

		Vec3 best = null;
		double bestDistSq = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(
				base.offset(-STRAFE_RADIUS, -1, -STRAFE_RADIUS),
				base.offset(STRAFE_RADIUS, 1, STRAFE_RADIUS))) {
			if (!standable(mc, pos)) {
				continue;
			}
			Vec3 stand = Vec3.atBottomCenterOf(pos);
			Vec3 eye = stand.add(0, player.getEyeHeight(), 0);
			double distSq = stand.distanceToSqr(player.position());
			if (distSq >= bestDistSq
					|| Targets.reachDistanceSq(eye, block) > reach * reach
					|| !Targets.canSee(mc, eye, blockCenter, block)) {
				continue;
			}
			bestDistSq = distSq;
			best = stand;
		}
		return best;
	}

	private static boolean standable(Minecraft mc, BlockPos pos) {
		BlockPos below = pos.below();
		BlockPos above = pos.above();
		return mc.level.getBlockState(below).isFaceSturdy(mc.level, below, Direction.UP)
				&& mc.level.getBlockState(pos).getCollisionShape(mc.level, pos).isEmpty()
				&& mc.level.getBlockState(above).getCollisionShape(mc.level, above).isEmpty();
	}
}
