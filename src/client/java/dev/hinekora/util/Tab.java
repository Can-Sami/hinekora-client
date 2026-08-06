package dev.hinekora.util;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;

import java.util.ArrayList;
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

	/** Every visible tab line, stripped of formatting, in display order. */
	public static List<String> lines(Minecraft mc) {
		List<String> lines = new ArrayList<>();
		if (mc.getConnection() == null) {
			return lines;
		}
		for (PlayerInfo info : mc.getConnection().getListedOnlinePlayers()) {
			if (info.getTabListDisplayName() != null) {
				lines.add(info.getTabListDisplayName().getString().trim());
			}
		}
		return lines;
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
