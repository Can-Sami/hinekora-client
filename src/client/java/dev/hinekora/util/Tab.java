package dev.hinekora.util;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reading the player list, which on a server like Hypixel is not a player list
 * at all: it is a status panel whose "players" are formatted lines carrying
 * commissions, powder counts and event timers. Anything that wants to know what
 * the server thinks is going on reads it from here.
 */
public final class Tab {
	private Tab() {
	}

	/**
	 * The order vanilla draws the list in. The connection keeps entries in a
	 * hash set with no order at all, so without this sort "the line after the
	 * header" is whichever entry happened to hash next — usually a blank one.
	 * Mirrors PlayerTabOverlay.PLAYER_COMPARATOR, which is private.
	 */
	private static final Comparator<PlayerInfo> DISPLAY_ORDER = Comparator
			.<PlayerInfo>comparingInt(info -> -info.getTabListOrder())
			.thenComparingInt(info -> info.getGameMode() == GameType.SPECTATOR ? 1 : 0)
			.thenComparing(info -> info.getTeam() == null ? "" : info.getTeam().getName())
			.thenComparing(info -> info.getProfile().name(), String::compareToIgnoreCase);
	/** Vanilla draws at most this many entries; the rest are never visible. */
	private static final int MAX_VISIBLE = 80;

	/** Every visible tab line, stripped of formatting, in display order. */
	public static List<String> lines(Minecraft mc) {
		if (mc.getConnection() == null) {
			return List.of();
		}
		return mc.getConnection().getListedOnlinePlayers().stream()
				.sorted(DISPLAY_ORDER)
				.limit(MAX_VISIBLE)
				.filter(info -> info.getTabListDisplayName() != null)
				.map(info -> info.getTabListDisplayName().getString().trim())
				.toList();
	}

	/** What Hypixel prints after "Area:" in the tab list, or empty when there is no such line. */
	public static String area(Minecraft mc) {
		for (String line : lines(mc)) {
			if (line.startsWith("Area: ")) {
				return line.substring("Area: ".length()).trim();
			}
		}
		return "";
	}

	/**
	 * The lines in the block that starts after {@code header} and stops at the
	 * next blank line or at {@code stopAt}. Tab sections are separated by
	 * headings rather than delimited, so a section is read by finding where the
	 * next one begins.
	 */
	public static List<String> section(Minecraft mc, String header, String stopAt) {
		List<String> lines = lines(mc);
		List<String> section = new ArrayList<>();
		int start = -1;
		for (int i = 0; i < lines.size(); i++) {
			if (lines.get(i).contains(header)) {
				start = i;
				break;
			}
		}
		if (start < 0) {
			return section;
		}
		for (int i = start + 1; i < lines.size(); i++) {
			String line = lines.get(i);
			if (line.isEmpty() || (stopAt != null && line.contains(stopAt))) {
				break;
			}
			section.add(line);
		}
		return section;
	}

	/** One commission and how far along it is, 0 to 1. */
	public record Commission(String name, double progress) {
		public boolean done() {
			return progress >= 1;
		}
	}

	/**
	 * The active commissions. Each line reads "Name: 45%" or "Name: DONE"; a line
	 * without a parseable progress is a heading or a stray and is skipped rather
	 * than guessed at.
	 */
	public static List<Commission> commissions(Minecraft mc) {
		List<Commission> found = new ArrayList<>();
		for (String line : section(mc, "Commissions:", "Powders:")) {
			int colon = line.indexOf(':');
			if (colon <= 0) {
				continue;
			}
			String name = line.substring(0, colon).trim();
			String progress = line.substring(colon + 1).trim();
			if (name.isEmpty()) {
				continue;
			}
			if (progress.contains("DONE")) {
				found.add(new Commission(name, 1));
			} else if (progress.contains("%")) {
				try {
					found.add(new Commission(name,
							Double.parseDouble(progress.replace("%", "").trim()) / 100));
				} catch (NumberFormatException ignored) {
					// a percentage the server formatted some other way; not ours to guess
				}
			}
		}
		return found;
	}
}
