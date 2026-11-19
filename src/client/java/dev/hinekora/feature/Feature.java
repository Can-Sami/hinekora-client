package dev.hinekora.feature;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A toggleable client-side feature. Subclasses implement per-tick behavior and
 * declare their settings with {@link #boolSetting}/{@link #numSetting}; keybind
 * registration, toggle feedback and the settings menu are handled elsewhere.
 */
public abstract class Feature {
	private final String name;
	private final String description;
	private final Category category;
	private final KeyMapping keybind;
	private final List<Setting<?>> settings = new ArrayList<>();
	private boolean enabled;

	protected Feature(String name, Category category, String description, int defaultKey) {
		this.name = name;
		this.category = category;
		this.description = description;
		// A macro must never come back by itself, so enabled state is deliberately not
		// saved. A safety net is the opposite: it starts on every launch, and turning
		// it off is a thing you do for this session only.
		this.enabled = defaultEnabled();
		// ponytail: vanilla MISC category; make a custom "Hinekora" category once there are enough features
		this.keybind = new KeyMapping(
				"key.hinekora." + name.toLowerCase().replace(' ', '_'),
				InputConstants.Type.KEYSYM,
				defaultKey,
				KeyMapping.Category.MISC);
	}

	public String name() {
		return name;
	}

	public Category category() {
		return category;
	}

	/** One short line describing what the feature does; shown in the menu. */
	public String description() {
		return description;
	}

	public List<Setting<?>> settings() {
		return Collections.unmodifiableList(settings);
	}

	protected Setting.Bool boolSetting(String name, String description, boolean defaultValue) {
		Setting.Bool setting = new Setting.Bool(name, description, defaultValue);
		settings.add(setting);
		return setting;
	}

	protected Setting.Blocks blockSetting(String name, String description) {
		Setting.Blocks setting = new Setting.Blocks(name, description);
		settings.add(setting);
		return setting;
	}

	protected Setting.Choice choiceSetting(String name, String description,
			List<Setting.Choice.Option> options) {
		Setting.Choice setting = new Setting.Choice(name, description, options, options.getFirst().name());
		settings.add(setting);
		return setting;
	}

	protected Setting.Names nameSetting(String name, String description) {
		Setting.Names setting = new Setting.Names(name, description);
		settings.add(setting);
		return setting;
	}

	/** See {@link Setting.Pick}: {@code items} is read every frame, {@code rename} may be null. */
	protected Setting.Pick pickSetting(String name, String description,
			java.util.function.Supplier<List<Setting.Pick.Item>> items,
			java.util.function.BiPredicate<String, String> rename) {
		Setting.Pick setting = new Setting.Pick(name, description, items, rename);
		settings.add(setting);
		return setting;
	}

	protected Setting.Action actionSetting(String name, String description, Runnable run) {
		Setting.Action setting = new Setting.Action(name, description, run);
		settings.add(setting);
		return setting;
	}

	protected Setting.Num numSetting(String name, String description, double defaultValue,
			double min, double max, double step, String unit) {
		Setting.Num setting = new Setting.Num(name, description, defaultValue, min, max, step, unit);
		settings.add(setting);
		return setting;
	}

	/** A per-block copy of {@code fallback} for the blocks on {@code source}; declare it after both. */
	protected Setting.PerBlock perBlockSetting(String name, String description, Setting.Blocks source,
			Setting.Num fallback) {
		Setting.PerBlock setting = new Setting.PerBlock(name, description, source, fallback);
		settings.add(setting);
		return setting;
	}

	public KeyMapping keybind() {
		return keybind;
	}

	public boolean enabled() {
		return enabled;
	}

	public void toggle(Minecraft mc) {
		enabled = !enabled;
		onToggle();
		if (mc.player != null) {
			mc.player.sendOverlayMessage(
					Component.literal("Hinekora ▸ " + name + (enabled ? " ON" : " OFF")));
		}
	}

	/**
	 * Whether this feature steers the camera while enabled. Two features aiming
	 * the same view would only fight, so the ones that can yield check this.
	 */
	public boolean drivesView() {
		return false;
	}

	/** Whether some other enabled feature is steering the camera right now. */
	public final boolean otherDrivesView() {
		for (Feature feature : dev.hinekora.HinekoraClient.FEATURES) {
			if (feature != this && feature.enabled() && feature.drivesView()) {
				return true;
			}
		}
		return false;
	}

	/** Whether this feature is on when the game starts. See the constructor. */
	public boolean defaultEnabled() {
		return false;
	}

	/**
	 * Whether this feature acts in the world on the player's behalf. Purely
	 * visual features override this to false: they send nothing a server could
	 * see, so they must not arm the staff-check watchdog and must survive the
	 * stand-down that a world change or a suspected check triggers.
	 */
	public boolean automates() {
		return true;
	}

	/**
	 * A short live readout for the HUD — progress, phase, a distance — or empty.
	 * Called from the render thread, so it must only read immutable state.
	 */
	public String status() {
		return "";
	}

	/**
	 * Whether the world change happening right now is one this feature asked for.
	 * A new world normally stands every macro down, because it means the player
	 * was moved somewhere they did not choose — but a macro that warped on purpose
	 * is the one case where that is wrong, and only it can know.
	 */
	public boolean expectsWorldChange() {
		return false;
	}

	/** Called every client tick while enabled; mc.player, mc.level and mc.gameMode are non-null. */
	public abstract void tick(Minecraft mc);

	/** Reset internal state when toggled. */
	protected void onToggle() {
	}
}
