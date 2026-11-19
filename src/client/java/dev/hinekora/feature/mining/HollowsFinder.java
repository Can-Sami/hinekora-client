package dev.hinekora.feature.mining;

import dev.hinekora.feature.Category;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Setting;
import dev.hinekora.safety.Alert;
import dev.hinekora.util.Tab;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Finds the Mithril Deposits structures of the Crystal Hollows and marks them.
 * They generate somewhere new every lobby, so there is no coordinate to save;
 * each has to be found again each time.
 * <ul>
 * <li><b>Dragon's Lair</b>, two ways. <i>Sound</i> is SBO's: the dragon in the
 * lair flaps its wings and the server plays that sound (1.8's
 * mob.enderdragon.wings, entity.ender_dragon.flap here) at the lair for
 * everyone in range, so the first flap heard is the lair; nothing to scan, but
 * hostile mob sounds must be on and sounds only carry a few chunks.
 * <i>Blocks</i> is Pigeon's and skydiao's: every chunk the server sends is
 * searched for the lair's floor (see {@link LairFloor}), which finds it the
 * moment the chunk arrives.</li>
 * <li><b>Mines of Divan</b>, skydiao's way: the structure's crystal hangs on a
 * barrier block, and the only barriers in the quadrant outside the nucleus are
 * that one, at a fixed height.</li>
 * </ul>
 * Reads and draws only; sends nothing.
 */
public class HollowsFinder extends Feature {
	private enum Structure {
		LAIR("Dragon's Lair", 0xFFFFAA00),
		DIVAN("Mines of Divan", 0xFF55FF55);

		final String label;
		final int color;

		Structure(String label, int color) {
			this.label = label;
			this.color = color;
		}
	}

	private static final String SOUND = "Sound";
	private static final String BLOCKS = "Blocks";
	private static final String AREA = "Crystal Hollows";
	/** The quadrant both structures generate in, block coordinates; Pigeon's SkyblockUtil. */
	private static final BoundingBox MITHRIL_DEPOSITS = new BoundingBox(512, 64, 201, 824, 189, 513);
	/** The nucleus overlaps every quadrant and is built from decorative blocks, barriers included. */
	private static final BoundingBox NUCLEUS = new BoundingBox(462, 63, 461, 564, 181, 565);
	/** Where skydiao's scanner looks for the green crystal's barrier. ponytail: widen to the quadrant's 64..189 if it ever misses. */
	private static final int DIVAN_CRYSTAL_MIN_Y = 97;
	private static final int DIVAN_CRYSTAL_MAX_Y = 102;
	private static final int CHUNKS_PER_TICK = 2;
	private static final float STROKE_WIDTH = 2.0f;
	private static final int FILL_ALPHA = 0x40000000;
	private static final double LABEL_LIFT = 1.2;

	/** The one instance, for the packet hooks in ClientPacketListenerMixin. */
	private static HollowsFinder instance;

	private final Setting.Bool lair = boolSetting("Dragon's Lair", "Find the Dragon's Lair", true);
	private final Setting.Bool divan = boolSetting("Mines of Divan", "Find the Mines of Divan by their crystal's barrier block", true);
	private final Setting.Choice lairMethod = choiceSetting("Lair method", "How the Dragon's Lair is found", List.of(
			new Setting.Choice.Option(SOUND, "Mark where the dragon's wing flap was played; needs hostile mob sounds on"),
			new Setting.Choice.Option(BLOCKS, "Search each chunk as it loads for the sandstone-and-terracotta floor")));

	private Object level;
	private String lastConfig = "";
	private String area = "";
	/** Replaced, never edited in place: the render thread reads it. */
	private Map<Structure, BlockPos> found = new EnumMap<>(Structure.class);
	/** Chunks not searched yet; a chunk is queued the moment the server sends it. */
	private final Deque<ChunkPos> pending = new ArrayDeque<>();
	/** Lair floor candidates whose 5x5 reaches into a chunk that has not arrived yet. */
	private final List<BlockPos> unresolved = new ArrayList<>();

	public HollowsFinder() {
		super("HollowsFinder", Category.MINING,
				"Find the Dragon's Lair and the Mines of Divan in the Crystal Hollows", GLFW.GLFW_KEY_UNKNOWN);
		instance = this;
		// see EntityEsp: gizmos may only be emitted inside the level renderer's collector
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw(Minecraft.getInstance()));
	}

	@Override
	public boolean automates() {
		return false;
	}

	@Override
	public String status() {
		if (!inHollows()) {
			return "not in Crystal Hollows";
		}
		Map<Structure, BlockPos> at = found;
		StringJoiner parts = new StringJoiner(" · ");
		if (lair.get()) {
			parts.add("Lair " + (at.containsKey(Structure.LAIR) ? coords(at.get(Structure.LAIR))
					: lairMethod.is(SOUND) ? "listening" : "searching"));
		}
		if (divan.get()) {
			parts.add("Divan " + (at.containsKey(Structure.DIVAN) ? coords(at.get(Structure.DIVAN)) : "searching"));
		}
		return parts + (scansChunks() ? " (" + pending.size() + " chunks)" : "");
	}

	@Override
	protected void onToggle() {
		reset(Minecraft.getInstance());
	}

	@Override
	public void tick(Minecraft mc) {
		if (mc.level != level) {
			level = mc.level; // another lobby, another set of structures
			reset(mc);
		}
		String config = lairMethod.get() + lair.get() + divan.get();
		if (!config.equals(lastConfig)) {
			lastConfig = config;
			requeue(mc); // a structure switched on now needs the chunks that are already here
		}
		area = Tab.area(mc);
		if (!inHollows() || !scansChunks()) {
			return;
		}
		List<BlockPos> retry = List.copyOf(unresolved);
		unresolved.clear();
		for (BlockPos floor : retry) {
			if (wanted(Structure.LAIR)) {
				resolveLair(mc, floor); // parks it again if its chunks are still missing
			}
		}
		for (int i = 0; i < CHUNKS_PER_TICK && scansChunks() && !pending.isEmpty(); i++) {
			search(mc, pending.poll());
		}
	}

	/** Every sound the server plays, on the main thread. */
	public static void onSound(ClientboundSoundPacket packet) {
		HollowsFinder self = instance;
		if (self == null || !self.enabled() || !self.wanted(Structure.LAIR) || !self.lairMethod.is(SOUND)
				|| !self.inHollows()) {
			return;
		}
		// by location, not identity or key: a sound the server sends inline arrives as a
		// direct holder, which has no key and never matches a registry constant
		if (SoundEvents.ENDER_DRAGON_FLAP.location().equals(packet.getSound().value().location())) {
			self.report(Minecraft.getInstance(), Structure.LAIR,
					BlockPos.containing(packet.getX(), packet.getY(), packet.getZ()));
		}
	}

	/** Every chunk the server sends, on the main thread. */
	public static void onChunk(ClientboundLevelChunkWithLightPacket packet) {
		HollowsFinder self = instance;
		if (self == null || !self.enabled() || !self.scansChunks()) {
			return;
		}
		ChunkPos pos = new ChunkPos(packet.getX(), packet.getZ());
		if (overlapsDeposits(pos)) {
			self.pending.add(pos);
		}
	}

	private boolean inHollows() {
		return AREA.equals(area);
	}

	/** Switched on and not found yet. */
	private boolean wanted(Structure structure) {
		return (structure == Structure.LAIR ? lair : divan).get() && !found.containsKey(structure);
	}

	/** Whether anything still wanted is found by reading chunks. */
	private boolean scansChunks() {
		return wanted(Structure.DIVAN) || (wanted(Structure.LAIR) && lairMethod.is(BLOCKS));
	}

	private void reset(Minecraft mc) {
		found = new EnumMap<>(Structure.class);
		requeue(mc);
	}

	/** Drops the queue and refills it with the chunks already here, which never arrive again. */
	private void requeue(Minecraft mc) {
		pending.clear();
		unresolved.clear();
		// this also re-queues what came in the same tick as the world change that cleared it
		if (enabled() && scansChunks() && mc.level != null && mc.player != null) {
			ChunkPos center = mc.player.chunkPosition();
			int radius = mc.options.renderDistance().get();
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					ChunkPos pos = new ChunkPos(center.x() + dx, center.z() + dz);
					if (overlapsDeposits(pos) && mc.level.getChunkSource().hasChunk(pos.x(), pos.z())) {
						pending.add(pos);
					}
				}
			}
		}
	}

	private static boolean overlapsDeposits(ChunkPos pos) {
		return pos.getMaxBlockX() >= MITHRIL_DEPOSITS.minX() && pos.getMinBlockX() <= MITHRIL_DEPOSITS.maxX()
				&& pos.getMaxBlockZ() >= MITHRIL_DEPOSITS.minZ() && pos.getMinBlockZ() <= MITHRIL_DEPOSITS.maxZ();
	}

	private static boolean inDeposits(BlockPos pos) {
		return MITHRIL_DEPOSITS.isInside(pos) && !NUCLEUS.isInside(pos);
	}

	/** One pass over the chunk: a barrier at crystal height is the mines, sandstone under terracotta a lair candidate. */
	private void search(Minecraft mc, ChunkPos pos) {
		if (!mc.level.getChunkSource().hasChunk(pos.x(), pos.z())) {
			return; // gone again before its turn came; it will be sent afresh if we come back
		}
		LevelChunk chunk = mc.level.getChunk(pos.x(), pos.z());
		boolean wantDivan = wanted(Structure.DIVAN);
		boolean wantLair = wanted(Structure.LAIR) && lairMethod.is(BLOCKS);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
			for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
				for (int y = MITHRIL_DEPOSITS.minY(); y < MITHRIL_DEPOSITS.maxY(); y++) {
					BlockState state = chunk.getBlockState(cursor.set(x, y, z));
					if (wantDivan && y >= DIVAN_CRYSTAL_MIN_Y && y <= DIVAN_CRYSTAL_MAX_Y && state.is(Blocks.BARRIER)
							&& inDeposits(cursor)) {
						report(mc, Structure.DIVAN, cursor.immutable());
						wantDivan = false;
					} else if (wantLair && state.is(Blocks.SMOOTH_SANDSTONE)
							&& chunk.getBlockState(cursor.move(0, 1, 0)).is(Blocks.DYED_TERRACOTTA.red())
							&& resolveLair(mc, new BlockPos(x, y, z))) {
						wantLair = false;
					}
					if (!wantDivan && !wantLair) {
						return;
					}
				}
			}
		}
	}

	/** True when this floor block is the lair; parks it when a neighbouring chunk is still missing. */
	private boolean resolveLair(Minecraft mc, BlockPos floor) {
		if (!inDeposits(floor)) {
			return false;
		}
		if (!patternLoaded(mc, floor)) {
			unresolved.add(floor);
			return false;
		}
		if (LairFloor.matches(floor,
				p -> mc.level.getBlockState(p).is(Blocks.SMOOTH_SANDSTONE),
				p -> mc.level.getBlockState(p).is(Blocks.DYED_TERRACOTTA.red()))) {
			report(mc, Structure.LAIR, floor);
			return true;
		}
		return false;
	}

	/** The 5x5 spans at most four chunks, so its corners say whether all of it is here. */
	private static boolean patternLoaded(Minecraft mc, BlockPos floor) {
		int r = LairFloor.RADIUS;
		return mc.level.isLoaded(floor.offset(-r, 0, -r)) && mc.level.isLoaded(floor.offset(r, 0, -r))
				&& mc.level.isLoaded(floor.offset(-r, 0, r)) && mc.level.isLoaded(floor.offset(r, 0, r));
	}

	private void report(Minecraft mc, Structure structure, BlockPos pos) {
		Map<Structure, BlockPos> next = new EnumMap<>(found);
		next.put(structure, pos);
		found = next;
		if (!scansChunks()) {
			pending.clear();
			unresolved.clear();
		}
		Alert.soft(mc, structure.label + " at " + coords(pos));
	}

	private static String coords(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private void draw(Minecraft mc) {
		if (!enabled() || mc.level == null || mc.player == null) {
			return;
		}
		Vec3 eye = mc.player.getEyePosition();
		for (Map.Entry<Structure, BlockPos> entry : found.entrySet()) {
			int color = entry.getKey().color;
			BlockPos at = entry.getValue();
			Gizmos.cuboid(at, GizmoStyle.strokeAndFill(color, STROKE_WIDTH, (color & 0x00FFFFFF) | FILL_ALPHA))
					.setAlwaysOnTop();
			Vec3 center = Vec3.atCenterOf(at);
			String label = String.format(Locale.ROOT, "%s (%.0fm)", entry.getKey().label, eye.distanceTo(center));
			Gizmos.billboardText(label, center.add(0, LABEL_LIFT, 0), TextGizmo.Style.whiteAndCentered()).setAlwaysOnTop();
		}
	}
}
