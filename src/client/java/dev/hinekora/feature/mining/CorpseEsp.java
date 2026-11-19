package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Tab;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Boxes around the frozen corpses in a Glacite Mineshaft, through the walls. A
 * corpse is an armor stand dressed in one armour set, and the helmet's SkyBlock
 * item id says which corpse it is — the same tell Skyblocker and SkyHanni use.
 * Reads entities the server already sent and draws them; sends nothing.
 */
public class CorpseEsp extends Feature {
	private enum Corpse {
		LAPIS("Lapis", "LAPIS_ARMOR_HELMET", 0xFF5555FF),
		TUNGSTEN("Tungsten", "MINERAL_HELMET", 0xFFAAAAAA),
		UMBER("Umber", "ARMOR_OF_YOG_HELMET", 0xFFFFAA00),
		VANGUARD("Vanguard", "VANGUARD_HELMET", 0xFF55FFFF);

		final String label;
		final String helmet;
		final int color;

		Corpse(String label, String helmet, int color) {
			this.label = label;
			this.helmet = helmet;
			this.color = color;
		}

		static Corpse byHelmet(String itemId) {
			for (Corpse corpse : values()) {
				if (corpse.helmet.equals(itemId)) {
					return corpse;
				}
			}
			return null;
		}
	}

	private record Found(ArmorStand stand, Corpse type) {
	}

	private static final String AREA = "Glacite Mineshafts";
	/** A whole mineshaft fits inside this; the server does not send entities farther out anyway. */
	private static final double RANGE = 128;
	/** Corpses do not move, so a scan every half second is plenty. */
	private static final int RESCAN_TICKS = 10;
	private static final float STROKE_WIDTH = 2.5f;
	private static final int FILL_ALPHA = 0x30000000;
	private static final double LABEL_LIFT = 0.6;

	private final Map<Corpse, Setting.Bool> shown = new EnumMap<>(Corpse.class);
	private final Setting.Bool labels = boolSetting("Labels",
			"Show the corpse type and distance above each one", true);

	/** Rebuilt on the scan tick, read each frame; replaced, never edited. */
	private List<Found> found = List.of();
	private int ticks;

	public CorpseEsp() {
		super("CorpseESP", Category.MINING, "Shows every mineshaft corpse through the walls", GLFW.GLFW_KEY_UNKNOWN);
		for (Corpse corpse : Corpse.values()) {
			shown.put(corpse, boolSetting(corpse.label + " corpses", "Show " + corpse.label + " corpses", true));
		}
		// see EntityEsp: gizmos may only be emitted inside the level renderer's collector
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw(Minecraft.getInstance()));
	}

	@Override
	public boolean automates() {
		return false;
	}

	/** Only ever draws inside a mineshaft, so being on costs nothing anywhere else. */
	@Override
	public boolean defaultEnabled() {
		return true;
	}

	@Override
	public void tick(Minecraft mc) {
		if (!Tab.area(mc).equals(AREA)) {
			found = List.of();
			return;
		}
		if (++ticks % RESCAN_TICKS != 0) {
			return;
		}
		AABB area = mc.player.getBoundingBox().inflate(RANGE);
		List<Found> scan = new ArrayList<>();
		// a corpse stand has no name of its own; the named, invisible ones are nametags
		for (ArmorStand stand : mc.level.getEntities(EntityTypeTest.forClass(ArmorStand.class), area,
				candidate -> !candidate.hasCustomName() && !candidate.isInvisible())) {
			Corpse type = Corpse.byHelmet(skyblockId(stand.getItemBySlot(EquipmentSlot.HEAD)));
			if (type != null) {
				scan.add(new Found(stand, type));
			}
		}
		found = List.copyOf(scan);
	}

	@Override
	protected void onToggle() {
		found = List.of();
	}

	@Override
	public String status() {
		return found.isEmpty() ? "" : found.size() + " corpses";
	}

	/** The id Hypixel stores on every item, e.g. "MINERAL_HELMET"; empty for a plain item. */
	private static String skyblockId(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		return data == null ? "" : data.copyTag().getStringOr("id", "");
	}

	private void draw(Minecraft mc) {
		if (!enabled() || mc.level == null || mc.player == null) {
			return;
		}
		Vec3 eye = mc.player.getEyePosition();
		for (Found corpse : found) {
			if (!shown.get(corpse.type()).get() || !corpse.stand().isAlive()) {
				continue; // switched off since the scan, or looted away
			}
			int color = corpse.type().color;
			AABB box = corpse.stand().getBoundingBox();
			Gizmos.cuboid(box, GizmoStyle.strokeAndFill(color, STROKE_WIDTH, (color & 0x00FFFFFF) | FILL_ALPHA))
					.setAlwaysOnTop();
			if (labels.get()) {
				Vec3 top = new Vec3(box.getCenter().x, box.maxY + LABEL_LIFT, box.getCenter().z);
				String label = String.format(Locale.ROOT, "%s corpse (%.0fm)", corpse.type().label, eye.distanceTo(top));
				Gizmos.billboardText(label, top, TextGizmo.Style.forColorAndCentered(color)).setAlwaysOnTop();
			}
		}
	}
}
