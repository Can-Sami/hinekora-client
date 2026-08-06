package dev.hinekora.util;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Working out what a server's mob actually <em>is</em>.
 *
 * <p>Vanilla entity types say almost nothing on a server like Hypixel: the same
 * zombie class is a dozen different creatures depending on its nametag, plenty
 * of "mobs" are player entities wearing a skin, and the name is frequently not
 * on the creature at all but on an invisible armor stand floating above it. So
 * anything that picks targets has to read names, and has to look up as well as
 * at the entity.
 *
 * <p>The one thing that must never be matched is a real human. Fake players a
 * server spawns carry version-2 UUIDs while a real account's is version 4, so
 * that single comparison keeps a name filter from ever aiming at a person.
 */
public final class Mobs {
	/** How far above an entity its nametag stand can float and still be its own. */
	private static final double TAG_HEIGHT = 1.2;
	/** Horizontal slack for a tag that is not perfectly centred. */
	private static final double TAG_SPREAD = 0.6;

	private Mobs() {
	}

	/**
	 * The name a filter should match against: the entity's own custom name when
	 * it has one, otherwise the nametag stand sitting above it, otherwise its
	 * plain type name. Formatting codes are already gone — getString drops them.
	 */
	public static String nameOf(Minecraft mc, Entity entity) {
		if (entity.hasCustomName()) {
			return entity.getCustomName().getString();
		}
		String tag = nametagAbove(mc, entity);
		return tag != null ? tag : entity.getName().getString();
	}

	/** The custom name of an invisible stand hovering over {@code entity}, or null. */
	private static String nametagAbove(Minecraft mc, Entity entity) {
		AABB above = new AABB(
				entity.getX() - TAG_SPREAD, entity.getY() + entity.getBbHeight() - 0.2,
				entity.getZ() - TAG_SPREAD,
				entity.getX() + TAG_SPREAD, entity.getY() + entity.getBbHeight() + TAG_HEIGHT,
				entity.getZ() + TAG_SPREAD);
		for (ArmorStand stand : mc.level.getEntitiesOfClass(ArmorStand.class, above,
				candidate -> candidate.hasCustomName())) {
			return stand.getCustomName().getString();
		}
		return null;
	}

	/**
	 * Whether this is a real person rather than something the server spawned.
	 * A name filter must never target one, however the server has dressed its
	 * mobs up.
	 */
	public static boolean isRealPlayer(Entity entity) {
		return entity instanceof Player && entity.getUUID().version() == 4;
	}

	/** Something a name filter is allowed to consider at all. */
	public static boolean targetable(Minecraft mc, Entity entity) {
		return entity != mc.player
				&& entity.isAlive()
				&& !entity.isInvisible()
				&& !entity.isSpectator()
				&& !(entity instanceof ArmorStand)
				&& !isRealPlayer(entity);
	}
}
