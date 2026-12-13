package com.nextbotloader.network;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.ModEntities;
import com.nextbotloader.entity.NextbotEntity;
import com.nextbotloader.model.NextbotProfile;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.UUID;

/**
 * C2S and S2C networking payloads for spawning/clearing Nextbots, syncing settings,
 * and triggering Source-engine ragdolls + HL2 flatline death events.
 */
public final class NextbotNetworking {
	private NextbotNetworking() {}

	public record SpawnNextbotPayload(
		String id,
		String displayName,
		String mediaPath,
		String soundPath,
		float speed,
		float jumpStrength,
		float width,
		float height,
		float soundVolume,
		float soundRange,
		boolean instantKill,
		float killRadius,
		float spawnDistance,
		int spawnCount,
		float lateralOffset,
		float forwardOffset,
		boolean silentFeedback
	) implements CustomPayload {
		public static final CustomPayload.Id<SpawnNextbotPayload> ID =
			new CustomPayload.Id<>(Identifier.of(NextbotLoaderMod.MOD_ID, "spawn_nextbot"));

		public static final PacketCodec<RegistryByteBuf, SpawnNextbotPayload> CODEC = PacketCodec.of(
			(value, buf) -> {
				buf.writeString(value.id, 128);
				buf.writeString(value.displayName, 128);
				buf.writeString(value.mediaPath, 512);
				buf.writeString(value.soundPath, 512);
				buf.writeFloat(value.speed);
				buf.writeFloat(value.jumpStrength);
				buf.writeFloat(value.width);
				buf.writeFloat(value.height);
				buf.writeFloat(value.soundVolume);
				buf.writeFloat(value.soundRange);
				buf.writeBoolean(value.instantKill);
				buf.writeFloat(value.killRadius);
				buf.writeFloat(value.spawnDistance);
				buf.writeVarInt(value.spawnCount);
				buf.writeFloat(value.lateralOffset);
				buf.writeFloat(value.forwardOffset);
				buf.writeBoolean(value.silentFeedback);
			},
			buf -> new SpawnNextbotPayload(
				buf.readString(128),
				buf.readString(128),
				buf.readString(512),
				buf.readString(512),
				buf.readFloat(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readBoolean(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readVarInt(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readBoolean()
			)
		);

		@Override
		public Id<? extends CustomPayload> getId() {
			return ID;
		}

		public static SpawnNextbotPayload fromProfile(NextbotProfile p, float distance, int count) {
			return fromProfile(p, distance, count, 0f, 0f, false);
		}

		public static SpawnNextbotPayload fromProfile(
			NextbotProfile p,
			float distance,
			int count,
			float lateralOffset,
			float forwardOffset,
			boolean silentFeedback
		) {
			return new SpawnNextbotPayload(
				p.id != null ? p.id : "custom",
				p.displayName != null ? p.displayName : "Nextbot",
				p.mediaPath != null ? p.mediaPath : "",
				p.soundPath != null ? p.soundPath : "",
				p.speed,
				p.jumpStrength,
				p.width,
				p.height,
				p.soundVolume,
				p.soundRange,
				p.instantKill,
				p.killRadius,
				distance,
				Math.max(1, Math.min(50, count)),
				lateralOffset,
				forwardOffset,
				silentFeedback
			);
		}
	}

	public record ClearNextbotsPayload(boolean clearAll) implements CustomPayload {
		public static final CustomPayload.Id<ClearNextbotsPayload> ID =
			new CustomPayload.Id<>(Identifier.of(NextbotLoaderMod.MOD_ID, "clear_nextbots"));

		public static final PacketCodec<RegistryByteBuf, ClearNextbotsPayload> CODEC = PacketCodec.of(
			(value, buf) -> buf.writeBoolean(value.clearAll),
			buf -> new ClearNextbotsPayload(buf.readBoolean())
		);

		@Override
		public Id<? extends CustomPayload> getId() {
			return ID;
		}
	}

	public record SyncServerSettingsPayload(
		boolean sourceBhopPhysics,
		boolean killCreativePlayers,
		boolean ragdollOnAnyDeath,
		float ragdollForceMultiplier
	) implements CustomPayload {
		public static final CustomPayload.Id<SyncServerSettingsPayload> ID =
			new CustomPayload.Id<>(Identifier.of(NextbotLoaderMod.MOD_ID, "sync_settings"));

		public static final PacketCodec<RegistryByteBuf, SyncServerSettingsPayload> CODEC = PacketCodec.of(
			(value, buf) -> {
				buf.writeBoolean(value.sourceBhopPhysics);
				buf.writeBoolean(value.killCreativePlayers);
				buf.writeBoolean(value.ragdollOnAnyDeath);
				buf.writeFloat(value.ragdollForceMultiplier);
			},
			buf -> new SyncServerSettingsPayload(
				buf.readBoolean(),
				buf.readBoolean(),
				buf.readBoolean(),
				buf.readFloat()
			)
		);

		@Override
		public Id<? extends CustomPayload> getId() {
			return ID;
		}
	}

	public record SourceDeathPayload(
		UUID victimUuid,
		double x,
		double y,
		double z,
		double vx,
		double vy,
		double vz,
		float yaw,
		float pitch,
		String killerName,
		String killerProfileId,
		boolean isNextbotKill
	) implements CustomPayload {
		public static final CustomPayload.Id<SourceDeathPayload> ID =
			new CustomPayload.Id<>(Identifier.of(NextbotLoaderMod.MOD_ID, "source_death"));

		public static final PacketCodec<RegistryByteBuf, SourceDeathPayload> CODEC = PacketCodec.of(
			(value, buf) -> {
				buf.writeUuid(value.victimUuid);
				buf.writeDouble(value.x);
				buf.writeDouble(value.y);
				buf.writeDouble(value.z);
				buf.writeDouble(value.vx);
				buf.writeDouble(value.vy);
				buf.writeDouble(value.vz);
				buf.writeFloat(value.yaw);
				buf.writeFloat(value.pitch);
				buf.writeString(value.killerName, 128);
				buf.writeString(value.killerProfileId, 128);
				buf.writeBoolean(value.isNextbotKill);
			},
			buf -> new SourceDeathPayload(
				buf.readUuid(),
				buf.readDouble(),
				buf.readDouble(),
				buf.readDouble(),
				buf.readDouble(),
				buf.readDouble(),
				buf.readDouble(),
				buf.readFloat(),
				buf.readFloat(),
				buf.readString(128),
				buf.readString(128),
				buf.readBoolean()
			)
		);

		@Override
		public Id<? extends CustomPayload> getId() {
			return ID;
		}
	}

	public static void registerPayloads() {
		PayloadTypeRegistry.playC2S().register(SpawnNextbotPayload.ID, SpawnNextbotPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(ClearNextbotsPayload.ID, ClearNextbotsPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(SyncServerSettingsPayload.ID, SyncServerSettingsPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(SourceDeathPayload.ID, SourceDeathPayload.CODEC);
	}

	public static void registerServerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(SpawnNextbotPayload.ID, (payload, context) -> {
			ServerPlayerEntity player = context.player();
			context.server().execute(() -> spawnNextbotForPlayer(player, payload));
		});

		ServerPlayNetworking.registerGlobalReceiver(ClearNextbotsPayload.ID, (payload, context) -> {
			ServerPlayerEntity player = context.player();
			context.server().execute(() -> {
				ServerWorld world = player.getEntityWorld();
				List<NextbotEntity> bots = world.getEntitiesByClass(
					NextbotEntity.class,
					player.getBoundingBox().expand(512.0),
					e -> true
				);
				int count = bots.size();
				for (NextbotEntity bot : bots) {
					bot.discard();
				}
				player.sendMessage(Text.translatable("chat.nextbot_loader.cleared", count), true);
			});
		});

		ServerPlayNetworking.registerGlobalReceiver(SyncServerSettingsPayload.ID, (payload, context) -> {
			context.server().execute(() -> {
				ModSettings s = NextbotConfigManager.getSettings();
				s.sourceBhopPhysics = payload.sourceBhopPhysics();
				s.killCreativePlayers = payload.killCreativePlayers();
				s.ragdollOnAnyDeath = payload.ragdollOnAnyDeath();
				s.ragdollForceMultiplier = Math.max(0.25f, Math.min(4.0f, payload.ragdollForceMultiplier()));
			});
		});
	}

	public static NextbotEntity spawnNextbotForPlayer(ServerPlayerEntity player, SpawnNextbotPayload payload) {
		ServerWorld world = player.getEntityWorld();
		Vec3d look = player.getRotationVector();
		Vec3d horiz = new Vec3d(look.x, 0.0, look.z);
		if (horiz.lengthSquared() < 1e-4) {
			horiz = new Vec3d(0.0, 0.0, 1.0);
		} else {
			horiz = horiz.normalize();
		}
		Vec3d right = new Vec3d(-horiz.z, 0.0, horiz.x);

		float dist = Math.max(3.0f, Math.min(40.0f, payload.spawnDistance()));
		float baseLat = Math.max(-24.0f, Math.min(24.0f, payload.lateralOffset()));
		float baseFwd = Math.max(-12.0f, Math.min(24.0f, payload.forwardOffset()));
		int count = Math.max(1, Math.min(50, payload.spawnCount()));

		Vec3d anchor = player.getEntityPos()
			.add(horiz.multiply(dist + baseFwd))
			.add(right.multiply(baseLat));

		NextbotEntity lastBot = null;
		int perRow = Math.min(count, 5);
		for (int i = 0; i < count; i++) {
			Vec3d pos = anchor;
			if (count > 1) {
				int row = i / perRow;
				int col = i % perRow;
				int botsInThisRow = Math.min(perRow, count - row * perRow);
				double lat = (col - (botsInThisRow - 1) * 0.5) * 1.85 + ((row & 1) == 1 ? 0.55 : 0.0);
				double fwd = row * 1.9;
				pos = anchor.add(right.multiply(lat)).add(horiz.multiply(fwd));
			}

			double spawnY = findSafeSpawnY(world, pos);
			NextbotEntity bot = new NextbotEntity(ModEntities.NEXTBOT, world);
			bot.refreshPositionAndAngles(pos.x, spawnY, pos.z, player.getYaw() + 180f, 0f);
			bot.applyProfileData(
				payload.id(),
				payload.displayName(),
				payload.mediaPath(),
				payload.soundPath(),
				payload.speed(),
				payload.jumpStrength(),
				payload.width(),
				payload.height(),
				payload.soundVolume(),
				payload.soundRange(),
				payload.instantKill(),
				payload.killRadius()
			);
			world.spawnEntity(bot);
			lastBot = bot;
		}

		if (!payload.silentFeedback()) {
			if (count == 1) {
				player.sendMessage(Text.translatable("chat.nextbot_loader.spawned_one", payload.displayName()), true);
			} else {
				player.sendMessage(Text.translatable("chat.nextbot_loader.spawned_many", count, payload.displayName()), true);
			}
		}
		return lastBot;
	}

	private static double findSafeSpawnY(ServerWorld world, Vec3d basePos) {
		BlockPos bp = BlockPos.ofFloored(basePos.x, basePos.y, basePos.z);
		for (int dy = 4; dy >= -8; dy--) {
			BlockPos check = bp.add(0, dy, 0);
			if (!world.getBlockState(check.down()).getCollisionShape(world, check.down()).isEmpty()
				&& world.getBlockState(check).getCollisionShape(world, check).isEmpty()
				&& world.getBlockState(check.up()).getCollisionShape(world, check.up()).isEmpty()) {
				return check.getY();
			}
		}
		return basePos.y;
	}

	public static void broadcastSourceDeath(
		ServerWorld world,
		ServerPlayerEntity victim,
		Vec3d launchVel,
		String killerName,
		String killerProfileId,
		boolean isNextbotKill
	) {
		SourceDeathPayload packet = new SourceDeathPayload(
			victim.getUuid(),
			victim.getX(),
			victim.getY(),
			victim.getZ(),
			launchVel.x,
			launchVel.y,
			launchVel.z,
			victim.getYaw(),
			victim.getPitch(),
			killerName,
			killerProfileId,
			isNextbotKill
		);

		for (ServerPlayerEntity p : world.getPlayers()) {
			if (p.squaredDistanceTo(victim) < 160.0 * 160.0 || p == victim) {
				ServerPlayNetworking.send(p, packet);
			}
		}
	}
}
