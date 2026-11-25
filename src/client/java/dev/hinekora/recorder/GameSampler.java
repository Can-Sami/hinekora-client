package dev.hinekora.recorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.hinekora.HinekoraClient;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.mining.TunnelsGuide;
import dev.hinekora.mixin.client.RecorderGameModeAccessor;
import dev.hinekora.util.Mobs;
import dev.hinekora.util.Tab;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Reads the game into JSON for one tick: the fast state every tick, and the
 * slow state (inventory, tab, sidebar, guide target...) as events only when
 * it changed. A reader rebuilds the slow state by carrying the last event of
 * each kind forward. Format: docs/recorder.md. Main thread only.
 */
final class GameSampler {
	private static final int HOTBAR_EVERY = 5;
	private static final int INVENTORY_EVERY = 10;
	private static final int SIDEBAR_EVERY = 10;
	private static final int COMMISSIONS_EVERY = 10;
	private static final int CONTAINER_EVERY = 5;
	private static final int TAB_EVERY = 20;
	private static final int VOXELS_EVERY = 20;
	private static final int MAX_ENTITIES = 64;
	private static final int MAX_LORE_LINES = 8;

	/** What to sample beyond the fixed set, from the feature's settings. */
	record Config(int voxelRadius, double entityRadius) {
	}

	private final Config config;
	/** Last emitted JSON per slow kind; an event goes out only when it changes. */
	private final Map<String, String> last = new HashMap<>();
	private Object lastLevel;

	GameSampler(Config config) {
		this.config = config;
	}

	/** The every-tick part, added straight onto the tick record. */
	void fast(Minecraft mc, JsonObject tick) {
		LocalPlayer player = mc.player;
		tick.add("p", vec(player.position(), 1000));
		tick.add("v", vec(player.getDeltaMovement(), 1000));
		tick.add("r", nums(round(player.getYRot(), 100), round(player.getXRot(), 100)));
		tick.addProperty("og", player.onGround());
		tick.addProperty("spr", player.isSprinting());
		tick.addProperty("snk", player.isShiftKeyDown());
		tick.addProperty("slot", player.getInventory().getSelectedSlot());
		flag(tick, "hc", player.horizontalCollision);
		flag(tick, "vc", player.verticalCollision);
		flag(tick, "wet", player.isInWater());
		flag(tick, "use", player.isUsingItem());
		if (player.hurtTime > 0) {
			tick.addProperty("hurt", player.hurtTime);
		}
		JsonArray mapped = mappedKeys(mc.options);
		if (!mapped.isEmpty()) {
			tick.add("km", mapped);
		}
		JsonElement look = look(mc);
		if (!look.isJsonNull()) {
			tick.add("look", look);
		}
		JsonElement dig = dig(mc);
		if (!dig.isJsonNull()) {
			tick.add("dig", dig);
		}
		Screen screen = mc.gui.screen();
		if (screen != null) {
			tick.add("cur", nums(round(mc.mouseHandler.getScaledXPos(mc.getWindow()), 10),
					round(mc.mouseHandler.getScaledYPos(mc.getWindow()), 10)));
		}
		JsonArray auto = automating();
		if (!auto.isEmpty()) {
			tick.add("auto", auto);
		}
	}

	/** The change-only part, handed out as events. */
	void slow(Minecraft mc, long tick, Consumer<JsonObject> emit) {
		if (mc.level != lastLevel) {
			lastLevel = mc.level;
			last.clear(); // a new world: say everything again rather than leave it implied
			emit.accept(event("world"));
		}
		LocalPlayer player = mc.player;
		changed("held", item(player.getMainHandItem()), emit);
		changed("hp", nums(round(player.getHealth(), 10), round(player.getMaxHealth(), 10)), emit);
		changed("screen", screen(mc.gui.screen()), emit);
		changed("wp", pointer(), emit);
		if (tick % HOTBAR_EVERY == 0) {
			changed("hotbar", slots(player.getInventory(), 0, 9), emit);
		}
		if (tick % INVENTORY_EVERY == 0) {
			changed("inv", slots(player.getInventory(), 0, 36), emit);
		}
		if (tick % COMMISSIONS_EVERY == 0) {
			changed("comm", commissions(mc), emit);
		}
		if (tick % SIDEBAR_EVERY == 0) {
			changed("sb", sidebar(mc), emit);
		}
		if (tick % TAB_EVERY == 0) {
			changed("area", new com.google.gson.JsonPrimitive(Tab.area(mc)), emit);
			changed("tab", strings(Tab.lines(mc)), emit);
		}
		if (tick % CONTAINER_EVERY == 0 && mc.gui.screen() instanceof AbstractContainerScreen<?> container) {
			changed("cont", container(container), emit);
		}
		if (config.entityRadius() > 0) {
			// every tick: how the others move is half of what the player reacts to
			changed("ents", entities(mc), emit);
		}
		if (tick % VOXELS_EVERY == 0 && config.voxelRadius() > 0) {
			emit.accept(voxels(mc));
		}
	}

	/** A block the server changed, anywhere it is loaded; with the "chunk" events this keeps the world current. */
	static JsonObject blockChange(BlockPos pos, BlockState state) {
		JsonObject event = event("blk");
		event.add("b", pos(pos));
		event.addProperty("id", blockId(state));
		String properties = ChunkDumper.properties(state);
		if (!properties.isEmpty()) {
			event.addProperty("st", properties);
		}
		return event;
	}

	/** One slot as a click event sees it, for the container the player has open. */
	static JsonElement clickedItem(Minecraft mc, int slot) {
		if (mc.player == null || slot < 0 || slot >= mc.player.containerMenu.slots.size()) {
			return JsonNull.INSTANCE;
		}
		return item(mc.player.containerMenu.getSlot(slot).getItem());
	}

	static JsonObject event(String kind) {
		JsonObject event = new JsonObject();
		event.addProperty("k", kind);
		return event;
	}

	static String strip(String text) {
		return text.replaceAll("§.", "").trim();
	}

	static JsonArray blockPos(BlockPos pos) {
		return pos(pos);
	}

	static JsonArray vec(Vec3 v, double scale) {
		return nums(round(v.x, scale), round(v.y, scale), round(v.z, scale));
	}

	private void changed(String kind, JsonElement value, Consumer<JsonObject> emit) {
		String text = value.toString();
		if (text.equals(last.get(kind))) {
			return;
		}
		last.put(kind, text);
		JsonObject event = event(kind);
		event.add("v", value);
		emit.accept(event);
	}

	private static JsonArray mappedKeys(Options options) {
		JsonArray down = new JsonArray();
		addIfDown(down, "fwd", options.keyUp);
		addIfDown(down, "back", options.keyDown);
		addIfDown(down, "left", options.keyLeft);
		addIfDown(down, "right", options.keyRight);
		addIfDown(down, "jump", options.keyJump);
		addIfDown(down, "sneak", options.keyShift);
		addIfDown(down, "sprint", options.keySprint);
		addIfDown(down, "attack", options.keyAttack);
		addIfDown(down, "use", options.keyUse);
		return down;
	}

	private static void addIfDown(JsonArray down, String name, KeyMapping key) {
		if (key.isDown()) {
			down.add(name);
		}
	}

	private static JsonElement look(Minecraft mc) {
		HitResult hit = mc.hitResult;
		if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
			JsonObject look = new JsonObject();
			look.add("b", pos(block.getBlockPos()));
			look.addProperty("id", blockId(mc.level.getBlockState(block.getBlockPos())));
			look.addProperty("f", block.getDirection().getSerializedName());
			look.addProperty("d", round(hit.getLocation().distanceTo(mc.player.getEyePosition()), 100));
			return look;
		}
		if (hit instanceof EntityHitResult entity) {
			return entity(entity.getEntity());
		}
		return JsonNull.INSTANCE;
	}

	private static JsonElement dig(Minecraft mc) {
		if (!mc.gameMode.isDestroying()) {
			return JsonNull.INSTANCE;
		}
		RecorderGameModeAccessor mode = (RecorderGameModeAccessor) mc.gameMode;
		JsonObject dig = new JsonObject();
		dig.add("b", pos(mode.hinekora$destroyBlockPos()));
		dig.addProperty("p", round(mode.hinekora$destroyProgress(), 1000));
		return dig;
	}

	/** The macros switched on this tick; empty means every input in it was the player's. */
	private static JsonArray automating() {
		JsonArray names = new JsonArray();
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature.enabled() && feature.automates()) {
				names.add(feature.name());
			}
		}
		return names;
	}

	private static JsonElement screen(Screen screen) {
		if (screen == null) {
			return JsonNull.INSTANCE;
		}
		JsonObject out = new JsonObject();
		out.addProperty("cls", screen.getClass().getSimpleName());
		out.addProperty("title", strip(screen.getTitle().getString()));
		return out;
	}

	private static JsonElement pointer() {
		for (Feature feature : HinekoraClient.FEATURES) {
			if (feature instanceof TunnelsGuide guide) {
				TunnelsGuide.Pointer pointer = guide.pointer();
				if (pointer == null) {
					return JsonNull.INSTANCE;
				}
				JsonObject out = new JsonObject();
				out.addProperty("kind", pointer.kind());
				out.addProperty("name", pointer.name());
				out.add("spot", vec(pointer.spot(), 10));
				out.add("next", vec(pointer.next(), 10));
				// whole blocks: a length that changes every step would be an event every tick
				out.addProperty("len", Math.round(pointer.pathLength()));
				return out;
			}
		}
		return JsonNull.INSTANCE;
	}

	private static JsonArray slots(Inventory inventory, int from, int to) {
		JsonArray out = new JsonArray();
		for (int i = from; i < to; i++) {
			out.add(item(inventory.getItem(i)));
		}
		return out;
	}

	private static JsonElement commissions(Minecraft mc) {
		JsonArray out = new JsonArray();
		for (Tab.Commission commission : Tab.commissions(mc)) {
			out.add(mixed(commission.name(), round(commission.progress(), 1000)));
		}
		return out;
	}

	private static JsonElement sidebar(Minecraft mc) {
		Scoreboard scoreboard = mc.level.getScoreboard();
		Objective objective = scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR);
		if (objective == null) {
			return JsonNull.INSTANCE;
		}
		List<PlayerScoreEntry> entries = new ArrayList<>(scoreboard.listPlayerScores(objective));
		entries.removeIf(PlayerScoreEntry::isHidden);
		entries.sort(Comparator.comparingInt(PlayerScoreEntry::value).reversed());
		JsonArray lines = new JsonArray();
		lines.add(strip(objective.getDisplayName().getString()));
		for (PlayerScoreEntry entry : entries) {
			PlayerTeam team = scoreboard.getPlayersTeam(entry.owner());
			lines.add(strip(PlayerTeam.formatNameForTeam(team, entry.ownerName()).getString()));
		}
		return lines;
	}

	/** The container's own slots, not the player inventory shown under it. */
	private static JsonElement container(AbstractContainerScreen<?> screen) {
		JsonArray out = new JsonArray();
		for (Slot slot : screen.getMenu().slots) {
			if (slot.container instanceof Inventory || slot.getItem().isEmpty()) {
				continue;
			}
			JsonObject item = (JsonObject) item(slot.getItem());
			item.addProperty("i", slot.index);
			JsonArray lore = lore(slot.getItem());
			if (!lore.isEmpty()) {
				item.add("lore", lore);
			}
			out.add(item);
		}
		return out;
	}

	private JsonElement entities(Minecraft mc) {
		LocalPlayer player = mc.player;
		double radius = config.entityRadius();
		List<Entity> near = new ArrayList<>(mc.level.getEntities(player, new AABB(player.blockPosition()).inflate(radius),
				entity -> entity.distanceToSqr(player) <= radius * radius));
		near.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(player)));
		JsonArray out = new JsonArray();
		for (Entity entity : near.subList(0, Math.min(MAX_ENTITIES, near.size()))) {
			JsonObject json = entity(entity);
			json.add("p", vec(entity.position(), 100));
			describe(entity, json);
			out.add(json);
		}
		return out;
	}

	/** A cube of blocks around the player's feet, x fastest, then z, then y. */
	private JsonObject voxels(Minecraft mc) {
		int radius = config.voxelRadius();
		BlockPos centre = mc.player.blockPosition();
		List<String> ids = new ArrayList<>();
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int dy = -radius; dy <= radius; dy++) {
			for (int dz = -radius; dz <= radius; dz++) {
				for (int dx = -radius; dx <= radius; dx++) {
					at.set(centre.getX() + dx, centre.getY() + dy, centre.getZ() + dz);
					ids.add(blockId(mc.level.getBlockState(at)));
				}
			}
		}
		VoxelCodec.Encoded encoded = VoxelCodec.encode(ids);
		JsonObject event = event("vox");
		event.add("o", pos(centre.offset(-radius, -radius, -radius)));
		event.addProperty("n", radius * 2 + 1);
		event.add("pal", strings(encoded.palette()));
		event.addProperty("w", encoded.width());
		event.addProperty("idx", encoded.indices());
		return event;
	}

	/** What tells one entity of a type from another, and where it is facing. */
	private static void describe(Entity entity, JsonObject json) {
		// how wide and how tall: a baby zombie and a zombie share a type, and aiming at one's middle is not
		// aiming at the other's
		json.add("bb", nums(round(entity.getBbWidth(), 100), round(entity.getBbHeight(), 100)));
		flag(json, "iv", entity.isInvisible());
		flag(json, "pl", Mobs.isRealPlayer(entity));
		if (!(entity instanceof LivingEntity living)) {
			return;
		}
		json.add("r", nums(Math.round(Mth.wrapDegrees(living.getYHeadRot())), Math.round(living.getXRot())));
		if (!(living instanceof ArmorStand)) {
			json.addProperty("hp", round(living.getHealth(), 10));
		}
		// Hypixel builds its custom things out of what an armor stand wears: a corpse is its helmet
		JsonObject worn = new JsonObject();
		wear(worn, "h", living.getItemBySlot(EquipmentSlot.HEAD));
		wear(worn, "m", living.getItemBySlot(EquipmentSlot.MAINHAND));
		if (worn.size() > 0) {
			json.add("eq", worn);
		}
	}

	private static void wear(JsonObject worn, String key, ItemStack stack) {
		if (!stack.isEmpty()) {
			String skyblock = skyblockId(stack);
			worn.addProperty(key, skyblock.isEmpty() ? BuiltInRegistries.ITEM.getKey(stack.getItem()).toString() : skyblock);
		}
	}

	/** Booleans that are nearly always false are written only when true. */
	private static void flag(JsonObject json, String key, boolean value) {
		if (value) {
			json.addProperty(key, true);
		}
	}

	private static JsonObject entity(Entity entity) {
		JsonObject json = new JsonObject();
		json.addProperty("e", entity.getId());
		json.addProperty("t", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath());
		if (entity.hasCustomName() && entity.getCustomName() != null) {
			json.addProperty("n", strip(entity.getCustomName().getString()));
		} else if (entity instanceof net.minecraft.world.entity.player.Player) {
			json.addProperty("n", entity.getName().getString());
		}
		return json;
	}

	static JsonElement item(ItemStack stack) {
		if (stack.isEmpty()) {
			return JsonNull.INSTANCE;
		}
		JsonObject json = new JsonObject();
		String skyblock = skyblockId(stack);
		if (skyblock.isEmpty()) {
			json.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
		} else {
			json.addProperty("sb", skyblock);
		}
		json.addProperty("name", strip(stack.getHoverName().getString()));
		if (stack.getCount() > 1) {
			json.addProperty("n", stack.getCount());
		}
		return json;
	}

	/** The id Hypixel stores on every item, e.g. "MITHRIL_ORE"; empty for a plain item. */
	private static String skyblockId(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		return data == null ? "" : data.copyTag().getStringOr("id", "");
	}

	private static JsonArray lore(ItemStack stack) {
		JsonArray out = new JsonArray();
		ItemLore lore = stack.get(DataComponents.LORE);
		if (lore != null) {
			lore.lines().stream().limit(MAX_LORE_LINES).map(line -> strip(line.getString())).forEach(out::add);
		}
		return out;
	}

	private static String blockId(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
	}

	private static JsonArray pos(BlockPos pos) {
		return nums(pos.getX(), pos.getY(), pos.getZ());
	}

	private static JsonArray strings(List<String> values) {
		JsonArray out = new JsonArray();
		values.forEach(out::add);
		return out;
	}

	private static JsonArray nums(double... values) {
		JsonArray out = new JsonArray();
		for (double value : values) {
			if (value == Math.rint(value) && Math.abs(value) < 1e15) {
				out.add((long) value);
			} else {
				out.add(value);
			}
		}
		return out;
	}

	private static JsonArray mixed(String name, double value) {
		JsonArray out = new JsonArray();
		out.add(name);
		out.add(value);
		return out;
	}

	static double round(double value, double scale) {
		return Math.round(value * scale) / scale;
	}
}
