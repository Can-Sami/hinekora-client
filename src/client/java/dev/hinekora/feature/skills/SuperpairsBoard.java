package dev.hinekora.feature.skills;

import dev.hinekora.util.Containers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What has been seen on one Superpairs board. The game is plain memory: every
 * reward sits under two buttons, turning one over shows it for a moment, and a
 * turn that matches leaves both face up for good.
 *
 * <p>The board is re-read from the menu every tick rather than tracked through
 * our own clicks, so a click the server dropped, a reward another player's lag
 * revealed, or a mis-timed guess all correct themselves on the next look.
 */
final class SuperpairsBoard {
	/** What the still-face-down buttons are renamed to once one has been turned over. */
	private static final String SECOND_CLICK = "Click a second button!";

	/** Slot to reward, for every button that has been face up at least once. */
	private final Map<Integer, String> seen = new HashMap<>();
	private final int first;
	private final int last;

	SuperpairsBoard(int first, int last) {
		this.first = first;
		this.last = last;
	}

	void clear() {
		seen.clear();
	}

	/** Take in whatever the board is showing right now. */
	void observe(AbstractContainerMenu menu) {
		for (int slot = first; slot <= last; slot++) {
			String reward = rewardAt(menu, slot);
			if (reward != null) {
				seen.put(slot, reward);
			}
		}
	}

	boolean seen(int slot) {
		return seen.containsKey(slot);
	}

	/**
	 * A face-down button whose twin is also face down and already known — the
	 * free pair, worth taking before spending a turn on a guess.
	 */
	int knownPair(AbstractContainerMenu menu) {
		for (int slot = first; slot <= last; slot++) {
			if (faceDown(menu, slot) && twinOf(menu, slot) >= 0) {
				return slot;
			}
		}
		return -1;
	}

	/** The face-down button holding the same reward as this one, or -1. */
	int twinOf(AbstractContainerMenu menu, int slot) {
		String reward = seen.get(slot);
		if (reward == null) {
			return -1;
		}
		for (int other = first; other <= last; other++) {
			if (other != slot && reward.equals(seen.get(other)) && faceDown(menu, other)) {
				return other;
			}
		}
		return -1;
	}

	/**
	 * A button nobody has turned over yet, picked at random. Sweeping the grid in
	 * index order would find the pairs just as fast and read as a machine doing
	 * it; there is nothing to gain from being tidy about which unknown to open.
	 */
	int unseen(AbstractContainerMenu menu) {
		return pick(menu, -1, true);
	}

	/** Any face-down button other than {@code except}, when nothing better is left. */
	int anyFaceDown(AbstractContainerMenu menu, int except) {
		return pick(menu, except, false);
	}

	private int pick(AbstractContainerMenu menu, int except, boolean onlyUnseen) {
		List<Integer> candidates = new ArrayList<>();
		for (int slot = first; slot <= last; slot++) {
			if (slot != except && faceDown(menu, slot) && !(onlyUnseen && seen.containsKey(slot))) {
				candidates.add(slot);
			}
		}
		return candidates.isEmpty() ? -1
				: candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
	}

	/** True if the slot is a button that can still be clicked to reveal something. */
	private static boolean faceDown(AbstractContainerMenu menu, int slot) {
		ItemStack stack = Containers.itemAt(menu, slot);
		return stack.is(Items.STAINED_GLASS.cyan())
				|| stack.getHoverName().getString().equals(SECOND_CLICK);
	}

	/**
	 * The reward showing in this slot, or null while it is face down. Identity is
	 * the item plus its name: two halves of a pair are the same on both counts,
	 * and two different books are not.
	 */
	private static String rewardAt(AbstractContainerMenu menu, int slot) {
		ItemStack stack = Containers.itemAt(menu, slot);
		if (stack.isEmpty() || faceDown(menu, slot) || stack.is(Items.STAINED_GLASS_PANE.black())) {
			return null;
		}
		return BuiltInRegistries.ITEM.getKey(stack.getItem()) + "|" + stack.getHoverName().getString();
	}
}
