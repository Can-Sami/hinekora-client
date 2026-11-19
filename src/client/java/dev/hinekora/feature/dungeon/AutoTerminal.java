package dev.hinekora.feature.dungeon;

import de.hysky.skyblocker.skyblock.dungeon.terminal.SameColorTerminal;
import de.hysky.skyblocker.skyblock.dungeon.terminal.TerminalSolver;
import de.hysky.skyblocker.skyblock.item.slottext.SlotText;
import de.hysky.skyblocker.utils.container.ContainerSolver;
import de.hysky.skyblocker.utils.container.ContainerSolverManager;
import de.hysky.skyblocker.utils.render.gui.ColorHighlight;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Containers;
import dev.hinekora.util.Timing;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.StringJoiner;

/**
 * Clicks what Skyblocker's dungeon terminal solvers highlight. The solving —
 * which colour, which letter, which pane comes next — stays in Skyblocker;
 * this only turns its answer into clicks, one at a time, waiting for the server
 * to redraw the menu between them so a slow redraw never gets a second click
 * that would undo the first.
 *
 * <p>Every terminal but one is read off the highlights: the first that is not
 * a "done" or "wrong" colour is the next click. "Change all to same color" has
 * no highlights; Skyblocker writes the click count on each pane instead, with
 * the sign giving the direction, so that one is read off the slot text.
 */
public class AutoTerminal extends Feature {
	private static final String SKYBLOCKER = "skyblocker";
	private static final int LEFT = 0;
	private static final int RIGHT = 1;
	/** A menu that just opened gets the pause a person needs to read it. */
	private static final long MENU_READ_MIN_MS = 350;
	private static final long MENU_READ_MAX_MS = 650;
	/** Longest to wait for the server to redraw after a click before clicking on regardless. */
	private static final long REDRAW_MS = 600;
	/** Jitter around the click delay setting. */
	private static final double JITTER = 0.3;

	private final Setting.Num clickDelay = numSetting("Click delay",
			"Pause between clicks; jittered either way", 180, 80, 500, 10, "ms");

	private final Timing gate = new Timing();
	private final Timing redraw = new Timing();
	/**
	 * The terminal being solved, by title: Hypixel redraws a terminal after every
	 * click as a brand-new window, so the window id cannot tell a redraw from a
	 * new terminal, and only a new terminal gets the reading pause.
	 */
	private String terminal;
	/** The container's contents when we last clicked; unchanged means not redrawn yet. */
	private String lastSeen;

	public AutoTerminal() {
		super("AutoTerminal", Category.DUNGEON,
				"Clicks the slots Skyblocker's terminal solvers highlight", org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN);
	}

	/**
	 * Not in the sense the stand-downs care about: it acts only inside a menu the
	 * player opened, and a dungeon teleports the player on its own schedule —
	 * start, boss, death — so the world-change stand-down and the teleport
	 * watchdog would only ever switch it off wrongly.
	 */
	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public void tick(Minecraft mc) {
		AbstractContainerScreen<?> screen = Containers.open(mc);
		if (screen == null) {
			terminal = null;
			return;
		}
		if (!FabricLoader.getInstance().isModLoaded(SKYBLOCKER)) {
			say(mc, "AutoTerminal needs Skyblocker's terminal solvers — install Skyblocker");
			toggle(mc);
			return;
		}
		AbstractContainerMenu menu = screen.getMenu();
		String title = Containers.title(mc);
		if (!title.equals(terminal)) {
			terminal = title;
			lastSeen = null;
			gate.schedule(MENU_READ_MIN_MS, MENU_READ_MAX_MS);
		}
		if (!gate.ready()) {
			return;
		}
		String seen = contents(menu);
		if (seen.equals(lastSeen) && !redraw.ready()) {
			return; // our last click has not shown up yet; a second one would undo it
		}
		Click click = Solvers.next(menu);
		if (click == null) {
			return;
		}
		Containers.click(mc, menu, click.slot(), click.button(), ContainerInput.PICKUP);
		lastSeen = seen;
		double delay = clickDelay.get();
		gate.schedule((long) (delay * (1 - JITTER)), (long) (delay * (1 + JITTER)));
		redraw.schedule(REDRAW_MS, REDRAW_MS);
	}

	@Override
	protected void onToggle() {
		terminal = null;
		lastSeen = null;
		gate.clear();
		redraw.clear();
	}

	/** What the container holds, coarse enough to change on any redraw that matters. */
	private static String contents(AbstractContainerMenu menu) {
		StringJoiner joiner = new StringJoiner(",");
		for (Slot slot : chestSlots(menu)) {
			ItemStack stack = slot.getItem();
			joiner.add(stack.getItem().toString() + stack.getCount() + (stack.hasFoil() ? "*" : ""));
		}
		return joiner.toString();
	}

	/** The chest's own slots, which is what Skyblocker hands its solvers. */
	private static List<Slot> chestSlots(AbstractContainerMenu menu) {
		return menu instanceof ChestMenu chest ? menu.slots.subList(0, chest.getRowCount() * 9) : List.of();
	}

	private record Click(int slot, int button) {
	}

	/**
	 * The one place Skyblocker's classes are touched, so a client without the mod
	 * never loads them: the check in tick() runs before anything in here does.
	 */
	private static final class Solvers {
		private static final int GRAY = ColorHighlight.gray(0).color();
		private static final int RED = ColorHighlight.red(0).color();
		private static final int YELLOW = ColorHighlight.yellow(0).color();

		static Click next(AbstractContainerMenu menu) {
			ContainerSolver solver = ContainerSolverManager.getCurrentSolver();
			List<Slot> slots = chestSlots(menu);
			if (!(solver instanceof TerminalSolver) || slots.isEmpty()) {
				return null;
			}
			List<ColorHighlight> highlights = solver.getColors(ContainerSolverManager.slotMap(slots));
			if (solver instanceof SameColorTerminal same) {
				return sameColor(same, slots); // getColors above is what computes its click map
			}
			// Order lists its panes next-first in its own shades of green; the rest mark
			// the next click green and what is done or wrong in the other colours
			for (ColorHighlight highlight : highlights) {
				if (highlight.color() != GRAY && highlight.color() != RED && highlight.color() != YELLOW) {
					return new Click(highlight.slot(), LEFT);
				}
			}
			return null;
		}

		/** Skyblocker writes the clicks left on each pane; left clicks are positive, right negative. */
		private static Click sameColor(SameColorTerminal same, List<Slot> slots) {
			for (Slot slot : slots) {
				for (SlotText text : same.getText(slot, slot.getItem(), slot.index)) {
					int clicks = parse(text.text().getString());
					if (clicks != 0) {
						return new Click(slot.index, clicks > 0 ? LEFT : RIGHT);
					}
				}
			}
			return null;
		}

		private static int parse(String text) {
			try {
				return Integer.parseInt(text.trim());
			} catch (NumberFormatException e) {
				return 0; // not a click count; some other slot text
			}
		}
	}

	private void say(Minecraft mc, String message) {
		mc.player.sendSystemMessage(Component.literal("Hinekora ▸ " + message));
	}
}
