package dev.hinekora.feature.visual;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.util.Mobs;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoProperties;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Outlines nearby players and mobs, colour-coded by what they are, optionally
 * through walls. Drawing goes through vanilla's own gizmo API, so there is no
 * custom pipeline to break on a resource reload and nothing to draw at all
 * unless the server already sent us the entity. Purely local rendering: no
 * packets, no interaction, nothing a server can observe.
 */
public class EntityEsp extends Feature {
	private static final int PLAYER_COLOR = 0xFFFF4D4D;
	private static final int HOSTILE_COLOR = 0xFFFFB030;
	private static final int PASSIVE_COLOR = 0xFF57E389;
	/** Anything the name filter picked out, drawn apart from the type colours. */
	private static final int NAMED_COLOR = 0xFFC792EA;
	private static final float STROKE_WIDTH = 2.0f;
	/** Colour value meaning "this entity is not shown"; fully transparent anyway. */
	private static final int SKIP = 0;

	private final Setting.Num range = numSetting("Range",
			"How far out entities are outlined", 32, 8, 64, 4, "blocks");
	private final Setting.Bool players = boolSetting("Players",
			"Outline other players", true);
	private final Setting.Bool hostiles = boolSetting("Hostile mobs",
			"Outline mobs that can attack you", true);
	private final Setting.Bool passives = boolSetting("Passive mobs",
			"Outline animals and other harmless mobs", false);
	/**
	 * Names to highlight regardless of what the client thinks the entity is. A
	 * server names its mobs rather than giving them distinct types, so the ones
	 * worth seeing — a Zealot among a hundred endermen — cannot be picked out by
	 * category. Edit with /hesp.
	 */
	private final Setting.Names highlight = nameSetting("Highlight",
			"Mob names to outline whatever their type; edit with /hesp");
	private final Setting.Bool onlyHighlight = boolSetting("Only highlighted",
			"Hide everything that is not on the Highlight list", false);
	private final Setting.Bool throughWalls = boolSetting("Through walls",
			"Draw boxes on top of terrain instead of behind it", true);

	/** Rebuilt each tick, read each frame; both run on the client thread. */
	private final List<Entity> shown = new ArrayList<>();

	public EntityEsp() {
		super("EntityESP", Category.VISUAL, "Outlines nearby players and mobs", GLFW.GLFW_KEY_UNKNOWN);
		// Gizmos.* throws unless a collector is bound to the current frame, so
		// nothing may be emitted from tick(); this event fires inside the level
		// renderer's collector, immediately before it finalizes the frame's gizmos
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw(Minecraft.getInstance()));
	}

	/**
	 * Only the scan runs on the tick; boxes are emitted per frame. Rescanning at
	 * render rate would run a level-wide entity query a few hundred times a
	 * second for a list that cannot change between ticks.
	 */
	/** Reads entities the server already sent and draws them; sends nothing. */
	@Override
	public boolean automates() {
		return false;
	}

	/** The highlight filter, so /hesp can edit it from what the crosshair is on. */
	public Setting.Names highlight() {
		return highlight;
	}

	@Override
	public void tick(Minecraft mc) {
		// no mc.gui.screen() guard: this draws nothing and touches nothing in the world,
		// and boxes vanishing the moment a container opens would be worse than useless
		AABB area = mc.player.getBoundingBox().inflate(range.get());
		shown.clear();
		for (Entity entity : mc.level.getEntities(mc.player, area)) {
			if (colorFor(entity) != SKIP) {
				shown.add(entity);
			}
		}
	}

	@Override
	protected void onToggle() {
		shown.clear();
	}

	private void draw(Minecraft mc) {
		if (!enabled() || mc.level == null) {
			return;
		}
		float partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		boolean onTop = throughWalls.get();
		for (Entity entity : shown) {
			int color = colorFor(entity);
			if (color == SKIP || !entity.isAlive()) {
				continue; // died or was filtered out by a setting since the last scan
			}
			GizmoProperties gizmo = Gizmos.cuboid(
					interpolatedBox(entity, partialTick), GizmoStyle.stroke(color, STROKE_WIDTH));
			if (onTop) {
				gizmo.setAlwaysOnTop();
			}
		}
	}

	/**
	 * A hitbox only moves on ticks, while the entity model is drawn interpolated
	 * between them, so an uncorrected box visibly trails anything that is moving.
	 */
	private static AABB interpolatedBox(Entity entity, float partialTick) {
		return entity.getBoundingBox()
				.move(entity.getPosition(partialTick).subtract(entity.position()));
	}

	/** ARGB to outline this entity in, or {@link #SKIP} if it is not shown. */
	// ponytail: MobCategory is what the server itself classifies mobs by; good enough
	// until a server shows up whose "passive" mobs are registered as monsters
	private int colorFor(Entity entity) {
		if (entity.isSpectator()) {
			return SKIP;
		}
		if (!highlight.get().isEmpty()
				&& highlight.matches(Mobs.nameOf(Minecraft.getInstance(), entity))) {
			return NAMED_COLOR; // a deliberate name beats every type rule below
		}
		if (onlyHighlight.get()) {
			return SKIP;
		}
		if (entity instanceof Player) {
			return players.get() ? PLAYER_COLOR : SKIP;
		}
		if (!(entity instanceof Mob)) {
			return SKIP; // items, projectiles, armor stands: noise, not targets
		}
		return entity.getType().getCategory() == MobCategory.MONSTER
				? (hostiles.get() ? HOSTILE_COLOR : SKIP)
				: (passives.get() ? PASSIVE_COLOR : SKIP);
	}
}
