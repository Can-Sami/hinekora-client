package dev.hinekora.feature.skills;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Containers;
import dev.hinekora.util.Timing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;

/**
 * Plays Hypixel SkyBlock's Melody's Harp. The minigame is a chest GUI titled
 * "Harp - ..." whose seven key slots turn into quartz blocks the moment a note
 * has to be played; this middle-clicks each one as it lights up.
 *
 * <p>It acts only while the harp GUI is open and only clicks inside it, so it
 * never touches the world and stops dead the moment the menu closes.
 *
 * <p>Presses are edge-triggered off a snapshot of the key row rather than fired
 * every tick, so a note that stays lit gets exactly one click instead of a
 * stream of them, and each press waits out a millisecond range rather than a
 * fixed tick count.
 */
public class AutoHarp extends Feature {
	private static final String HARP_TITLE = "Harp";
	/** Melody's board is a 6-row chest; the seven keys sit in the fifth row. */
	private static final int FIRST_KEY_SLOT = 37;
	private static final int KEYS = 7;
	/** Width of the random window above the reaction floor. */
	private static final long CLICK_SPREAD_MS = 70;
	/** Slots per chest row; the note heading for a key is one row above it. */
	private static final int ROW = 9;

	private final Setting.Num reactionMs = numSetting("Reaction delay",
			"Shortest wait between two note presses", 40, 0, 400, 10, "ms");

	private final Timing clickDelay = new Timing();
	/** One bit per key already pressed for its current lit stretch. */
	private int pressed;
	/** Whether a note was queued above each key when we last played it. */
	private final boolean[] heading = new boolean[KEYS];

	public AutoHarp() {
		super("AutoHarp", Category.QOL, "Plays Melody's Harp notes as they light up",
				GLFW.GLFW_KEY_UNKNOWN);
	}

	@Override
	public void tick(Minecraft mc) {
		AbstractContainerScreen<?> screen = Containers.open(mc);
		if (screen == null || !Containers.title(mc).startsWith(HARP_TITLE)) {
			reset();
			return;
		}
		AbstractContainerMenu menu = screen.getMenu();
		// slots.size() counts the player's own 36 slots too, so a size check alone
		// would pass on a smaller chest whose slot 43 is the player's backpack
		if (!Containers.isContainerSlot(mc, menu, FIRST_KEY_SLOT + KEYS - 1)) {
			return;
		}

		int lit = litKeys(menu);
		pressed &= lit; // a key that went dark counts as a fresh note next time it lights
		for (int key = 0; key < KEYS; key++) {
			// the note that was queued above this key has landed: allow it to be played again
			if (heading[key] && !noteFallingOnto(menu, FIRST_KEY_SLOT + key)) {
				heading[key] = false;
				pressed &= ~(1 << key);
			}
		}
		if (!clickDelay.ready()) {
			return;
		}

		int pending = lit & ~pressed;
		if (pending == 0) {
			return;
		}

		// one press per gate: the melody is single-note, and a burst of same-tick
		// clicks is the most obvious macro signature there is
		int key = Integer.numberOfTrailingZeros(pending);
		int slot = FIRST_KEY_SLOT + key;
		Containers.middleClick(mc, menu, slot);
		// Always mark it pressed. The click changes nothing client-side, so the key stays
		// quartz until the server reacts a round-trip later; leaving the bit clear to allow
		// a repeated note would instead re-click this same key every gate until then.
		pressed |= 1 << key;
		// A note falling onto the key relights it with no dark frame in between, which the
		// pressed &= lit clear would otherwise miss, so track the heading and release the
		// bit when that note lands or moves on.
		heading[key] = noteFallingOnto(menu, slot);
		long floor = Math.round(reactionMs.get());
		clickDelay.schedule(floor, floor + CLICK_SPREAD_MS);
	}

	@Override
	protected void onToggle() {
		reset();
		clickDelay.clear();
	}

	/** Forget the board; the next time the GUI opens every lit key is a fresh note. */
	private void reset() {
		pressed = 0;
		Arrays.fill(heading, false);
	}

	/** Bit set of the key slots currently showing quartz, i.e. "press me now". */
	private static int litKeys(AbstractContainerMenu menu) {
		int lit = 0;
		for (int key = 0; key < KEYS; key++) {
			if (Containers.itemAt(menu, FIRST_KEY_SLOT + key).is(Items.QUARTZ_BLOCK)) {
				lit |= 1 << key;
			}
		}
		return lit;
	}

	/** Whether the row above the key still holds a wool note heading for it. */
	private static boolean noteFallingOnto(AbstractContainerMenu menu, int slot) {
		return Containers.itemAt(menu, slot - ROW).is(ItemTags.WOOL);
	}
}
