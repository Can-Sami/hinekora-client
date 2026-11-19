package dev.hinekora.feature;

/** Groups features in the settings menu. Order here is the order shown. */
public enum Category {
	MINING("Mining"),
	FARMING("Farming"),
	FORAGING("Foraging"),
	FISHING("Fishing"),
	COMBAT("Combat"),
	DUNGEON("Dungeon"),
	VISUAL("Visual"),
	QOL("QoL");

	public final String label;

	Category(String label) {
		this.label = label;
	}
}
