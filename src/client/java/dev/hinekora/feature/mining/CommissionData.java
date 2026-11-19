package dev.hinekora.feature.mining;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;

/**
 * Where the Dwarven Mines commissions are done and who pays for them, ported
 * from V5's table.
 *
 * <p>Every coordinate here came from that repo and none of it has been checked
 * against the live game. A wrong one sends the walker somewhere useless rather
 * than breaking anything, and the fix is to stand in the right spot and record
 * a route instead — which is why {@link CommissionMacro} lets a recorded route
 * override the table.
 */
public final class CommissionData {
	/** What the commission wants done, which decides who finishes it. */
	public enum Kind { MINING, SLAYER }

	/**
	 * One commission the tab list can name. Matching is by fragment because the
	 * tab shows the commission with its progress appended.
	 */
	public record Job(List<String> names, Kind kind, List<Vec3> spots) {
		public boolean matches(String tabName) {
			String haystack = tabName.toLowerCase(Locale.ROOT);
			return names.stream().anyMatch(name -> haystack.contains(name.toLowerCase(Locale.ROOT)));
		}
	}

	/** The emissaries that hand out and take back commissions; the King is first. */
	public static final List<Vec3> EMISSARIES = List.of(
			new Vec3(129, 195, 196),
			new Vec3(42, 134, 22),
			new Vec3(171, 149, 31),
			new Vec3(-73, 152, -11),
			new Vec3(-133, 173, -51),
			new Vec3(-38, 199, -132),
			new Vec3(58, 197, -9));

	/**
	 * What mithril and titanium look like in the Dwarven Mines, per SkyHanni's
	 * OreBlock table. Both always: titanium only shows up inside regenerating
	 * mithril, so a titanium commission is dug by mining the mithril around it.
	 */
	public static final List<Block> ORES = List.of(
			Blocks.WOOL.gray(), Blocks.DYED_TERRACOTTA.cyan(),
			Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE,
			Blocks.WOOL.lightBlue(),
			Blocks.POLISHED_DIORITE);

	/** Names of the drops worth selling rather than carrying. */
	public static final List<String> TRASH = List.of(
			"Mithril", "Titanium", "Rune", "Glacite", "Goblin", "Cobblestone", "Stone");

	public static final List<Job> JOBS = List.of(
			new Job(List.of("Royal Mines Titanium", "Royal Mines Mithril"), Kind.MINING,
					List.of(new Vec3(141, 151, 24), new Vec3(173, 149, 70), new Vec3(166, 148, 90))),
			new Job(List.of("Cliffside Veins Mithril", "Cliffside Veins Titanium"), Kind.MINING,
					List.of(new Vec3(46, 134, 11), new Vec3(25, 128, 27), new Vec3(10, 127, 37))),
			new Job(List.of("Upper Mines Titanium", "Upper Mines Mithril"), Kind.MINING,
					List.of(new Vec3(-113, 166, -75), new Vec3(-125, 170, -76), new Vec3(-78, 187, -74))),
			new Job(List.of("Rampart's Quarry Titanium", "Rampart's Quarry Mithril"), Kind.MINING,
					List.of(new Vec3(-87, 146, -14), new Vec3(-118, 149, -31), new Vec3(-116, 149, -25))),
			new Job(List.of("Lava Springs Mithril", "Lava Springs Titanium"), Kind.MINING,
					List.of(new Vec3(50, 197, -26), new Vec3(42, 197, -20))),
			new Job(List.of("Goblin Slayer"), Kind.SLAYER,
					List.of(new Vec3(-130, 145, 147))),
			new Job(List.of("Glacite Walker Slayer", "Mines Slayer"), Kind.SLAYER,
					List.of(new Vec3(0, 127, 157))),
			new Job(List.of("Treasure Hoarder Puncher"), Kind.SLAYER,
					List.of(new Vec3(-117, 204, -56))));

	private CommissionData() {
	}

	/** The table entry a tab-list line names, or null when nothing matches. */
	public static Job find(String tabName) {
		return JOBS.stream().filter(job -> job.matches(tabName)).findFirst().orElse(null);
	}

	/** The mob names to fight for a slayer commission, reusing the shared presets. */
	public static String presetFor(Job job) {
		String first = job.names().getFirst().toLowerCase(Locale.ROOT);
		if (first.contains("goblin")) {
			return "goblins";
		}
		if (first.contains("glacite") || first.contains("mines slayer")) {
			return "icewalkers";
		}
		return "treasure";
	}
}
