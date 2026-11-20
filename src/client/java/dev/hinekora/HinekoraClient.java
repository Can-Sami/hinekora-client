package dev.hinekora;

import com.mojang.blaze3d.platform.InputConstants;
import dev.hinekora.feature.Feature;
import dev.hinekora.feature.Rotations;
import dev.hinekora.feature.combat.AttackCommand;
import dev.hinekora.feature.combat.AutoAttack;
import dev.hinekora.feature.dungeon.AutoTerminal;
import dev.hinekora.feature.combat.AutoClicker;
import dev.hinekora.feature.farming.AutoFarmer;
import dev.hinekora.feature.fishing.AutoFisher;
import dev.hinekora.feature.fishing.BeachBall;
import dev.hinekora.feature.mining.AutoMiner;
import dev.hinekora.feature.mining.ChestAura;
import dev.hinekora.feature.mining.CommissionMacro;
import dev.hinekora.feature.mining.CorpseEsp;
import dev.hinekora.feature.mining.HollowsFinder;
import dev.hinekora.feature.mining.MineCommand;
import dev.hinekora.feature.mining.TunnelsGuide;
import dev.hinekora.feature.qol.InputLock;
import dev.hinekora.feature.qol.InventoryWalk;
import dev.hinekora.feature.skills.AutoExperiments;
import dev.hinekora.feature.skills.AutoHarp;
import dev.hinekora.feature.visual.EntityEsp;
import dev.hinekora.feature.visual.EspCommand;
import dev.hinekora.feature.visual.StatusHud;
import dev.hinekora.feature.visual.WaypointCommand;
import dev.hinekora.feature.visual.Waypoints;
import dev.hinekora.gui.HinekoraScreen;
import dev.hinekora.agent.Agent;
import dev.hinekora.recorder.Recorder;
import dev.hinekora.route.NativePath;
import dev.hinekora.route.Route;
import dev.hinekora.route.RouteCommand;
import dev.hinekora.route.RouteRunner;
import dev.hinekora.safety.Failsafe;
import dev.hinekora.util.MobList;
import dev.hinekora.safety.Watchdog;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class HinekoraClient implements ClientModInitializer {
	public static final String MOD_ID = "hinekora";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	/** Sorted by category so the menu's grouped sidebar can walk them in order. */
	public static final List<Feature> FEATURES = Stream.of(
					new AutoMiner(),
					new ChestAura(),
					new CommissionMacro(),
					new CorpseEsp(),
					new TunnelsGuide(),
					new HollowsFinder(),
					new AutoFarmer(),
					new AutoFisher(),
					new BeachBall(),
					new AutoAttack(),
					new AutoTerminal(),
					new AutoClicker(),
					new EntityEsp(),
					new StatusHud(),
					new Waypoints(),
					new AutoHarp(),
					new AutoExperiments(),
					new InventoryWalk(),
					new InputLock(),
					new Recorder(),
					new Agent(),
					new RouteRunner(),
					new Failsafe())
			.sorted(Comparator.comparing(Feature::category).thenComparing(Feature::name))
			.toList();
	public static final KeyMapping MENU_KEY = new KeyMapping(
			"key.hinekora.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, KeyMapping.Category.MISC);

	/** Hypixel swaps worlds over one connection, so track level identity, not disconnects. */
	private Object lastLevel;

	/**
	 * Force every acting feature off. Idempotent, so overlapping stand-down paths
	 * can't re-enable one. Purely visual features are left alone: a lobby warp
	 * shouldn't switch the user's HUD off, and they act on nothing anyway.
	 */
	private static void disableAll(net.minecraft.client.Minecraft mc, boolean sparingExpected) {
		for (Feature feature : FEATURES) {
			if (feature.enabled() && feature.automates()
					&& !(sparingExpected && feature.expectsWorldChange())) {
				try {
					feature.toggle(mc);
				} catch (Exception e) {
					// one feature's reset must not strand the rest of the list enabled
					LOGGER.error("Feature {} threw while standing down", feature.name(), e);
				}
			}
		}
	}

	@Override
	public void onInitializeClient() {
		MobList.load(); // before the features, so a picker opened on the first tick has it
		HinekoraConfig.load(FEATURES);
		FEATURES.forEach(f -> KeyMappingHelper.registerKeyMapping(f.keybind()));
		KeyMappingHelper.registerKeyMapping(MENU_KEY);
		StatusHud.register(); // the HUD layer must be registered once, at init
		Recorder.register(); // same for the REC dot, plus finishing the files on exit
		Agent.register(); // and for the agent's per-frame camera turn
		NativePath.init();
		Route.load();
		RouteCommand.register();
		MineCommand.register();
		AttackCommand.register();
		EspCommand.register();
		WaypointCommand.register();
		Rotations.driveOnFrames(); // one per-frame callback steps every feature's rotation

		// an armed feature must not carry over into the next world or server
		// this event fires on the netty thread; feature state is client-thread-owned
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> disableAll(client, false)));
		// a teleport the user asked for themselves is not a staff check
		ClientSendMessageEvents.COMMAND.register(command -> Watchdog.grace(Watchdog.COMMAND_GRACE_MS));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (mc.level != lastLevel) {
				// lobby warp, island swap, limbo — same connection, new world: stand down
				Watchdog.onWorldChange();
				if (lastLevel != null) {
					disableAll(mc, true);
				}
				lastLevel = mc.level;
			}
			NativePath.tick(mc);
			if (mc.player != null && mc.level != null) {
				Watchdog.tick(mc);
			}

			while (MENU_KEY.consumeClick()) {
				if (mc.gui.screen() == null && mc.player != null) {
					mc.gui.setScreen(new HinekoraScreen(FEATURES));
				}
			}
			for (Feature feature : FEATURES) {
				while (feature.keybind().consumeClick()) {
					feature.toggle(mc);
				}
				if (feature.enabled() && mc.player != null && mc.level != null && mc.gameMode != null) {
					try {
						feature.tick(mc);
					} catch (Exception e) {
						// one broken feature should glitch, not crash the client
						LOGGER.error("Feature {} threw during tick; disabling it", feature.name(), e);
						feature.toggle(mc);
					}
				}
			}
		});
	}
}
