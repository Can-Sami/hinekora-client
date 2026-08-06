package dev.hinekora.feature.mining;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.feature.combat.AutoAttack;
import dev.hinekora.route.Route;
import dev.hinekora.route.RouteWalker;
import dev.hinekora.util.Presets;
import dev.hinekora.util.Tab;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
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
	private enum Phase { CHOOSING, TRAVELING, WORKING, CLAIMING }

	/** Give up on a leg that has not arrived in this long and re-choose. */
	private static final long TRAVEL_TIMEOUT_MS = 120_000;
	/** How close to the spot counts as arrived. */
	private static final double ARRIVED = 3;
	private static final long RECHECK_MIN_MS = 1_500;
	private static final long RECHECK_MAX_MS = 2_500;

	private final Setting.Num rotationSpeed = numSetting("Rotation speed",
			"How fast the camera turns while travelling", 260, 120, 540, 20, "°/s");
	private final Setting.Bool claimRewards = boolSetting("Claim rewards",
			"Walk back to an emissary when every commission is done", true);

	private final RouteWalker walker = new RouteWalker(() -> rotationSpeed.get());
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
		if (mc.screen != null) {
			return; // a menu is open: the player is doing something themselves
		}
		switch (phase) {
			case CHOOSING -> choose(mc);
			case TRAVELING -> travel(mc);
			case WORKING -> work(mc);
			case CLAIMING -> claim(mc);
		}
	}

	@Override
	protected void onToggle() {
		Minecraft mc = Minecraft.getInstance();
		stopWorker(mc);
		walker.stop(mc);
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
			// the route ran out before the destination; close the gap directly
			walkStraightTo(destination);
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
			// the trade itself stays manual: clicking through an NPC's menu unprompted
			// is the part most likely to buy or sell something that was not intended
			say(mc, "at the emissary — claim your commissions");
			toggle(mc);
			return;
		}
		travel(mc);
	}

	// ---- helpers ----

	private void startTravel(Minecraft mc, String message) {
		say(mc, message);
		travelStartedAt = System.currentTimeMillis();
		phase = Phase.TRAVELING;
		Route recorded = Route.find(routeName());
		if (recorded != null && recorded.size() > 0) {
			walker.start(recorded);
		} else {
			walkStraightTo(destination);
		}
	}

	/**
	 * A one-point route, which is the walker's own straight-line-with-recovery
	 * behaviour. Reusing it rather than a second walking path means the stuck
	 * ladder applies here too.
	 */
	private void walkStraightTo(Vec3 point) {
		Route direct = Route.of(routeName() + "$direct");
		direct.clear();
		direct.add(point);
		walker.start(direct);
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
