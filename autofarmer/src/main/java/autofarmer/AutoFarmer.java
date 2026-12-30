package autofarmer;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

public class AutoFarmer implements ClientModInitializer {
	static Config config;
	static final Farmer farmer = new Farmer();
	static final Hunter hunter = new Hunter();
	static final Fisher fisher = new Fisher();
	private static boolean openMenu;
	private static KeyMapping menuKey;

	@Override
	public void onInitializeClient() {
		config = Config.load();
		menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.autofarmer.menu",
				InputConstants.KEY_K, KeyMapping.Category.MISC));

		LevelRenderEvents.BEFORE_GIZMOS.register(context -> WaypointRenderer.draw());

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
				dispatcher.register(ClientCommands.literal("autofarmer")
						.executes(context -> {
							openMenu = true; // opened next tick, after the chat box has closed
							return 1;
						})
						.then(ClientCommands.literal("skip").executes(context -> {
							farmer.skip(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("hunt").executes(context -> {
							hunter.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("fish").executes(context -> {
							fisher.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("stop").executes(context -> {
							stopAll(Minecraft.getInstance());
							return 1;
						}))));

		LevelRenderEvents.BEFORE_GIZMOS.register(context -> Markers.draw(Minecraft.getInstance()));

		ClientReceiveMessageEvents.TITLE.register(ScreenText::seen);
		ClientReceiveMessageEvents.SUBTITLE.register(ScreenText::seen);
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			if (overlay) ScreenText.seen(message);
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (menuKey.consumeClick()) openMenu = true;
			if (openMenu) {
				openMenu = false;
				client.gui.setScreen(new FarmerScreen());
			}
			farmer.tick(client);
			hunter.tick(client);
			fisher.tick(client);
			TestLog.tick(client);
		});
	}

	static void stopAll(Minecraft client) {
		hunter.stop(client, "stopped");
		fisher.stop(client, "stopped");
		farmer.stop(client, "stopped");
	}
}
