package dev.hinekora.gui;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import dev.hinekora.HinekoraClient;
import dev.hinekora.HinekoraConfig;
import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.MobList;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import org.joml.Matrix3x2fStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleConsumer;
import java.util.function.Predicate;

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
	/** One option line; no icon, so it can be tighter than a block row. */
	private static final int CHOICE_ROW_H = 14;
	/** Tall enough for a 16px item icon plus a hairline of breathing room. */
	private static final int BLOCK_ROW_H = 18;
	/** A block's own slider: icon-high label line, then the track. */
	private static final int PER_BLOCK_ROW_H = 30;
	/** The registry holds ~1100 blocks; stopping the scan early keeps typing free. */
	private static final int MAX_MATCHES = 60;
	private static final int SEARCH_LIMIT = 32;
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

	/**
	 * Which feature the detail pane shows. Static because the screen is rebuilt
	 * from scratch on every open, and coming back to the top of the list after
	 * closing the menu to check one setting is the wrong place to land.
	 */
	private static int selected;
	private double sidebarScroll;
	private double detailScroll;
	private int sidebarContentH;
	private int detailContentH;
	private Track dragging;
	private int dragTrackX;
	private int dragTrackW;

	/** Non-null while the block picker overlay owns input. */
	private Setting.Blocks picking;
	/** Non-null while the mob-name picker owns input; never set at the same time as {@link #picking}. */
	private Setting.Names pickingNames;
	/** Non-null while a one-line text prompt owns input; the search buffer holds what is typed. */
	private Prompt prompting;
	private Rect pickerCard = new Rect(0, 0, 0, 0);
	private String search = "";
	private double pickerScroll;
	private int pickerContentH;
	private int pickerViewH;
	private List<Block> matches = List.of();
	/** The search text {@link #matches} was built for; null forces a rebuild. */
	private String matchesFor;
	private List<MobList.Entry> mobMatches = List.of();
	private String mobMatchesFor;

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
	private record Hit(Rect rect, String hint, Runnable onClick, Track slider, int trackX, int trackW) {
	}

	/** A slider's range and where a dragged value goes; {@code owner} keys the active-knob look. */
	private record Track(Object owner, double min, double max, DoubleConsumer set) {
	}

	/** Identity-safe animation key: the same owner can animate several things. */
	private record Key(Object owner, String kind) {
	}

	/** A text prompt: what it asks, and what gets the answer on Enter — false keeps the prompt open to fix it. */
	private record Prompt(String title, Predicate<String> submit) {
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
		if (pickerOpen()) {
			hits.clear(); // the overlay owns every click; nothing behind it may be reached
			if (prompting != null) {
				drawPrompt(g);
			} else {
				drawPicker(g, mouseX, mouseY);
			}
		}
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
		sidebarScroll = clampScroll(sidebarScroll, sidebarContentH, body.h);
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
				case Setting.Blocks blocks -> drawBlockRow(g, blocks, x, y, rowW, mouseX, mouseY);
				case Setting.Names names -> drawNameRow(g, names, x, y, rowW, mouseX, mouseY);
				case Setting.Choice choice -> drawChoiceRow(g, choice, x, y, rowW, mouseX, mouseY);
				case Setting.Pick pick -> drawPickRow(g, pick, x, y, rowW, mouseX, mouseY);
				case Setting.Action action -> drawActionRow(g, action, x, y, rowW, mouseX, mouseY);
				case Setting.PerBlock perBlock -> drawPerBlockRow(g, perBlock, x, y, rowW, mouseX, mouseY);
				default -> BOOL_ROW_H; // unknown setting kinds take space but draw nothing
			};
		}
		detailContentH = y - top + 16; // y - top is scroll-independent; +16 = top and bottom pads
		detailScroll = clampScroll(detailScroll, detailContentH, body.h);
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
		boolean active = dragging != null && dragging.owner() == setting;
		float hover = approach(setting, hovering(row, mouseX, mouseY) || active ? 1 : 0, 0.05f);
		g.text(font, setting.name, x, y + 1, faded(lerpColor(MUTED, INK, hover)), false);
		String value = setting.display();
		g.text(font, value, x + rowW - font.width(value), y + 1, faded(INK), false);
		drawTrack(g, x, y + 15, rowW, (float) ((setting.get() - setting.min) / (setting.max - setting.min)), active);

		// only the track band drags; a click on the label or value must not move the value
		hits.add(new Hit(row, setting.description, null, null, 0, 0));
		hits.add(new Hit(new Rect(x, y + 11, rowW, 12), setting.description, null,
				new Track(setting, setting.min, setting.max, v -> setting.set(v)), x, rowW));
		return NUM_ROW_H;
	}

	/** A slider track filled to {@code t} of its width, with the knob lit while dragged. */
	private void drawTrack(GuiGraphicsExtractor g, int x, int trackY, int w, float t, boolean active) {
		int fillW = Math.round(t * w);
		g.fill(x, trackY, x + w, trackY + 2, faded(TRACK));
		g.fill(x, trackY, x + fillW, trackY + 2, faded(ACCENT));
		int knobX = x + Mth.clamp(fillW - 1, 0, w - 3);
		g.fill(knobX, trackY - 3, knobX + 3, trackY + 5, faded(lerpColor(INK, ACCENT, active ? 1 : 0)));
	}

	/**
	 * One slider per block on the source filter, each sitting on the shared
	 * value until dragged: a dragged row is the block's own value, and the ×
	 * beside it hands the block back to the shared one. The rows follow the
	 * filter rather than a list of their own, since a block you do not mine has
	 * no use for its own value.
	 */
	private int drawPerBlockRow(GuiGraphicsExtractor g, Setting.PerBlock setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		int top = y;
		Setting.Num shared = setting.fallback;
		g.text(font, setting.name, x, y + 1, faded(MUTED), false);
		hits.add(new Hit(new Rect(x, y, rowW, 11), setting.description, null, null, 0, 0));
		y += 13;
		if (setting.source.get().isEmpty()) {
			g.text(font, "Nothing on " + setting.source.name, x + 4, y + 2, faded(FAINT), false);
			return y + 13 + 6 - top;
		}
		for (Block block : setting.source.get()) {
			Key key = new Key(setting, Setting.Blocks.idOf(block));
			Double own = setting.own(block);
			boolean active = dragging != null && key.equals(dragging.owner());
			Rect label = new Rect(x, y, rowW, 16);
			float hover = approach(key, hovering(new Rect(x, y, rowW, PER_BLOCK_ROW_H - 4), mouseX, mouseY)
					|| active ? 1 : 0, 0.05f);
			String name = drawBlockLabel(g, block, label, 72, lerpColor(MUTED, INK, hover));
			String value = shared.display(setting.effective(block));
			g.text(font, value, x + rowW - font.width(value) - (own == null ? 0 : 10), y + 4,
					faded(own == null ? FAINT : INK), false);
			String hint = own == null
					? name + " follows " + shared.name + "; drag to give it its own"
					: name + " has its own " + shared.name.toLowerCase(Locale.ROOT) + "; × goes back to the shared one";
			hits.add(new Hit(label, hint, null, null, 0, 0));
			if (own != null) {
				Rect reset = new Rect(x + rowW - 8, y + 2, 8, 12);
				float resetHover = approach(new Key(setting, key.kind() + ":reset"),
						hovering(reset, mouseX, mouseY) ? 1 : 0, 0.05f);
				g.text(font, "×", reset.x, y + 4, faded(lerpColor(FAINT, ACCENT, resetHover)), false);
				hits.add(new Hit(reset, "Back to " + shared.name + " for " + name, () -> setting.clear(block), null, 0, 0));
			}
			drawTrack(g, x, y + 20, rowW, (float) ((setting.effective(block) - shared.min) / (shared.max - shared.min)),
					active);
			hits.add(new Hit(new Rect(x, y + 16, rowW, 12), hint, null,
					new Track(key, shared.min, shared.max, v -> setting.put(block, v)), x, rowW));
			y += PER_BLOCK_ROW_H;
		}
		return y + 2 - top;
	}

	/**
	 * The block filter: a tally, one removable row per chosen block, and the
	 * opener for the picker. Returns its own height so the caller's running y
	 * stays scroll-independent.
	 */
	private int drawBlockRow(GuiGraphicsExtractor g, Setting.Blocks setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		int top = y;
		g.text(font, setting.name, x, y + 1, faded(MUTED), false);
		int count = setting.get().size();
		String tally = count + (count == 1 ? " block" : " blocks");
		g.text(font, tally, x + rowW - font.width(tally), y + 1, faded(FAINT), false);
		hits.add(new Hit(new Rect(x, y, rowW, 11), setting.description, null, null, 0, 0));
		y += 13;

		for (Block block : setting.get()) {
			Rect row = new Rect(x, y, rowW, BLOCK_ROW_H - 2);
			float hover = approach(new Key(setting, Setting.Blocks.idOf(block)),
					hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
			g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(lerpColor(PANEL, HOVER, hover)));
			String name = drawBlockLabel(g, block, row, 12, lerpColor(MUTED, INK, hover));
			g.text(font, "×", row.x + row.w - 8, row.y + (row.h - font.lineHeight) / 2 + 1,
					faded(lerpColor(FAINT, ACCENT, hover)), false);
			hits.add(new Hit(row, "Remove " + name + " from the filter", () -> setting.toggle(block), null, 0, 0));
			y += BLOCK_ROW_H;
		}
		if (count == 0) {
			g.text(font, "Nothing selected", x + 4, y + 2, faded(FAINT), false);
			y += 13;
		}

		Rect add = new Rect(x, y, rowW, 13);
		float hover = approach(new Key(setting, "add"), hovering(add, mouseX, mouseY) ? 1 : 0, 0.05f);
		g.fill(add.x, add.y, add.x + add.w, add.y + add.h, faded(lerpColor(RAISED, HOVER, hover)));
		g.text(font, "+ Add block", add.x + 6, add.y + (add.h - font.lineHeight) / 2 + 1,
				faded(lerpColor(MUTED, INK, hover)), false);
		hits.add(new Hit(add, "Search the block list and add one to " + setting.name,
				() -> openPicker(setting), null, 0, 0));
		y += add.h + 6;
		return y - top;
	}

	/**
	 * The same shape as a block row, for a list of mob names. There is no icon:
	 * a server's mobs are nametags rather than entity types, so there is nothing
	 * to draw for one beyond what it is called.
	 */
	private int drawNameRow(GuiGraphicsExtractor g, Setting.Names setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		int top = y;
		g.text(font, setting.name, x, y + 1, faded(MUTED), false);
		int count = setting.get().size();
		String tally = count + (count == 1 ? " name" : " names");
		g.text(font, tally, x + rowW - font.width(tally), y + 1, faded(FAINT), false);
		hits.add(new Hit(new Rect(x, y, rowW, 11), setting.description, null, null, 0, 0));
		y += 13;

		for (String name : List.copyOf(setting.get())) {
			Rect row = new Rect(x, y, rowW, BLOCK_ROW_H - 4);
			float hover = approach(new Key(setting, name), hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
			g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(lerpColor(PANEL, HOVER, hover)));
			int textY = row.y + (row.h - font.lineHeight) / 2 + 1;
			g.text(font, clip(name, rowW - 16), row.x + 4, textY, faded(lerpColor(MUTED, INK, hover)), false);
			g.text(font, "×", row.x + row.w - 8, textY, faded(lerpColor(FAINT, ACCENT, hover)), false);
			hits.add(new Hit(row, "Stop matching \"" + name + "\"",
					() -> setting.toggle(name), null, 0, 0));
			y += BLOCK_ROW_H - 3;
		}
		if (count == 0) {
			g.text(font, "Nothing selected", x + 4, y + 2, faded(FAINT), false);
			y += 13;
		}

		Rect add = new Rect(x, y, rowW, 13);
		float hover = approach(new Key(setting, "addName"), hovering(add, mouseX, mouseY) ? 1 : 0, 0.05f);
		g.fill(add.x, add.y, add.x + add.w, add.y + add.h, faded(lerpColor(RAISED, HOVER, hover)));
		g.text(font, "+ Add mob", add.x + 6, add.y + (add.h - font.lineHeight) / 2 + 1,
				faded(lerpColor(MUTED, INK, hover)), false);
		hits.add(new Hit(add, "Browse the mob list and add one to " + setting.name,
				() -> openNamePicker(setting), null, 0, 0));
		y += add.h + 6;
		return y - top;
	}

	/**
	 * The picker list for mob names: the group is shown beside each name, because
	 * on a wiki-sourced list the same creature appears in several places and where
	 * you fight it is what tells them apart.
	 */
	private int drawNameMatches(GuiGraphicsExtractor g, Rect card, int listTop, int listBottom,
			int y, int mouseX, int mouseY) {
		if (MobList.isEmpty()) {
			g.text(font, "No mob list shipped — type a name with /hattack or /hesp",
					card.x + 8, y + 3, faded(FAINT), false);
			return y + 13;
		}
		List<MobList.Entry> found = mobMatches();
		if (found.isEmpty()) {
			g.text(font, "No mob matches", card.x + 8, y + 3, faded(FAINT), false);
			return y + 13;
		}
		for (MobList.Entry entry : found) {
			Rect row = new Rect(card.x + 3, y, card.w - 6, BLOCK_ROW_H - 4);
			if (y + row.h > listTop && y < listBottom) {
				boolean clickable = y >= listTop && y + row.h <= listBottom;
				boolean chosen = pickingNames.get().contains(entry.name());
				float hover = approach(new Key(pickingNames, "pick:" + entry.name()),
						clickable && hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
				g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(lerpColor(PANEL, HOVER, hover)));
				int textY = row.y + (row.h - font.lineHeight) / 2 + 1;
				String group = entry.group().replace('_', ' ');
				int groupW = font.width(group);
				g.text(font, clip(entry.name(), row.w - groupW - 20), row.x + 4, textY,
						faded(lerpColor(chosen ? INK : MUTED, INK, hover)), false);
				g.text(font, group, row.x + row.w - groupW - 10, textY, faded(FAINT), false);
				if (chosen) {
					g.fill(row.x + row.w - 8, row.y + row.h / 2 - 2, row.x + row.w - 4,
							row.y + row.h / 2 + 2, faded(ACCENT));
				}
				if (clickable) {
					Setting.Names target = pickingNames;
					hits.add(new Hit(row, (chosen ? "Remove " : "Add ") + entry.name(),
							() -> target.toggle(entry.name()), null, 0, 0));
				}
			}
			y += BLOCK_ROW_H - 3;
		}
		return y;
	}

	/**
	 * Every option on its own line with the chosen one marked, rather than a value
	 * to cycle through. Four behaviours are not a number: laying them out is the
	 * difference between reading what the setting does and remembering what it
	 * meant last time.
	 */
	private int drawChoiceRow(GuiGraphicsExtractor g, Setting.Choice setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		int top = y;
		g.text(font, setting.name, x, y + 1, faded(MUTED), false);
		String current = setting.get();
		g.text(font, current, x + rowW - font.width(current), y + 1, faded(INK), false);
		hits.add(new Hit(new Rect(x, y, rowW, 11), setting.description, null, null, 0, 0));
		y += 13;

		for (Setting.Choice.Option option : setting.options) {
			boolean chosen = setting.is(option.name());
			Rect row = new Rect(x, y, rowW, CHOICE_ROW_H - 2);
			float hover = approach(new Key(setting, option.name()),
					hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
			g.fill(row.x, row.y, row.x + row.w, row.y + row.h,
					faded(chosen ? RAISED : lerpColor(PANEL, HOVER, hover)));
			// a filled bar marks the choice; an empty one still shows where it would go
			g.fill(row.x, row.y, row.x + 2, row.y + row.h, faded(chosen ? ACCENT : TRACK));
			g.text(font, clip(option.name(), rowW - 12), row.x + 8,
					row.y + (row.h - font.lineHeight) / 2 + 1,
					faded(chosen ? INK : lerpColor(MUTED, INK, hover)), false);
			hits.add(new Hit(row, option.description(), () -> setting.set(option.name()), null, 0, 0));
			y += CHOICE_ROW_H;
		}
		y += 4;
		return y - top;
	}

	/**
	 * A choice whose options the feature makes up as it goes: each on its own
	 * line with the picked one marked, a detail on the right, and — when the
	 * feature allows it — an edit link that prompts for a new name.
	 */
	private int drawPickRow(GuiGraphicsExtractor g, Setting.Pick setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		int top = y;
		List<Setting.Pick.Item> items = setting.items();
		g.text(font, setting.name, x, y + 1, faded(MUTED), false);
		String current = clip(setting.get(), rowW / 2);
		g.text(font, current, x + rowW - font.width(current), y + 1, faded(INK), false);
		hits.add(new Hit(new Rect(x, y, rowW, 11), setting.description, null, null, 0, 0));
		y += 13;

		if (items.isEmpty()) {
			g.text(font, "Nothing to pick yet", x + 4, y + 2, faded(FAINT), false);
			y += 13;
		}
		int editW = setting.renamable() ? font.width("edit") + 6 : 0;
		for (Setting.Pick.Item item : items) {
			boolean chosen = setting.get().equals(item.name());
			Rect row = new Rect(x, y, rowW, CHOICE_ROW_H - 2);
			float hover = approach(new Key(setting, item.name()), hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
			g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(chosen ? RAISED : lerpColor(PANEL, HOVER, hover)));
			g.fill(row.x, row.y, row.x + 2, row.y + row.h, faded(chosen ? ACCENT : TRACK));
			int textY = row.y + (row.h - font.lineHeight) / 2 + 1;
			int detailW = font.width(item.detail());
			g.text(font, item.detail(), row.x + row.w - editW - detailW - 4, textY, faded(FAINT), false);
			g.text(font, clip(item.name(), rowW - 8 - detailW - editW - 8), row.x + 8, textY,
					faded(chosen ? INK : lerpColor(MUTED, INK, hover)), false);
			hits.add(new Hit(row, item.description(), () -> setting.set(item.name()), null, 0, 0));
			if (setting.renamable()) {
				Rect edit = new Rect(row.x + row.w - editW, row.y, editW, row.h);
				float editHover = approach(new Key(setting, item.name() + ":edit"),
						hovering(edit, mouseX, mouseY) ? 1 : 0, 0.05f);
				g.text(font, "edit", edit.x + 3, textY, faded(lerpColor(FAINT, ACCENT, editHover)), false);
				hits.add(new Hit(edit, "Rename " + item.name(), () -> openPrompt("Rename " + item.name(),
						item.name(), name -> setting.rename(item.name(), name)), null, 0, 0));
			}
			y += CHOICE_ROW_H;
		}
		y += 4;
		return y - top;
	}

	/** A button: the same shape as the pickers' add row, but it does something instead of opening one. */
	private int drawActionRow(GuiGraphicsExtractor g, Setting.Action setting, int x, int y, int rowW,
			int mouseX, int mouseY) {
		Rect button = new Rect(x, y, rowW, 13);
		float hover = approach(setting, hovering(button, mouseX, mouseY) ? 1 : 0, 0.05f);
		g.fill(button.x, button.y, button.x + button.w, button.y + button.h, faded(lerpColor(RAISED, HOVER, hover)));
		g.text(font, setting.name, button.x + 6, button.y + (button.h - font.lineHeight) / 2 + 1,
				faded(lerpColor(MUTED, INK, hover)), false);
		hits.add(new Hit(button, setting.description, setting::run, null, 0, 0));
		return button.h + 6;
	}

	/** Icon (when the block has an item form) plus name; returns the plain name for hints. */
	private String drawBlockLabel(GuiGraphicsExtractor g, Block block, Rect row, int rightPad, int color) {
		String name = block.getName().getString();
		int textX = row.x + 4;
		if (block.asItem() != Items.AIR) { // itemless blocks (fire, water) have no icon to draw
			g.item(new ItemStack(block), row.x + 1, row.y + (row.h - 16) / 2);
			textX = row.x + 19;
		}
		int textY = row.y + (row.h - font.lineHeight) / 2 + 1;
		g.text(font, clip(name, row.x + row.w - rightPad - textX), textX, textY, faded(color), false);
		return name;
	}

	// ---- block picker overlay ----

	private void openNamePicker(Setting.Names setting) {
		pickingNames = setting;
		picking = null;
		prompting = null;
		search = "";
		matchesFor = null;
		mobMatchesFor = null;
		searchChanged();
		hits.clear();
	}

	private void openPrompt(String title, String initial, Predicate<String> submit) {
		prompting = new Prompt(title, submit);
		picking = null;
		pickingNames = null;
		search = initial;
		hits.clear();
	}

	private void openPicker(Setting.Blocks setting) {
		picking = setting;
		pickingNames = null;
		prompting = null;
		search = "";
		matchesFor = null;
		mobMatchesFor = null;
		searchChanged();
		// the rects behind the overlay are no longer reachable, and input queued this
		// frame is dispatched against whatever list is here — not the one drawn next
		hits.clear();
	}

	/** True while either picker owns the screen; every input path must ask this. */
	/**
	 * Reset what a new query invalidates. Hover values are keyed per row and only
	 * decay while the row is drawn, so one that drops out of the results freezes
	 * bright and returns pre-highlighted under no cursor.
	 */
	private void searchChanged() {
		pickerScroll = 0;
		anim.keySet().removeIf(key -> key instanceof Key k && k.kind().startsWith("pick:"));
	}

	/** True while a picker or the prompt owns the screen; every input path must ask this. */
	private boolean pickerOpen() {
		return picking != null || pickingNames != null || prompting != null;
	}

	private void closePicker() {
		picking = null;
		pickingNames = null;
		prompting = null;
		// the overlay's rows are gone as of now; a click already queued this frame must
		// not be matched against them once the panel behind is back in charge
		hits.clear();
	}

	/** Mobs matching the search text, cached per query rather than rescanned each frame. */
	private List<MobList.Entry> mobMatches() {
		if (!search.equals(mobMatchesFor)) {
			mobMatches = MobList.search(search, MAX_MATCHES);
			mobMatchesFor = search;
		}
		return mobMatches;
	}

	/** Blocks whose display name contains the search text, capped and cached per query. */
	private List<Block> matches() {
		if (search.equals(matchesFor)) {
			return matches;
		}
		// a row that leaves the list stops being drawn, so its hover value would freeze
		// where it was and the row would come back pre-highlighted under no cursor
		anim.keySet().removeIf(key -> key instanceof Key k && k.kind().startsWith("pick:"));
		String needle = search.toLowerCase(Locale.ROOT);
		List<Block> found = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			if (block.asItem() == Items.AIR) {
				continue; // nothing to show and nothing the player would recognise
			}
			if (needle.isEmpty() || block.getName().getString().toLowerCase(Locale.ROOT).contains(needle)) {
				found.add(block);
				if (found.size() >= MAX_MATCHES) {
					break;
				}
			}
		}
		matches = List.copyOf(found);
		matchesFor = search;
		return matches;
	}

	/** One line of text over the scrim; Enter hands it to the prompt, Esc or a click outside drops it. */
	private void drawPrompt(GuiGraphicsExtractor g) {
		g.fill(body.x, body.y, body.x + body.w, body.y + body.h, faded(SCRIM));
		Rect card = new Rect(body.x + 36, body.y + body.h / 2 - 22, body.w - 72, 44);
		pickerCard = card;
		g.fill(card.x, card.y, card.x + card.w, card.y + card.h, faded(PANEL));
		g.outline(card.x, card.y, card.w, card.h, faded(STROKE));
		g.text(font, clip(prompting.title(), card.w - 12), card.x + 6, card.y + 6, faded(MUTED), false);
		hits.add(new Hit(card, "Enter saves — Esc or a click outside cancels", null, null, 0, 0));

		Rect field = new Rect(card.x + 5, card.y + 19, card.w - 10, 13);
		g.fill(field.x, field.y, field.x + field.w, field.y + field.h, faded(RAISED));
		String shown = clip(search, field.w - 12);
		g.text(font, shown, field.x + 4, field.y + 3, faded(INK), false);
		if (System.currentTimeMillis() % 1000 < 500) {
			int caretX = field.x + 5 + font.width(shown);
			g.fill(caretX, field.y + 3, caretX + 1, field.y + 3 + font.lineHeight, faded(ACCENT));
		}
	}

	private void drawPicker(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		g.fill(body.x, body.y, body.x + body.w, body.y + body.h, faded(SCRIM));
		Rect card = new Rect(body.x + 12, body.y + 6, body.w - 24, body.h - 12);
		pickerCard = card;
		g.fill(card.x, card.y, card.x + card.w, card.y + card.h, faded(PANEL));
		g.outline(card.x, card.y, card.w, card.h, faded(STROKE));
		hits.add(new Hit(card, "Type to search — Esc or a click outside closes", null, null, 0, 0));

		Rect field = new Rect(card.x + 5, card.y + 5, card.w - 10, 13);
		g.fill(field.x, field.y, field.x + field.w, field.y + field.h, faded(RAISED));
		String shown = clip(search, field.w - 12);
		g.text(font, search.isEmpty() ? (pickingNames != null ? "Search mobs…" : "Search blocks…") : shown, field.x + 4, field.y + 3,
				faded(search.isEmpty() ? FAINT : INK), false);
		if (System.currentTimeMillis() % 1000 < 500) {
			int caretX = field.x + 5 + font.width(shown);
			g.fill(caretX, field.y + 3, caretX + 1, field.y + 3 + font.lineHeight, faded(ACCENT));
		}

		int listTop = field.y + field.h + 4;
		int listBottom = card.y + card.h - 3;
		g.enableScissor(card.x + 1, listTop, card.x + card.w - 1, listBottom);
		int y = listTop - (int) pickerScroll;
		if (pickingNames != null) {
			y = drawNameMatches(g, card, listTop, listBottom, y, mouseX, mouseY);
			g.disableScissor();
			pickerContentH = y + (int) pickerScroll - listTop + 4;
			pickerViewH = listBottom - listTop;
			pickerScroll = clampScroll(pickerScroll, pickerContentH, pickerViewH);
			return;
		}
		List<Block> found = matches();
		if (found.isEmpty()) {
			g.text(font, "No block matches", card.x + 8, y + 3, faded(FAINT), false);
		}
		for (Block block : found) {
			Rect row = new Rect(card.x + 3, y, card.w - 6, BLOCK_ROW_H - 2);
			if (y + row.h > listTop && y < listBottom) {
				// a partly clipped row still draws, but only a whole one may be clicked
				boolean clickable = y >= listTop && y + row.h <= listBottom;
				boolean chosen = picking.contains(block);
				float hover = approach(new Key(picking, "pick:" + Setting.Blocks.idOf(block)),
						clickable && hovering(row, mouseX, mouseY) ? 1 : 0, 0.05f);
				g.fill(row.x, row.y, row.x + row.w, row.y + row.h, faded(lerpColor(PANEL, HOVER, hover)));
				String name = drawBlockLabel(g, block, row, 12, lerpColor(chosen ? INK : MUTED, INK, hover));
				if (chosen) {
					g.fill(row.x + row.w - 8, row.y + row.h / 2 - 2, row.x + row.w - 4, row.y + row.h / 2 + 2,
							faded(ACCENT));
				}
				if (clickable) {
					Setting.Blocks target = picking;
					hits.add(new Hit(row, (chosen ? "Remove " : "Add ") + name, () -> target.toggle(block),
							null, 0, 0));
				}
			}
			y += BLOCK_ROW_H;
		}
		g.disableScissor();
		pickerContentH = y + (int) pickerScroll - listTop + 4; // y - listTop is scroll-independent
		pickerViewH = listBottom - listTop;
		pickerScroll = clampScroll(pickerScroll, pickerContentH, pickerViewH);
	}

	/**
	 * Keep a scroll offset inside its content. Content can shrink under a fixed
	 * offset — removing blocks from a filter does exactly that — and without this
	 * the whole column keeps drawing above the viewport and is scissored away,
	 * leaving a blank panel whose rows are all outside the clickable body.
	 */
	private static double clampScroll(double scroll, int contentH, int viewH) {
		return Mth.clamp(scroll, 0, Math.max(0, contentH - viewH));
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
		if (pickerOpen() && !pickerCard.contains(event.x(), event.y())) {
			closePicker(); // dismiss the overlay only; the settings screen stays open
			return true;
		}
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
		dragging.set().accept(dragging.min() + t * (dragging.max() - dragging.min()));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!body.contains(mouseX, mouseY)) {
			return false;
		}
		if (pickerOpen()) {
			pickerScroll = Mth.clamp(pickerScroll - scrollY * 12, 0, Math.max(0, pickerContentH - pickerViewH));
			return true;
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
		if (pickerOpen()) {
			// swallow everything while typing, or the menu key would close the screen mid-search
			if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
				closePicker();
			} else if (prompting != null
					&& (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)) {
				if (prompting.submit().test(search)) {
					closePicker(); // a refused answer (blank, a name already taken) stays up to be fixed
				}
			} else if (event.key() == GLFW.GLFW_KEY_BACKSPACE && !search.isEmpty()) {
				search = search.substring(0, search.offsetByCodePoints(search.length(), -1));
				searchChanged();
			}
			return true;
		}
		if (HinekoraClient.MENU_KEY.matches(event)) { // the key that opened it also closes it
			onClose();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (!pickerOpen()) {
			return super.charTyped(event);
		}
		if (event.isAllowedChatCharacter() && search.length() < SEARCH_LIMIT) {
			search += event.codepointAsString();
			searchChanged();
		}
		return true;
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
