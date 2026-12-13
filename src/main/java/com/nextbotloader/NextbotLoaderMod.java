package com.nextbotloader;

import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.ModEntities;
import com.nextbotloader.entity.NextbotEntity;
import com.nextbotloader.network.NextbotNetworking;
import com.nextbotloader.sound.ModSounds;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class NextbotLoaderMod implements ModInitializer {
	public static final String MOD_ID = "nextbot_loader";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		NextbotConfigManager.ensureLoaded();
		ModSounds.init();
		ModEntities.init();
		NextbotNetworking.registerPayloads();
		NextbotNetworking.registerServerReceivers();

		ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
			if (entity instanceof ServerPlayerEntity player) {
				boolean killedByNextbot = damageSource.getAttacker() instanceof NextbotEntity;
				if (!killedByNextbot && NextbotConfigManager.getSettings().ragdollOnAnyDeath) {
					ServerWorld world = player.getEntityWorld();
					Vec3d vel = player.getVelocity();
					if (vel.lengthSquared() < 0.04) {
						Vec3d back = player.getRotationVector().multiply(-0.6);
						vel = new Vec3d(back.x, 0.35, back.z);
					}
					String killer = damageSource.getAttacker() != null
						? damageSource.getAttacker().getName().getString()
						: damageSource.getName();
					NextbotNetworking.broadcastSourceDeath(world, player, vel, killer, "", false);
				}
			}
		});

		// Keep ONLY /nextbot clear
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			dispatcher.register(CommandManager.literal("nextbot")
				.then(CommandManager.literal("clear")
					.executes(ctx -> {
						ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
						ServerWorld world = player.getEntityWorld();
						List<NextbotEntity> bots = world.getEntitiesByClass(
							NextbotEntity.class,
							player.getBoundingBox().expand(512.0),
							e -> true
						);
						for (NextbotEntity bot : bots) bot.discard();
						ctx.getSource().sendFeedback(() -> Text.translatable("chat.nextbot_loader.cleared", bots.size()), false);
						return bots.size();
					})
				)
			);
		});

		LOGGER.info("Nextbot Loader initialized for Minecraft 1.21.11 (Fabric)!");
	}
}
