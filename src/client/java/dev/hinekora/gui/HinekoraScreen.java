package dev.hinekora.gui;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import dev.hinekora.HinekoraClient;
import dev.hinekora.HinekoraConfig;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.joml.Matrix3x2fStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The settings menu: a feature list on the left, the selected feature's
 * settings on the right, a hint line at the bottom. Everything is drawn flat
 * from a small warm-dark palette with one crimson accent; hover, toggle and
 * open transitions are exponentially smoothed so the panel feels alive
 * without ever being busy.
 */
public class HinekoraScreen extends Screen {
	// Warm-neutral dark ramp (hue ~18°) with a single crimson accent.
	private static final int SCRIM = 0x8C0A0505;
	private static final int PANEL = 0xF4171111;
	private static final int RAISED = 0xFF231C1C;
	private static final int HOVER = 0xFF2F2626;
	private static final int STROKE = 0xFF3A3030;
	private static final int INK = 0xFFECE6E6;
	private static final int MUTED = 0xFFA09595;
	private static final int FAINT = 0xFF706666;
	private static final int ACCENT = 0xFFE93955;
	private static final int TRACK = 0xFF675D5D;

	private static final int HEADER_H = 26;
	private static final int FOOTER_H = 17;
	private static final int SIDEBAR_W = 112;
	private static final int PAD = 10;
	private static final int FEATURE_ROW_H = 20;
	/** Height of a category heading row in the sidebar. */
	private static final int CATEGORY_H = 14;
	private static final int BOOL_ROW_H = 20;
	private static final int NUM_ROW_H = 27;
	private static final long OPEN_MS = 130;

	private final List<Feature> features;
	private final String version;
	private final long openedAt = System.nanoTime();
	private long lastFrameNanos = openedAt;
	private float dtSeconds;
	private float open; // 0→1 eased open progress, updated each frame

	/** Exponentially smoothed animation values, keyed by whatever is animating. */
	private final Map<Object, Float> anim = new HashMap<>();
	/** Interactive regions, rebuilt every frame in draw order. */
	private final List<Hit> hits = new ArrayList<>();
	private Rect body = new Rect(0, 0, 0, 0);

	private int selected;
	private double sidebarScroll;
	private double detailScroll;
	private int sidebarContentH;
	private int detailContentH;
	private Setting.Num dragging;
	private int dragTrackX;
	private int dragTrackW;

	public HinekoraScreen(List<Feature> features) {
		super(Component.literal("Hinekora"));
		this.features = features;
		this.version = FabricLoader.getInstance().getModContainer(HinekoraClient.MOD_ID)
				.map(mod -> "v" + mod.getMetadata().getVersion().getFriendlyString())
				.orElse("dev");
	}

	private record Rect(int x, int y, int w, int h) {
		boolean contains(double px, double py) {
			return px >= x && px < x + w && py >= y && py < y + h;
		}
	}

	/** One clickable region: either a plain click action or a slider track. */
	private record Hit(Rect rect, String hint, Runnable onClick, Setting.Num slider, int trackX, int trackW) {
	}

	/** Identity-safe animation key: the same owner can animate several things. */
	private record Key(Object owner, String kind) {
	}

	// ---- layout ----

	private int panelW() {
		return Math.min(360, width - 24);
	}

	private int panelH() {
		return Math.min(214, height - 24);
	}

	private int panelX() {
		return (width - panelW()) / 2;
	}

	private int panelY() {
		return (height - panelH()) / 2;
	}

	// ---- animation ----

	/** Move this key's value toward target with time constant tau; returns the new value. */
	private float approach(Object key, float target, float tauSeconds) {
		float value = anim.getOrDefault(key, target); // first sighting rests at its target
		value += (target - value) * (1 - (float) Math.exp(-dtSeconds / tauSeconds));
		anim.put(key, value);
		return value;
	}

	private static int lerpColor(int from, int to, float t) {
		int a = Math.round(Mth.lerp(t, from >>> 24, to >>> 24));
		int r = Math.round(Mth.lerp(t, (from >> 16) & 0xFF, (to >> 16) & 0xFF));
		int g = Math.round(Mth.lerp(t, (from >> 8) & 0xFF, (to >> 8) & 0xFF));
		int b = Math.round(Mth.lerp(t, from & 0xFF, to & 0xFF));
		return a << 24 | r << 16 | g << 8 | b;
	}

	/** Applies the open fade to a color's alpha. */
	private int faded(int color) {
		int alpha = Math.max(4, Math.round((color >>> 24) * open));
		return alpha << 24 | color & 0xFFFFFF;
	}

	// ---- rendering ----

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		extractBlurredBackground(g); // respects the vanilla menu-blur option
		g.fill(0, 0, width, height, faded(SCRIM));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		long now = System.nanoTime();
		dtSeconds = Math.min((now - lastFrameNanos) / 1_000_000_000f, 0.1f);
		lastFrameNanos = now;
		float linear = Math.min((now - openedAt) / (OPEN_MS * 1_000_000f), 1);
		open = 1 - (1 - linear) * (1 - linear) * (1 - linear); // ease-out-cubic

		hits.clear();
		selected = Mth.clamp(selected, 0, features.size() - 1);
		int x = panelX(), y = panelY(), w = panelW(), h = panelH();
		body = new Rect(x, y + HEADER_H, w, h - HEADER_H - FOOTER_H);

		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		float scale = 0.96f + 0.04f * open;
		pose.translate(x + w / 2f, y + h / 2f);
		pose.scale(scale);
		pose.translate(-(x + w / 2f), -(y + h / 2f));

		g.fill(x, y, x + w, y + h, faded(PANEL));
		g.outline(x, y, w, h, faded(STROKE));
		drawHeader(g, x, y, w);
		if (features.isEmpty()) {
			pose.popMatrix();
			return;
		}

		g.enableScissor(body.x, body.y, body.x + body.w, body.y + body.h);
		drawSidebar(g, mouseX, mouseY);
		drawDetail(g, mouseX, mouseY);
		g.disableScissor();

		g.fill(x + SIDEBAR_W, body.y, x + SIDEBAR_W + 1, body.y + body.h, faded(STROKE));
		drawFooter(g, mouseX, mouseY, x, y, w, h);
		pose.popMatrix();

		if (dragging != null) {
			g.requestCursor(CursorTypes.RESIZE_EW);
		} else if (hitAt(mouseX, mouseY) != null) {
			g.requestCursor(CursorTypes.POINTING_HAND);
		}
	}

	private void drawHeader(GuiGraphicsExtractor g, int x, int y, int w) {
		int midY = y + (HEADER_H - font.lineHeight) / 2 + 1;
		g.fill(x + PAD, y + HEADER_H / 2 - 2, x + PAD + 3, y + HEADER_H / 2 + 1, faded(ACCENT));
		g.text(font, "Hinekora", x + PAD + 7, midY, faded(INK), false);
		g.text(font, version, x + w - PAD - font.width(version), midY, faded(FAINT), false);
		g.fill(x, y + HEADER_H - 1, x + w, y + HEADER_H, faded(STROKE));
	}

	private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		int x = panelX() + 5;
		int rowW = SIDEBAR_W - 10;
		int y = body.y + 5 - (int) sidebarScroll;
		Category heading = null;

		for (int i = 0; i < features.size(); i++) {
			Feature feature = features.get(i);
			if (feature.category() != heading) {
				heading = feature.category();
				g.text(font, heading.label.toUpperCase(Locale.ROOT), x + 6, y + 3, faded(FAINT), false);
				y += CATEGORY_H;
			}
			Rect row = new Rect(x, y, rowW, FEATURE_ROW_H - 2);
			boolean hovered = hovering(row, mouseX, mouseY);
			boolean isSelected = i == selected;

			float hover = approach(feature, hovered && !isSelected ? 1 : 0, 0.05f);
			int bg = isSelected ? RAISED : lerpColor(PANEL, HOVER, hover);
			g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(bg));
			int labelColor = isSelected ? INK : lerpColor(MUTED, INK, hover);
			g.text(font, feature.name(), row.x + 6, row.y + (row.h - font.lineHeight) / 2 + 1, faded(labelColor), false);

			// status dot: lit while the feature is running
			float on = approach(new Key(feature, "dot"), feature.enabled() ? 1 : 0, 0.08f);
			int dotX = row.x + row.w - 9;
			int dotY = row.y + row.h / 2 - 2;
			g.fill(dotX, dotY, dotX + 3, dotY + 3, faded(lerpColor(TRACK, ACCENT, on)));

			int index = i;
			hits.add(new Hit(row, feature.description(), () -> {
				selected = index;
				detailScroll = 0;
			}, null, 0, 0));
			y += FEATURE_ROW_H;
		}
		sidebarContentH = y + (int) sidebarScroll - body.y + 5;
	}

	private void drawDetail(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		Feature feature = features.get(selected);
		int x = panelX() + SIDEBAR_W + PAD;
		int right = panelX() + panelW() - PAD;
		int rowW = right - x;
		int y = body.y + 8 - (int) detailScroll;
		int top = y;

		// feature header: name, master switch, one-line description; the whole
		// row toggles, matching the bool rows, so the switch isn't a tiny target
		g.text(font, feature.name(), x, y + 1, faded(INK), false);
		drawSwitch(g, new Rect(right - 20, y - 1, 20, 10), feature.enabled(), new Key(feature, "switch"));
		hits.add(new Hit(new Rect(x, y - 1, rowW, 12), "Turn " + feature.name() + (feature.enabled() ? " off" : " on"),
				() -> feature.toggle(minecraft), null, 0, 0));
		y += 14;
		g.text(font, clip(feature.description(), rowW), x, y, faded(MUTED), false);
		y += 13;
		g.fill(x, y, right, y + 1, faded(STROKE));
		y += 7;

		if (feature.settings().isEmpty()) {
			g.text(font, "No settings yet", x, y + 2, faded(FAINT), false);
			y += BOOL_ROW_H;
		}
		for (Setting<?> setting : feature.settings()) {
			y += switch (setting) {
				case Setting.Bool bool -> drawBoolRow(g, bool, x, y, rowW, mouseX, mouseY);
				case Setting.Num num -> drawNumRow(g, num, x, y, rowW, mouseX, mouseY);
				default -> BOOL_ROW_H; // unknown setting kinds take space but draw nothing
			};
		}
		detailContentH = y - top + 16; // y - top is scroll-independent; +16 = top and bottom pads
	}

	private int drawBoolRow(GuiGraphicsExtractor g, Setting.Bool setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		Rect row = new Rect(x, y, rowW, BOOL_ROW_H - 4);
		float hover = approach(setting, hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
		g.text(font, setting.name, x, y + 3, faded(lerpColor(MUTED, INK, hover)), false);
		drawSwitch(g, new Rect(x + rowW - 18, y + 1, 18, 9), setting.get(), new Key(setting, "knob"));
		hits.add(new Hit(row, setting.description, () -> setting.set(!setting.get()), null, 0, 0));
		return BOOL_ROW_H;
	}

	private int drawNumRow(GuiGraphicsExtractor g, Setting.Num setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		Rect row = new Rect(x, y, rowW, NUM_ROW_H - 4);
		boolean active = dragging == setting;
		float hover = approach(setting, hovering(row, mouseX, mouseY) || active ? 1 : 0, 0.05f);
		g.text(font, setting.name, x, y + 1, faded(lerpColor(MUTED, INK, hover)), false);
		String value = setting.display();
		g.text(font, value, x + rowW - font.width(value), y + 1, faded(INK), false);

		int trackY = y + 15;
		float t = (float) ((setting.get() - setting.min) / (setting.max - setting.min));
		int fillW = Math.round(t * rowW);
		g.fill(x, trackY, x + rowW, trackY + 2, faded(TRACK));
		g.fill(x, trackY, x + fillW, trackY + 2, faded(ACCENT));
		int knobX = x + Mth.clamp(fillW - 1, 0, rowW - 3);
		g.fill(knobX, trackY - 3, knobX + 3, trackY + 5, faded(lerpColor(INK, ACCENT, active ? 1 : 0)));

		// only the track band drags; a click on the label or value must not move the value
		hits.add(new Hit(row, setting.description, null, null, 0, 0));
		hits.add(new Hit(new Rect(x, y + 11, rowW, 12), setting.description, null, setting, x, rowW));
		return NUM_ROW_H;
	}

	private void drawSwitch(GuiGraphicsExtractor g, Rect rect, boolean on, Object animKey) {
		float t = approach(animKey, on ? 1 : 0, 0.06f);
		g.fill(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, faded(lerpColor(TRACK, ACCENT, t)));
		int knob = rect.h - 4;
		int knobX = rect.x + 2 + Math.round(t * (rect.w - knob - 4));
		g.fill(knobX, rect.y + 2, knobX + knob, rect.y + 2 + knob, faded(INK));
	}

	private void drawFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, int x, int y, int w, int h) {
		g.fill(x, y + h - FOOTER_H, x + w, y + h - FOOTER_H + 1, faded(STROKE));
		Hit hovered = hitAt(mouseX, mouseY);
		Feature feature = features.get(selected);
		String hint = hovered != null ? hovered.hint
				: feature.keybind().isUnbound()
						? feature.name() + " has no key bound — set one in Controls"
						: feature.keybind().getTranslatedKeyMessage().getString() + " toggles " + feature.name() + " in game";
		hint = clip(hint, w - 2 * PAD);
		g.text(font, hint, x + (w - font.width(hint)) / 2, y + h - FOOTER_H + 5,
				faded(hovered != null ? MUTED : FAINT), false);
	}

	/** Truncates with an ellipsis when the text would overflow the given width. */
	private String clip(String text, int maxWidth) {
		if (font.width(text) <= maxWidth) {
			return text;
		}
		return font.plainSubstrByWidth(text, maxWidth - font.width("…")) + "…";
	}

	// ---- input ----

	private boolean hovering(Rect rect, int mouseX, int mouseY) {
		return body.contains(mouseX, mouseY) && rect.contains(mouseX, mouseY);
	}

	private Hit hitAt(double mouseX, double mouseY) {
		if (!body.contains(mouseX, mouseY)) {
			return null;
		}
		for (int i = hits.size() - 1; i >= 0; i--) { // last drawn wins
			if (hits.get(i).rect.contains(mouseX, mouseY)) {
				return hits.get(i);
			}
		}
		return null;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
		Hit hit = event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT ? hitAt(event.x(), event.y()) : null;
		if (hit == null) {
			return super.mouseClicked(event, doubled);
		}
		if (hit.slider != null) {
			dragging = hit.slider;
			dragTrackX = hit.trackX;
			dragTrackW = hit.trackW;
			dragTo(event.x());
		} else if (hit.onClick != null) {
			hit.onClick.run();
		}
		return true;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (dragging == null || event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			return super.mouseDragged(event, dragX, dragY);
		}
		dragTo(event.x());
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		dragging = null;
		return super.mouseReleased(event);
	}

	private void dragTo(double mouseX) {
		float t = Mth.clamp((float) (mouseX - dragTrackX) / dragTrackW, 0, 1);
		dragging.set(dragging.min + t * (dragging.max - dragging.min));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!body.contains(mouseX, mouseY)) {
			return false;
		}
		boolean overSidebar = mouseX < panelX() + SIDEBAR_W;
		if (overSidebar) {
			sidebarScroll = Mth.clamp(sidebarScroll - scrollY * 12, 0, Math.max(0, sidebarContentH - body.h));
		} else {
			detailScroll = Mth.clamp(detailScroll - scrollY * 12, 0, Math.max(0, detailContentH - body.h));
		}
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (HinekoraClient.MENU_KEY.matches(event)) { // the key that opened it also closes it
			onClose();
			return true;
		}
		return super.keyPressed(event);
	}

	// ---- lifecycle ----

	@Override
	public void resize(int newWidth, int newHeight) {
		dragging = null; // the stored track rect is stale once the layout moves
		super.resize(newWidth, newHeight);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void removed() {
		HinekoraConfig.save(features);
		super.removed();
	}
}
