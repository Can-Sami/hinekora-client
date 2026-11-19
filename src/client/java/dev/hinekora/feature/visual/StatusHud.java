package dev.hinekora.feature.visual;

import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Small corner panel listing every hinekora feature that is currently running,
 * plus the framerate — V5's stats bar, trimmed to what a client can know on its
 * own. Reads local state and draws; no packets, no world interaction, nothing a
 * server could observe.
 */
public class StatusHud extends Feature {
	private static final int PANEL = 0xF4171111;
	private static final int INK = 0xFFECE6E6;
	private static final int MUTED = 0xFFA09595;
	private static final int ACCENT = 0xFFE93955;
	private static final int PAD = 4;
	private static final int MARGIN = 4;
	private static final String TITLE = "HINEKORA";
	/** One SkyBlock day is one Minecraft day; Hypixel starts every server's clock at zero. */
	private static final double TICKS_PER_DAY = 24000;

	/** The enabled instance, or null. Written on toggle, read on the render thread. */
	private static volatile StatusHud active;
	private static boolean registered;

	private final Setting.Bool showDay = boolSetting("Show server day",
			"Add how many SkyBlock days this server has been up; a fresh one starts at day 0", true);
	private final Setting.Bool showFps = boolSetting("Show FPS",
			"Add the current framerate as the last line", true);
	private final Setting.Num corner = numSetting("Corner",
			"0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right", 0, 0, 3, 1, "");

	public StatusHud() {
		super("StatusHUD", Category.VISUAL, "Lists the features you have running, plus server day and FPS", GLFW.GLFW_KEY_UNKNOWN);
	}

	/**
	 * Hooks the panel into the vanilla HUD. Elements can only be added while mods
	 * initialize, long before any feature can be toggled, so
	 * {@code HinekoraClient.onInitializeClient()} must call this once; the element
	 * itself draws nothing until the feature is enabled. Idempotent.
	 */
	public static void register() {
		if (registered) {
			return;
		}
		registered = true;
		HudElementRegistry.addLast(
				Identifier.fromNamespaceAndPath(HinekoraClient.MOD_ID, "status_hud"),
				(graphics, deltaTracker) -> {
					StatusHud hud = active;
					if (hud != null) {
						hud.draw(graphics);
					}
				});
	}

	/** Drawing is per frame, from the HUD element; there is nothing to do on a tick. */
	/** Draws only; nothing here is visible to a server. */
	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public void tick(Minecraft mc) {
	}

	@Override
	protected void onToggle() {
		active = enabled() ? this : null;
	}

	private void draw(GuiGraphicsExtractor graphics) {
		Minecraft mc = Minecraft.getInstance();
		// the HUD keeps rendering underneath an open screen, and F3/screenshot mode
		// hides the GUI for a reason; a status panel should respect both
		if (mc.level == null || mc.player == null || mc.gui.screen() != null || mc.gui.hud.isHidden()) {
			return;
		}

		Font font = mc.font;
		List<Row> rows = rows(mc);
		int width = 0;
		for (Row row : rows) {
			width = Math.max(width, font.width(row.text()));
		}
		width += PAD * 2;
		int height = PAD * 2 + rows.size() * font.lineHeight;

		int placement = corner.get().intValue();
		int x = placement == 1 || placement == 3 ? graphics.guiWidth() - MARGIN - width : MARGIN;
		int y = placement >= 2 ? graphics.guiHeight() - MARGIN - height : MARGIN;

		graphics.fill(x, y, x + width, y + height, PANEL);
		int lineY = y + PAD;
		for (Row row : rows) {
			graphics.text(font, row.text(), x + PAD, lineY, row.color(), false);
			lineY += font.lineHeight;
		}
	}

	private List<Row> rows(Minecraft mc) {
		List<Row> rows = new ArrayList<>();
		rows.add(new Row(TITLE, ACCENT));
		for (Feature feature : HinekoraClient.FEATURES) {
			// listing ourselves is redundant: the panel being on screen already says so
			if (feature != this && feature.enabled()) {
				String status = feature.status();
				rows.add(new Row(status.isEmpty() ? feature.name() : feature.name() + "  " + status, INK));
			}
		}
		if (rows.size() == 1) {
			rows.add(new Row("idle", MUTED));
		}
		if (showDay.get() && mc.level != null) {
			// the overworld clock is what 1.8's worldTime became; day = time / 24000, as every
			// server-age display since Skytils has read it
			rows.add(new Row(String.format(Locale.ROOT, "day %.1f", mc.level.getOverworldClockTime() / TICKS_PER_DAY), MUTED));
		}
		if (showFps.get()) {
			rows.add(new Row(mc.getFps() + " fps", MUTED));
		}
		return rows;
	}

	private record Row(String text, int color) {
	}
}
