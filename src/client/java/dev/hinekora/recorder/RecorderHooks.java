package dev.hinekora.recorder;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Where the mixins hand the recorder what they see. Each call is a no-op
 * unless a recording is running, so the hooks cost one volatile read the
 * rest of the time. All of them arrive on the main thread.
 */
public final class RecorderHooks {
	private static volatile Session active;
	/** Stopped sessions whose files may still be finishing; the game must not exit under them. */
	private static final List<Session> finishing = new CopyOnWriteArrayList<>();
	private static final Duration EXIT_WAIT = Duration.ofSeconds(30);
	/** When the player last touched the mouse or keyboard, recording or not; auto record idles on it. */
	private static volatile long lastInputNanos = System.nanoTime();
	private static volatile Consumer<String> tap;
	/** Where the player stood when a position packet arrived; main thread only. */
	private static Vec3 teleportFrom;

	private RecorderHooks() {
	}

	static void attach(Session session) {
		active = session;
	}

	static Session detach() {
		Session session = active;
		active = null;
		return session;
	}

	/** Hands over a stopped session to be waited for at exit, and forgets the ones already done. */
	static void finishing(Session session) {
		finishing.removeIf(done -> done.awaitFinished(Duration.ZERO));
		finishing.add(session);
	}

	static Session session() {
		return active;
	}

	public static boolean recording() {
		return active != null;
	}

	/**
	 * Hands every tick line to {@code listener} as it is written, on the main
	 * thread, before the next tick's input is read; null to stop. One listener:
	 * the Agent, which answers each line with the input for the next tick.
	 */
	public static void tap(Consumer<String> listener) {
		tap = listener;
	}

	static void line(String text) {
		Consumer<String> listener = tap;
		if (listener != null) {
			listener.accept(text);
		}
	}

	/** Something other than the player's hands is playing; auto record must not call it idle. */
	public static void keepAwake() {
		lastInputNanos = System.nanoTime();
	}

	static long nanosSinceInput() {
		return System.nanoTime() - lastInputNanos;
	}

	/** Only input the game is listening to counts: a mouse crossing an unfocused window is not playing. */
	private static void touched() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && mc.isWindowActive()) {
			lastInputNanos = System.nanoTime();
		}
	}

	/** Keys typed into chat, signs or an anvil spell out text (commands, passwords); those are not kept. */
	public static void key(int key, int action) {
		touched();
		Session session = inWorld();
		if (session != null && !typing(Minecraft.getInstance().gui.screen())) {
			session.input().key(key, action, System.nanoTime());
		}
	}

	public static void button(int button, int action) {
		touched();
		Session session = inWorld();
		if (session != null) {
			session.input().button(button, action, System.nanoTime());
		}
	}

	public static void move(double dx, double dy) {
		touched();
		Session session = inWorld();
		if (session != null) {
			session.input().move(dx, dy);
		}
	}

	public static void scroll(double x, double y) {
		touched();
		Session session = inWorld();
		if (session != null) {
			session.input().scroll(x, y);
		}
	}

	public static void chat(Component message) {
		text("chat", message);
	}

	public static void title(Component title) {
		text("title", title);
	}

	public static void subtitle(Component subtitle) {
		text("sub", subtitle);
	}

	public static void actionBar(Component message) {
		Session session = active;
		if (session != null && message != null) {
			session.actionBar(GameSampler.strip(message.getString()));
		}
	}

	/** A click in a container screen, whoever made it; the tick's "auto" says whether a macro was on. */
	public static void click(int containerId, int slot, int button, String input) {
		Session session = active;
		if (session == null) {
			return;
		}
		JsonObject event = GameSampler.event("click");
		event.addProperty("c", containerId);
		event.addProperty("s", slot);
		event.addProperty("b", button);
		event.addProperty("a", input);
		event.add("item", GameSampler.clickedItem(Minecraft.getInstance(), slot));
		session.event(event);
	}

	public static void block(BlockPos pos, BlockState state) {
		Session session = active;
		if (session != null) {
			session.blockChange(pos, state);
		}
	}

	/** The server sent or replaced a chunk; it is written out over the next ticks. */
	public static void chunk(int x, int z) {
		Session session = active;
		if (session != null) {
			session.chunk(x, z);
		}
	}

	/** A crack stage on a block. Where the server times the mining, this is the only progress there is. */
	public static void breakStage(ClientboundBlockDestructionPacket packet) {
		Session session = active;
		if (session == null) {
			return;
		}
		JsonObject event = GameSampler.event("brk");
		event.addProperty("e", packet.getId());
		event.add("b", GameSampler.blockPos(packet.getPos()));
		event.addProperty("s", packet.getProgress());
		session.event(event);
	}

	public static void sound(ClientboundSoundPacket packet) {
		Session session = active;
		if (session == null) {
			return;
		}
		JsonObject event = sound(packet.getSound().value().location().toString(), packet.getVolume(), packet.getPitch());
		event.add("p", GameSampler.vec(new Vec3(packet.getX(), packet.getY(), packet.getZ()), 10));
		session.event(event);
	}

	public static void sound(ClientboundSoundEntityPacket packet) {
		Session session = active;
		if (session == null) {
			return;
		}
		JsonObject event = sound(packet.getSound().value().location().toString(), packet.getVolume(), packet.getPitch());
		event.addProperty("e", packet.getId());
		session.event(event);
	}

	private static JsonObject sound(String id, float volume, float pitch) {
		JsonObject event = GameSampler.event("snd");
		event.addProperty("id", id);
		event.addProperty("vol", GameSampler.round(volume, 100));
		event.addProperty("pitch", GameSampler.round(pitch, 100));
		return event;
	}

	/** Particles the server asked for; the client's own (footsteps, block dust) never pass here. */
	public static void particle(ClientboundLevelParticlesPacket packet) {
		Session session = active;
		if (session == null || !session.takeParticle()) {
			return;
		}
		JsonObject event = GameSampler.event("par");
		event.addProperty("id", BuiltInRegistries.PARTICLE_TYPE.getKey(packet.getParticle().getType()).getPath());
		event.add("p", GameSampler.vec(new Vec3(packet.getX(), packet.getY(), packet.getZ()), 10));
		if (packet.getCount() > 1) {
			event.addProperty("n", packet.getCount());
		}
		session.event(event);
	}

	/** The server pushed the player: a hit, an explosion, a launch pad. */
	public static void motion(ClientboundSetEntityMotionPacket packet) {
		Session session = active;
		LocalPlayer player = Minecraft.getInstance().player;
		if (session == null || player == null || packet.id() != player.getId()) {
			return;
		}
		JsonObject event = GameSampler.event("kb");
		event.add("v", GameSampler.vec(packet.movement(), 1000));
		session.event(event);
	}

	/** A position packet is about to be applied; remember where it moves the player from. */
	public static void teleporting() {
		LocalPlayer player = Minecraft.getInstance().player;
		teleportFrom = active == null || player == null ? null : player.position();
	}

	/** Drops a numbered bookmark into the recording; returns its number, or 0 when nothing records. */
	static int mark() {
		Session session = active;
		return session == null ? 0 : session.mark();
	}

	/** The server set our position: a warp, a lag-back, or a check; where it put us. */
	public static void teleported() {
		Session session = active;
		LocalPlayer player = Minecraft.getInstance().player;
		if (session == null || player == null) {
			return;
		}
		JsonObject event = GameSampler.event("tp");
		event.add("p", GameSampler.vec(player.position(), 1000));
		if (teleportFrom != null) {
			event.add("from", GameSampler.vec(teleportFrom, 1000));
			teleportFrom = null;
		}
		event.addProperty("yaw", GameSampler.round(player.getYRot(), 100));
		event.addProperty("pitch", GameSampler.round(player.getXRot(), 100));
		session.event(event);
	}

	static void frameRendered() {
		Session session = active;
		if (session != null) {
			session.frameRendered();
		}
	}

	/** The game is closing: finish the files before the JVM goes, the stopped sessions' too. */
	static void shutdown() {
		Session session = detach();
		if (session != null) {
			session.shutdown();
		}
		for (Session stopped : finishing) {
			stopped.awaitFinished(EXIT_WAIT);
		}
		finishing.clear();
	}

	/** The session, while there is a world for input to mean something in; menus and loading are skipped. */
	private static Session inWorld() {
		Session session = active;
		Minecraft mc = Minecraft.getInstance();
		return session != null && mc.player != null && mc.level != null ? session : null;
	}

	/** Any screen but an inventory-like one; an anvil is inventory-like but has a name field. */
	private static boolean typing(Screen screen) {
		return screen != null && (!(screen instanceof AbstractContainerScreen<?>) || screen instanceof AnvilScreen);
	}

	private static void text(String kind, Component message) {
		Session session = active;
		if (session == null || message == null) {
			return;
		}
		JsonObject event = GameSampler.event(kind);
		event.addProperty("txt", GameSampler.strip(message.getString()));
		session.event(event);
	}
}
