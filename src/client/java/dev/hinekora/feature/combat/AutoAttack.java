package dev.hinekora.feature.combat;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Targets;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Picks the nearest hostile mob already in reach, smooth-rotates onto it and
 * swings when the crosshair is genuinely on it. This is only the in-reach half
 * of V5's combat bot: no pathfinding, no walking, no keys held — where to stand
 * stays the player's decision, so the feature never moves the character.
 *
 * <p>It cannot target players. The scan is filtered to {@link Mob} (further
 * narrowed to {@link Monster} while "Only hostile" is on) and {@link Player} is
 * excluded outright rather than left to fall out of the type check: this is a
 * PvE grinding helper, and an aim assist that can lock onto a person is a
 * different, unwanted tool.
 *
 * <p>Two things keep the swings from reading as automated. The attack fires off
 * a wall-clock delay redrawn from a range on top of the vanilla cooldown, since
 * hitting the instant the cooldown fills produces a perfectly periodic swing
 * train no hand ever does. And it only attacks when {@code mc.hitResult} is the
 * target, so every hit is one the vanilla crosshair could have made — that also
 * means occlusion and reach are enforced by the game's own pick, not guessed.
 */
public class AutoAttack extends Feature {
	/** Re-aim once the mob has walked this far from where we last aimed. */
	private static final double AIM_DRIFT = 0.3;
	private static final long ATTACK_MIN_MS = 90;
	private static final long ATTACK_MAX_MS = 260;

	/** Search radius only; the swing still has to pass the game's own entity reach. */
	private final Setting.Num range = numSetting("Range",
			"How far away a mob can be and still be targeted", 4, 3, 6, 0.5, "blocks");
	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns onto the target", 320, 180, 540, 20, "°/s");
	private final Setting.Bool respectCooldown = boolSetting("Respect cooldown",
			"Only attack at full attack strength", true);
	private final Setting.Bool onlyHostile = boolSetting("Only hostile",
			"Fight monsters only; leave passive mobs alone", true);

	private final Rotations rotations = new Rotations(() -> rotationSpeed.get());
	private final Timing nextAttack = new Timing();
	private LivingEntity target;
	/** Last point handed to the rotation controller; re-issued when the mob moves off it. */
	private Vec3 lastAim;

	public AutoAttack() {
		super("AutoAttack", Category.COMBAT, "Aims at the nearest hostile mob in reach and hits it",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		// vanilla won't swing while eating or drawing a bow, and a menu means the
		// player is busy elsewhere; either way stop steering their camera
		if (mc.screen != null || player.isHandsBusy()) {
			clearTarget();
			return;
		}

		if (!stillValid(player)) {
			target = Targets.nearestEntity(mc, range.get(), this::canTarget);
			lastAim = null;
			if (target == null) {
				clearTarget();
				return;
			}
		}

		aimAt();

		if (!nextAttack.ready() || (respectCooldown.get() && player.getAttackStrengthScale(0f) < 1.0f)) {
			return;
		}
		// the crosshair carries the whole legitimacy check: in range, unoccluded, on target
		if (mc.hitResult instanceof EntityHitResult hit && hit.getEntity() == target) {
			mc.gameMode.attack(player, target);
			player.swing(InteractionHand.MAIN_HAND);
			nextAttack.schedule(ATTACK_MIN_MS, ATTACK_MAX_MS);
		}
	}

	@Override
	protected void onToggle() {
		target = null;
		lastAim = null;
		nextAttack.clear();
		rotations.stop();
	}

	/**
	 * Track the target's body. The rotation controller aims at a fixed point, so
	 * a walking mob needs the point re-issued; doing that only once it has drifted
	 * keeps the curved approach of the first swing instead of restarting it every
	 * tick, which would flatten the path into a straight line. The stepping itself
	 * is the per-frame driver's job.
	 */
	private void aimAt() {
		Vec3 aim = Targets.aimPoint(target);
		if (lastAim == null || lastAim.distanceToSqr(aim) > AIM_DRIFT * AIM_DRIFT) {
			rotations.start(aim);
			lastAim = aim;
		}
	}

	/** Release the view so the feature stops fighting the user's mouse while idle. */
	private void clearTarget() {
		target = null;
		lastAim = null;
		rotations.stop();
	}

	private boolean stillValid(LocalPlayer player) {
		double reach = range.get();
		return target != null
				&& target.isAlive()
				&& canTarget(target)
				&& target.distanceToSqr(player) <= reach * reach;
	}

	// ponytail: sticky target until it dies or leaves range; no closest-target re-scan,
	// add if swarms leave it chewing on the far mob while a closer one hits you
	private boolean canTarget(LivingEntity entity) {
		if (entity instanceof Player || !(entity instanceof Mob)) {
			return false; // never a person, and never an armor stand or other non-mob living entity
		}
		return !onlyHostile.get() || entity instanceof Monster;
	}
}
