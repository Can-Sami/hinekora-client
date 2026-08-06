package dev.hinekora.feature.mining;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.Setting;
import dev.hinekora.feature.combat.AutoAttack;
import dev.hinekora.route.Pathfinder;
import dev.hinekora.route.Route;
import dev.hinekora.route.RouteWalker;
import dev.hinekora.util.Containers;
import dev.hinekora.util.Presets;
import dev.hinekora.util.Tab;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Runs the Dwarven Mines commission loop: read what the emissary is asking for
 * off the tab list, travel to where it is done, hand the actual work to the
 * miner or the attacker, and go back to claim when it is finished.
 *
 * <p>This feature is a conductor, not a worker. It never breaks a block or
 * swings at anything itself — it turns {@link AutoMiner} and {@link AutoAttack}
 * on and off and walks between the places they are useful. That keeps every
 * improvement to those two features flowing through here for free, and keeps
 * this file about sequencing.
 *
 * <p>Travel is a recorded route when one exists for the destination, falling
 * back to walking straight at the coordinate. The straight walk is honest about
 * what it is: there is no pathfinder, so terrain it cannot climb is terrain it
 * gives up on, and the answer is to record a route for that leg.
 */
public class CommissionMacro extends Feature {
	private enum Phase { CHOOSING, TRAVELING, WORKING, CLAIMING, TAKING }

	/** Give up on a leg that has not arrived in this long and re-choose. */
	private static final long TRAVEL_TIMEOUT_MS = 120_000;
	/** How close to the spot counts as arrived. */
	private static final double ARRIVED = 3;
	private static final long RECHECK_MIN_MS = 1_500;
	private static final long RECHECK_MAX_MS = 2_500;
	private static final long CLICK_MIN_MS = 260;
	private static final long CLICK_MAX_MS = 520;
	/** The emissary's menu, and the lore the server puts on a finished commission. */
	private static final String CLAIM_TITLE = "Commissions";
	private static final String CLAIM_MARKER = "COMPLETED";
	/** The reward row; the rest of the menu is decoration and must not be clicked. */
	private static final int FIRST_REWARD_SLOT = 9;
	private static final int LAST_REWARD_SLOT = 16;

	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns while travelling", 260, 120, 540, 20, "°/s");
	private final Setting.Bool claimRewards = boolSetting("Claim rewards",
			"Walk back to an emissary when every commission is done", true);

	private final RouteWalker walker = new RouteWalker(() -> rotationSpeed.get());
	private final Rotations rotations = new Rotations(() -> rotationSpeed.get());
	private final Timing claimDelay = new Timing();
	private final Timing recheck = new Timing();
	private Phase phase = Phase.CHOOSING;
	private CommissionData.Job job;
	private Vec3 destination;
	private long travelStartedAt;
	/** Whichever worker this commission needs, so it can be switched off again. */
	private Feature worker;

	public CommissionMacro() {
		super("Commissions", Category.MINING,
				"Reads Dwarven commissions and runs them end to end", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public boolean drivesView() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.screen != null && phase != Phase.TAKING) {
			return; // a menu is open and it is not ours; the player is doing something
		}
		switch (phase) {
			case CHOOSING -> choose(mc);
			case TRAVELING -> travel(mc);
			case WORKING -> work(mc);
			case CLAIMING -> claim(mc);
			case TAKING -> take(mc);
		}
	}

	@Override
	protected void onToggle() {
		Minecraft mc = Minecraft.getInstance();
		stopWorker(mc);
		walker.stop(mc);
		rotations.stop();
		claimDelay.clear();
		phase = Phase.CHOOSING;
		job = null;
		destination = null;
		recheck.clear();
	}

	/** Pick the nearest unfinished commission the table knows how to run. */
	private void choose(Minecraft mc) {
		if (!recheck.ready()) {
			return;
		}
		recheck.schedule(RECHECK_MIN_MS, RECHECK_MAX_MS);

		List<Tab.Commission> commissions = Tab.commissions(mc);
		if (commissions.isEmpty()) {
			say(mc, "no commissions in the tab list — enable them in /tab");
			return;
		}
		if (commissions.stream().allMatch(Tab.Commission::done)) {
			phase = claimRewards.get() ? Phase.CLAIMING : Phase.CHOOSING;
			return;
		}

		for (Tab.Commission commission : commissions) {
			if (commission.done()) {
				continue;
			}
			CommissionData.Job candidate = CommissionData.find(commission.name());
			if (candidate == null) {
				continue; // one we have no location for; another one will do
			}
			job = candidate;
			destination = nearest(mc, candidate.spots());
			startTravel(mc, "commission: " + commission.name());
			return;
		}
		say(mc, "none of the active commissions are in the table");
	}

	private void travel(Minecraft mc) {
		if (System.currentTimeMillis() - travelStartedAt > TRAVEL_TIMEOUT_MS) {
			walker.stop(mc);
			say(mc, "could not reach the spot — record a route for it with /hroute");
			phase = Phase.CHOOSING;
			return;
		}
		if (arrived(mc)) {
			walker.stop(mc);
			startWorker(mc);
			phase = Phase.WORKING;
			return;
		}
		if (walker.finished()) {
			// the leg ran out short of the destination; search again from where we are
			walkTo(mc, destination);
		}
		walker.tick(mc);
	}

	private void work(Minecraft mc) {
		if (!recheck.ready()) {
			return;
		}
		recheck.schedule(RECHECK_MIN_MS, RECHECK_MAX_MS);
		boolean finished = Tab.commissions(mc).stream()
				.anyMatch(commission -> job.matches(commission.name()) && commission.done());
		if (finished) {
			stopWorker(mc);
			phase = Phase.CHOOSING;
		}
	}

	private void claim(Minecraft mc) {
		if (!claimRewards.get()) {
			phase = Phase.CHOOSING;
			return;
		}
		if (destination == null || !CommissionData.EMISSARIES.contains(destination)) {
			destination = nearest(mc, CommissionData.EMISSARIES);
			startTravel(mc, "all done — heading to an emissary");
			return;
		}
		if (arrived(mc)) {
			walker.stop(mc);
			openEmissary(mc);
			return;
		}
		travel(mc);
	}

	/**
	 * Right-click the emissary and let their menu open. Interacting is a normal
	 * use action on an entity in reach, the same one a click would produce.
	 */
	private void openEmissary(Minecraft mc) {
		if (!(mc.hitResult instanceof EntityHitResult hit)) {
			// not looking at them yet; the walker parked us in range, so turn to face
			rotations.start(destination.add(0, 1.5, 0));
			return;
		}
		mc.gameMode.interact(mc.player, hit.getEntity(), hit, InteractionHand.MAIN_HAND);
		mc.player.swing(InteractionHand.MAIN_HAND);
		claimDelay.schedule(CLICK_MIN_MS, CLICK_MAX_MS);
		phase = Phase.TAKING;
	}

	/**
	 * Claim inside the emissary's menu. Only the reward slots are touched, and
	 * only ones whose lore says the commission is finished, so nothing else in
	 * the menu — and nothing in the player's own inventory — is ever clicked.
	 */
	private void take(Minecraft mc) {
		AbstractContainerScreen<?> screen = Containers.open(mc);
		if (screen == null) {
			// the menu closed: either everything was claimed or the player shut it
			phase = Phase.CHOOSING;
			return;
		}
		if (!Containers.title(mc).contains(CLAIM_TITLE) || !claimDelay.ready()) {
			return;
		}
		AbstractContainerMenu menu = screen.getMenu();
		for (int slot = FIRST_REWARD_SLOT; slot <= LAST_REWARD_SLOT; slot++) {
			if (!Containers.isContainerSlot(mc, menu, slot) || !completed(menu, slot)) {
				continue;
			}
			Containers.click(mc, menu, slot);
			claimDelay.schedule(CLICK_MIN_MS, CLICK_MAX_MS);
			return; // one per gate; the menu redraws after each claim
		}
		mc.player.closeContainer();
		phase = Phase.CHOOSING;
	}

	/** Whether the item in this slot is a commission the server marked finished. */
	private static boolean completed(AbstractContainerMenu menu, int slot) {
		ItemLore lore = Containers.itemAt(menu, slot).get(DataComponents.LORE);
		return lore != null && lore.lines().stream()
				.anyMatch(line -> line.getString().contains(CLAIM_MARKER));
	}

	// ---- helpers ----

	private void startTravel(Minecraft mc, String message) {
		say(mc, message);
		travelStartedAt = System.currentTimeMillis();
		phase = Phase.TRAVELING;
		Route recorded = Route.find(routeName());
		if (recorded != null && recorded.size() > 0) {
			walker.start(recorded); // a hand-recorded leg always beats a search
		} else {
			walkTo(mc, destination);
		}
	}

	/**
	 * Search a way there, falling back to walking straight at it. Either way the
	 * result is a point list the walker handles, so its stuck ladder covers both.
	 */
	private void walkTo(Minecraft mc, Vec3 point) {
		Route leg = Route.of(routeName() + "$leg");
		leg.clear();
		List<Vec3> path = Pathfinder.find(mc, point);
		if (path != null && !path.isEmpty()) {
			path.forEach(leg::add);
		}
		leg.add(point); // the search stops at the nearest standable block; finish the gap
		walker.start(leg);
	}

	/** A route the user recorded for this leg overrides the table's coordinate. */
	private String routeName() {
		return job == null ? "commission$emissary"
				: "commission$" + job.names().getFirst().toLowerCase().replace(' ', '_');
	}

	private boolean arrived(Minecraft mc) {
		return destination != null
				&& Math.hypot(destination.x - mc.player.getX(), destination.z - mc.player.getZ()) <= ARRIVED;
	}

	private static Vec3 nearest(Minecraft mc, List<Vec3> options) {
		Vec3 at = mc.player.position();
		return options.stream().min((a, b) ->
				Double.compare(a.distanceToSqr(at), b.distanceToSqr(at))).orElse(null);
	}

	/** Hand the work to whichever feature does this kind of commission. */
	private void startWorker(Minecraft mc) {
		worker = job.kind() == CommissionData.Kind.MINING
				? feature(AutoMiner.class) : feature(AutoAttack.class);
		if (worker == null) {
			say(mc, "the feature that does this commission is missing");
			toggle(mc);
			return;
		}
		if (worker instanceof AutoAttack attack) {
			// point it at the mobs this commission counts, without discarding what the
			// user already had on the list
			attack.targetNames().get().addAll(Presets.mobs(CommissionData.presetFor(job)));
		}
		if (!worker.enabled()) {
			worker.toggle(mc);
		}
	}

	private void stopWorker(Minecraft mc) {
		if (worker != null && worker.enabled()) {
			worker.toggle(mc);
		}
		worker = null;
	}

	private static Feature feature(Class<? extends Feature> type) {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (type.isInstance(feature)) {
				return feature;
			}
		}
		return null;
	}

	private void say(Minecraft mc, String message) {
		mc.player.sendSystemMessage(Component.literal("Hinekora ▸ " + message));
	}
}
