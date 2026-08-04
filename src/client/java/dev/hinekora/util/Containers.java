package dev.hinekora.util;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

/**
 * Clicking things inside an open chest GUI, the way the menu macros need
 * (harp notes, minion collect buttons, anvil fusions). Everything here goes
 * through the vanilla container-input path, so the server sees the same
 * packets a real click produces.
 */
public final class Containers {
	private Containers() {
	}

	/** The open container screen, or null if the player isn't in one. */
	public static AbstractContainerScreen<?> open(Minecraft mc) {
		return mc.screen instanceof AbstractContainerScreen<?> screen ? screen : null;
	}

	/** The open container's title, or an empty string. */
	public static String title(Minecraft mc) {
		AbstractContainerScreen<?> screen = open(mc);
		return screen == null ? "" : screen.getTitle().getString();
	}

	/** Stack in a container slot, or empty if the index is out of range. */
	public static ItemStack itemAt(AbstractContainerMenu menu, int slot) {
		return slot >= 0 && slot < menu.slots.size() ? menu.getSlot(slot).getItem() : ItemStack.EMPTY;
	}

	/**
	 * True if the slot belongs to the opened container rather than to the
	 * player's own inventory. Slot indices are only meaningful relative to a
	 * menu's size, so a hardcoded index taken from a six-row layout lands in
	 * the player's backpack on a smaller one — never click a slot without this.
	 */
	public static boolean isContainerSlot(Minecraft mc, AbstractContainerMenu menu, int slot) {
		return slot >= 0 && slot < menu.slots.size()
				&& menu.getSlot(slot).container != mc.player.getInventory();
	}

	/** Index of the first slot whose item name contains the text, or -1. */
	public static int findByName(AbstractContainerMenu menu, String contains) {
		String needle = contains.toLowerCase();
		for (int i = 0; i < menu.slots.size(); i++) {
			ItemStack stack = menu.getSlot(i).getItem();
			if (!stack.isEmpty() && stack.getHoverName().getString().toLowerCase().contains(needle)) {
				return i;
			}
		}
		return -1;
	}

	/** Left-click a slot. */
	public static void click(Minecraft mc, AbstractContainerMenu menu, int slot) {
		click(mc, menu, slot, 0, ContainerInput.PICKUP);
	}

	/**
	 * Middle-click a slot. Hypixel's menu minigames (the harp especially) read
	 * this as "press this key" without the pick-up semantics a left click has.
	 */
	public static void middleClick(Minecraft mc, AbstractContainerMenu menu, int slot) {
		click(mc, menu, slot, 2, ContainerInput.CLONE);
	}

	public static void click(Minecraft mc, AbstractContainerMenu menu, int slot,
			int button, ContainerInput input) {
		if (mc.gameMode != null && slot >= 0 && slot < menu.slots.size()) {
			mc.gameMode.handleContainerInput(menu.containerId, slot, button, input, mc.player);
		}
	}
}
