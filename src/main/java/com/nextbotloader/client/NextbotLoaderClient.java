package com.nextbotloader.client;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.client.audio.NextbotAudioManager;
import com.nextbotloader.client.hud.SourceDeathHud;
import com.nextbotloader.client.media.NextbotMediaManager;
import com.nextbotloader.client.ragdoll.RagdollRenderer;
import com.nextbotloader.client.ragdoll.SourceDeathManager;
import com.nextbotloader.client.render.NextbotEntityRenderer;
import com.nextbotloader.client.ui.NextbotGuiScreen;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.ModEntities;
import com.nextbotloader.network.NextbotNetworking;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

public class NextbotLoaderClient implements ClientModInitializer {
	public static final KeyBinding.Category KEY_CATEGORY =
		KeyBinding.Category.create(Identifier.of(NextbotLoaderMod.MOD_ID, "main"));

	public static KeyBinding OPEN_MENU_KEY;

	@Override
	public void onInitializeClient() {
		NextbotConfigManager.ensureLoaded();

		// Register standard configurable Minecraft keybind (Options -> Controls -> Key Binds -> Nextbot Loader)
		OPEN_MENU_KEY = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.nextbot_loader.open_menu",
			InputUtil.Type.KEYSYM,
			GLFW.GLFW_KEY_N,
			KEY_CATEGORY
		));

		EntityRendererRegistry.register(ModEntities.NEXTBOT, NextbotEntityRenderer::new);

		ClientPlayNetworking.registerGlobalReceiver(NextbotNetworking.SourceDeathPayload.ID, (payload, context) ->
			context.client().execute(() -> SourceDeathManager.onSourceDeathPacket(payload))
		);

		WorldRenderEvents.AFTER_ENTITIES.register(RagdollRenderer::renderAll);

		HudElementRegistry.addLast(
			Identifier.of(NextbotLoaderMod.MOD_ID, "ecg_hud"),
			(drawContext, tickCounter) -> SourceDeathHud.render(drawContext)
		);

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (OPEN_MENU_KEY.wasPressed()) {
				if (client.currentScreen == null && client.player != null) {
					client.setScreen(new NextbotGuiScreen());
				}
			}
			NextbotAudioManager.tick(client);
			SourceDeathManager.tick(client);
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			NextbotAudioManager.stopAllEntitySources();
			SourceDeathManager.clearAll();
		});
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			NextbotAudioManager.shutdown();
			NextbotMediaManager.clearAll();
			NextbotGuiScreen.clearSessionCache();
		});

		NextbotLoaderMod.LOGGER.info("Nextbot Loader Client initialized! Rebindable menu key registered (default: N).");
	}
}
