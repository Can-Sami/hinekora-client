package dev.hinekora.feature.skills;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Containers;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plays Hypixel SkyBlock's Experimentation Table: picks an experiment, takes the
 * best stake it can, solves Chronomatron, Ultrasequencer and Superpairs, claims
 * what falls out and reopens the table for the next run.
 *
 * <p>Everything is read back off the open menu each tick — which control item is
 * showing, which button glows, what a turned-over card is — rather than tracked
 * through the clicks we sent. A dropped click or a slow server then costs one
 * wasted tick instead of desynchronising the whole board.
 *
 * <p>It clicks nothing that spends currency. When the day's experiments run out
 * the table offers to renew them for XP levels and a stake can ask for more XP
 * than you have; both stop the macro with a message rather than buying.
 */
public class AutoExperiments extends Feature {
	// Experimentation Table
	private static final int CHRONOMATRON_BUTTON = 29;
	private static final int ULTRASEQUENCER_BUTTON = 33;
	private static final int SUPERPAIRS_BUTTON = 22;
	private static final int RENEW_SLOT = 31;
	/** The add-on tiles whose lore says whether that experiment is already done. */
	private static final int CHRONOMATRON_ADDON = 21;
	private static final int ULTRASEQUENCER_ADDON = 23;

	// in-game board
	/** Holds "Remember the pattern!" while the pattern plays, "Timer: Xs" while you answer. */
	private static final int CONTROL_SLOT = 49;
	/** Names the round the game is on, e.g. "Round: 4". */
	private static final int ROUND_SLOT = 4;
	private static final int BOARD_FIRST = 9;
	private static final int BOARD_LAST = 44;
	/** Last slot of a six-row chest: every index above is only meaningful in one. */
	private static final int LAST_SLOT = 53;
	private static final int REWARD_SLOT = 13;

	/** Stake buttons, richest first; the first affordable one wins. */
	private static final int[] CHRONOMATRON_STAKES = {24, 23, 22, 21, 20};
	private static final int[] ULTRASEQUENCER_STAKES = {23, 22, 21};
	private static final int[] SUPERPAIRS_STAKES = {32, 31, 30, 23, 22, 21};

	private static final Pattern ROUND = Pattern.compile("Round:\\s*(\\d+)");
	private static final String REMEMBER = "Remember the pattern!";
	private static final String TIMER = "Timer:";
	/** Width of the random window above the click delay. */
	private static final long CLICK_SPREAD_MS = 120;

	private enum State {
		/** In no menu we recognise. */
		IDLE,
		/** At the table or a stake screen: choosing what to play. */
		CHOOSING,
		CHRONOMATRON,
		ULTRASEQUENCER,
		SUPERPAIRS,
		SUPERPAIRS_REWARDS,
		EXPERIMENT_OVER,
		/** Closing the menu and right-clicking the table to go again. */
		REOPENING,
	}

	private final Setting.Num clickMs = numSetting("Click delay",
			"Shortest wait between two menu clicks", 300, 75, 1000, 25, "ms");
	private final Setting.Num serums = numSetting("Serums drunk",
			"Metaphysical Serums you have used; each one buys a round of extra depth", 0, 0, 3, 1, "");
	private final Setting.Bool maxXp = boolSetting("Push for max XP",
			"Play Chronomatron to round 15 and Ultrasequencer to 20 instead of banking early", false);
	private final Setting.Bool reopen = boolSetting("Reopen the table",
			"Right-click the table again after each experiment to keep the loop running", true);

	private final Timing gate = new Timing();
	private final SuperpairsBoard board = new SuperpairsBoard(BOARD_FIRST, BOARD_LAST);
	private State state = State.IDLE;

	/** Board slots to click, in order, for the pattern games. */
	private final List<Integer> chronoOrder = new ArrayList<>();
	private final Map<Integer, Integer> ultraOrder = new HashMap<>();
	/** How far into that order we have got this round. */
	private int answered;
	private boolean ultraCaptured;
	private String lastControl = "";
	/** The Superpairs button turned over this turn, or -1 between turns. */
	private int firstPick = -1;
	private boolean rewardsClaimed;
	/** Set when the top Chronomatron stake was taken, which runs deeper. */
	private boolean topStake;

	public AutoExperiments() {
		super("AutoExperiments", Category.QOL,
				"Plays the Experimentation Table's three minigames", GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public void tick(Minecraft mc) {
		if (state == State.REOPENING) {
			reopenTable(mc);
			return;
		}
		if (Containers.open(mc) == null) {
			return; // between menus: nothing to read, nothing to click
		}
		AbstractContainerMenu menu = Containers.open(mc).getMenu();
		String title = Containers.title(mc);
		enter(detect(title));

		switch (state) {
			case CHOOSING -> {
				if (sixRow(mc, menu)) {
					choose(mc, menu, title);
				}
			}
			case CHRONOMATRON -> {
				if (sixRow(mc, menu)) {
					chronomatron(mc, menu);
				}
			}
			case ULTRASEQUENCER -> {
				if (sixRow(mc, menu)) {
					ultrasequencer(mc, menu);
				}
			}
			case SUPERPAIRS -> {
				if (sixRow(mc, menu)) {
					superpairs(mc, menu);
				}
			}
			case SUPERPAIRS_REWARDS -> claimRewards(mc, menu);
			case EXPERIMENT_OVER -> startReopen();
			default -> {
			}
		}
	}

	@Override
	protected void onToggle() {
		state = State.IDLE;
		reset();
		gate.clear();
	}

	// ---- state ----

	private State detect(String title) {
		if (title.equals("Experiment Over")) {
			return State.EXPERIMENT_OVER;
		}
		if (title.startsWith("Chronomatron (")) {
			return State.CHRONOMATRON;
		}
		if (title.startsWith("Ultrasequencer (")) {
			return State.ULTRASEQUENCER;
		}
		if (title.startsWith("Superpairs (")) {
			return State.SUPERPAIRS;
		}
		if (title.equals("Superpairs Rewards")) {
			return State.SUPERPAIRS_REWARDS;
		}
		// the stake screens are titled e.g. "Chronomatron Stakes"
		if (title.equals("Experimentation Table") || title.endsWith("Stakes")) {
			return State.CHOOSING;
		}
		return State.IDLE;
	}

	private void enter(State next) {
		if (next == state) {
			return;
		}
		state = next;
		reset();
		schedule(); // a menu that just opened gets the pause a person needs to read it
	}

	private void reset() {
		chronoOrder.clear();
		ultraOrder.clear();
		board.clear();
		answered = 0;
		ultraCaptured = false;
		lastControl = "";
		firstPick = -1;
		rewardsClaimed = false;
	}

	// ---- the table ----

	private void choose(Minecraft mc, AbstractContainerMenu menu, String title) {
		if (!gate.ready()) {
			return;
		}
		if (title.endsWith("Stakes")) {
			// checked first: on a stake screen the slot numbers below hold stake
			// buttons, and their lore would be read as the table's own
			selectStake(mc, menu, title);
			return;
		}
		// Both of these want XP levels to get past. Spending the player's currency
		// is their call, so the macro says what it hit and stops.
		if (Containers.itemAt(menu, RENEW_SLOT).getHoverName().getString().contains("Renew Experiments")) {
			stop(mc, "out of experiments — renew them yourself");
			return;
		}
		if (Containers.loreContains(menu, SUPERPAIRS_BUTTON, "Experiments on cooldown!")) {
			stop(mc, "experiments are on cooldown");
			return;
		}
		if (!experimentDone(menu, CHRONOMATRON_ADDON)) {
			clickButton(mc, menu, CHRONOMATRON_BUTTON);
		} else if (!experimentDone(menu, ULTRASEQUENCER_ADDON)) {
			clickButton(mc, menu, ULTRASEQUENCER_BUTTON);
		} else {
			clickButton(mc, menu, SUPERPAIRS_BUTTON);
		}
	}

	private void selectStake(Minecraft mc, AbstractContainerMenu menu, String title) {
		boolean chronomatron = title.startsWith("Chronomatron");
		int[] stakes = chronomatron ? CHRONOMATRON_STAKES
				: title.startsWith("Ultrasequencer") ? ULTRASEQUENCER_STAKES
				: title.startsWith("Superpairs") ? SUPERPAIRS_STAKES
				: null;
		if (stakes == null) {
			return;
		}
		for (int slot : stakes) {
			if (Containers.itemAt(menu, slot).isEmpty()
					|| Containers.loreContains(menu, slot, "Enchanting level too low!")
					|| Containers.loreContains(menu, slot, "Not enough experience!")) {
				continue;
			}
			topStake = chronomatron && slot == CHRONOMATRON_STAKES[0];
			clickButton(mc, menu, slot);
			return;
		}
		stop(mc, "no stake here we can take");
	}

	/** Whether that experiment's add-on says it is finished or was never unlocked. */
	private static boolean experimentDone(AbstractContainerMenu menu, int slot) {
		return Containers.itemAt(menu, slot).isEmpty()
				|| Containers.loreContains(menu, slot, "Experiment completed")
				|| Containers.loreContains(menu, slot, "Add-on locked!");
	}

	// ---- Chronomatron: repeat a growing sequence of flashing buttons ----

	private void chronomatron(Minecraft mc, AbstractContainerMenu menu) {
		String control = control(menu);
		int round = round(menu);
		int depth = depth(9, 12, 15);
		if (round > 0 && round - 1 >= depth) {
			bank(mc, "banked Chronomatron at round " + round);
			return;
		}
		// the round number is the length the sequence has grown to; before the
		// server sends one, assume it grew by the usual single step
		int wanted = Math.min(depth, round > 0 ? round : chronoOrder.size() + 1);

		if (answering(control) && chronoOrder.size() < wanted) {
			// still learning: the one enchanted-looking button is the newest note
			answered = 0;
			int lit = firstGlinting(menu);
			if (lit >= 0) {
				chronoOrder.add(lit);
			}
		} else if (answering(control) && chronoOrder.size() > answered && gate.ready()) {
			clickButton(mc, menu, chronoOrder.get(answered));
			answered++;
		}
		if (remembering(control) && !chronoOrder.isEmpty() && answered >= chronoOrder.size()) {
			answered = 0; // the sequence is replaying, so the answer starts over
		}
	}

	/** The first board button drawn with an enchantment glint, or -1. */
	private static int firstGlinting(AbstractContainerMenu menu) {
		for (int slot = BOARD_FIRST; slot <= BOARD_LAST; slot++) {
			if (Containers.itemAt(menu, slot).hasFoil()) {
				return slot;
			}
		}
		return -1;
	}

	// ---- Ultrasequencer: the whole numbered pattern is shown at once ----

	private void ultrasequencer(Minecraft mc, AbstractContainerMenu menu) {
		String control = control(menu);
		int depth = depth(7, 9, 20);

		// the pattern is on screen only while the control says to remember it, and
		// the last board slot filling in is what says the board finished drawing
		if (remembering(control) && !ultraCaptured && !Containers.itemAt(menu, BOARD_LAST).isEmpty()) {
			capturePattern(menu);
			ultraCaptured = true;
			answered = 0;
			if (ultraOrder.size() > depth) {
				bank(mc, "banked Ultrasequencer before round " + ultraOrder.size());
				return;
			}
		}
		if (answering(control) && ultraCaptured && gate.ready() && ultraOrder.containsKey(answered)) {
			clickButton(mc, menu, ultraOrder.get(answered));
			answered++;
		}
		// back to remembering after answering means a new round, so learn it afresh
		if (remembering(control) && lastControl.startsWith(TIMER)) {
			ultraCaptured = false;
		}
		lastControl = control;
	}

	/** Read the numbered panes off the board; their stack size is their position. */
	private void capturePattern(AbstractContainerMenu menu) {
		ultraOrder.clear();
		for (int slot = BOARD_FIRST; slot <= BOARD_LAST; slot++) {
			ItemStack stack = Containers.itemAt(menu, slot);
			if (!stack.isEmpty() && stack.getHoverName().getString().trim().matches("\\d+")) {
				ultraOrder.put(stack.getCount() - 1, slot);
			}
		}
	}

	// ---- Superpairs: memory ----

	private void superpairs(Minecraft mc, AbstractContainerMenu menu) {
		board.observe(menu); // every tick, gate or no gate: cards show only briefly
		if (!gate.ready()) {
			return;
		}
		if (firstPick < 0) {
			int open = board.knownPair(menu);
			if (open < 0) {
				open = board.unseen(menu);
			}
			if (open < 0) {
				open = board.anyFaceDown(menu, -1);
			}
			if (open >= 0) {
				clickButton(mc, menu, open);
				firstPick = open;
			}
			return;
		}
		if (!board.seen(firstPick)) {
			return; // the card we turned hasn't come back from the server yet
		}
		int second = board.twinOf(menu, firstPick);
		if (second < 0) {
			// no match to take, so spend the second click learning a new card
			second = board.unseen(menu);
		}
		if (second < 0) {
			second = board.anyFaceDown(menu, firstPick);
		}
		if (second >= 0) {
			clickButton(mc, menu, second);
		}
		firstPick = -1;
	}

	private void claimRewards(Minecraft mc, AbstractContainerMenu menu) {
		if (rewardsClaimed) {
			startReopen();
			return;
		}
		if (!gate.ready() || !Containers.isContainerSlot(mc, menu, REWARD_SLOT)) {
			return;
		}
		if (Containers.loreContains(menu, REWARD_SLOT, "Click to claim rewards")) {
			clickButton(mc, menu, REWARD_SLOT);
			rewardsClaimed = true;
		}
	}

	// ---- the loop ----

	/**
	 * Close the menu, keeping whatever the run earned, and go round again. Playing
	 * on past the depth the stake was bought for risks the round instead.
	 */
	private void bank(Minecraft mc, String why) {
		say(mc, why);
		mc.player.closeContainer();
		startReopen();
	}

	private void startReopen() {
		state = State.REOPENING;
		reset();
		schedule();
	}

	private void reopenTable(Minecraft mc) {
		if (!gate.ready()) {
			return;
		}
		if (!reopen.get()) {
			state = State.IDLE;
			return;
		}
		if (Containers.open(mc) != null) {
			mc.player.closeContainer();
			schedule();
			return;
		}
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			say(mc, "look at the table to keep going");
			state = State.IDLE;
			return;
		}
		mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
		mc.player.swing(InteractionHand.MAIN_HAND);
		state = State.IDLE;
		schedule();
	}

	private void stop(Minecraft mc, String why) {
		say(mc, why);
		mc.player.closeContainer();
		state = State.IDLE;
		if (enabled()) {
			toggle(mc);
		}
	}

	// ---- helpers ----

	/**
	 * How many rounds to play before banking. Every slot index and stake here is
	 * from a six-row layout, and the depth a run survives is set by the stake it
	 * was bought at plus a round for each serum already drunk.
	 */
	private int depth(int normal, int topStakeDepth, int maxXpDepth) {
		if (maxXp.get()) {
			return maxXpDepth;
		}
		return (topStake ? topStakeDepth : normal) + (int) Math.round(serums.get());
	}

	private static String control(AbstractContainerMenu menu) {
		return Containers.itemAt(menu, CONTROL_SLOT).getHoverName().getString();
	}

	/** The pattern is playing and must be watched, not answered. */
	private static boolean remembering(String control) {
		return control.equals(REMEMBER);
	}

	/** The clock is running: the board wants the answer clicked back. */
	private static boolean answering(String control) {
		return control.startsWith(TIMER);
	}

	private static int round(AbstractContainerMenu menu) {
		Matcher matcher = ROUND.matcher(Containers.itemAt(menu, ROUND_SLOT).getHoverName().getString());
		return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
	}

	/**
	 * True only in a six-row chest. A slot index taken from one lands in the
	 * player's own backpack on anything smaller, so never click without this.
	 */
	private static boolean sixRow(Minecraft mc, AbstractContainerMenu menu) {
		return Containers.isContainerSlot(mc, menu, LAST_SLOT);
	}

	/** Hypixel's menu buttons take a middle click without the pick-up a left click has. */
	private void clickButton(Minecraft mc, AbstractContainerMenu menu, int slot) {
		Containers.middleClick(mc, menu, slot);
		schedule();
	}

	private void schedule() {
		long floor = Math.round(clickMs.get());
		gate.schedule(floor, floor + CLICK_SPREAD_MS);
	}

	private void say(Minecraft mc, String message) {
		mc.player.sendSystemMessage(Component.literal("Hinekora ▸ AutoExperiments: " + message));
	}
}
