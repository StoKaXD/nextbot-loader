package com.nextbotloader.client.ragdoll;

import com.nextbotloader.client.audio.NextbotAudioManager;
import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.NextbotEntity;
import com.nextbotloader.network.NextbotNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerSkinType;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Manages active Source-engine player ragdolls, HL2/GMod death camera & crimson fade,
 * proximity cardiogram ECG beeps, and flatline death audio!
 */
public final class SourceDeathManager {
	private static final Identifier FALLBACK_SKIN = Identifier.ofVanilla("textures/entity/player/wide/steve.png");
	private static final int MAX_RAGDOLLS = 12;

	private static final List<PlayerRagdoll> RAGDOLLS = new ArrayList<>();

	// Local player death sequence state
	private static PlayerRagdoll localDeathRagdoll = null;
	private static long localDeathStartMs = 0L;
	private static String localKillerName = "";
	private static boolean localDeathActive = false;

	// Cardiogram ECG proximity telemetry
	private static float nearestNextbotDistance = 999f;
	private static float ecgBpm = 72f;
	private static long lastEcgBeepMs = 0L;
	private static long lastEcgPulseMs = 0L;
	private static boolean ecgFlatlined = false;
	private static long ecgFlatlineStartMs = 0L;

	// Subtle impact screen shake & close-proximity horror panic (0..1)
	private static float screenShake = 0f;
	private static float proximityPanic = 0f;
	private static boolean nearestBotBehindPlayer = false;

	private SourceDeathManager() {}

	public static List<PlayerRagdoll> getRagdolls() {
		return RAGDOLLS;
	}

	public static boolean isLocalDeathActive() {
		return localDeathActive;
	}

	public static PlayerRagdoll getLocalDeathRagdoll() {
		return localDeathRagdoll;
	}

	public static float getLocalDeathElapsedSeconds() {
		if (!localDeathActive) return 0f;
		return (System.currentTimeMillis() - localDeathStartMs) / 1000.0f;
	}

	public static String getLocalKillerName() {
		return localKillerName;
	}

	public static float getNearestNextbotDistance() {
		return nearestNextbotDistance;
	}

	public static float getEcgBpm() {
		return ecgBpm;
	}

	public static boolean isEcgFlatlined() {
		return ecgFlatlined;
	}

	public static long getLastEcgPulseMs() {
		return lastEcgPulseMs;
	}

	public static float getScreenShake() {
		return screenShake;
	}

	public static float getProximityPanic() {
		return proximityPanic;
	}

	public static boolean isNearestBotBehindPlayer() {
		return nearestBotBehindPlayer;
	}

	public static boolean hasActiveRagdollFor(UUID uuid) {
		if (uuid == null) return false;
		for (PlayerRagdoll r : RAGDOLLS) {
			if (r.playerUuid.equals(uuid) && r.ageSeconds < 12.0f) {
				return true;
			}
		}
		return false;
	}

	public static void onSourceDeathPacket(NextbotNetworking.SourceDeathPayload payload) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null) return;
		ClientWorld world = client.world;
		ModSettings settings = NextbotConfigManager.getSettings();

		// Resolve killed player's actual skin texture & slim/wide model
		Identifier skinTex = FALLBACK_SKIN;
		boolean slim = false;
		if (world != null) {
			for (AbstractClientPlayerEntity p : world.getPlayers()) {
				if (p.getUuid().equals(payload.victimUuid())) {
					skinTex = p.getSkin().body().texturePath();
					slim = p.getSkin().model() == PlayerSkinType.SLIM;
					break;
				}
			}
		}

		PlayerRagdoll ragdoll = null;
		if (settings.ragdollEnabled) {
			// Replace any older ragdoll for the same player if fresh
			RAGDOLLS.removeIf(r -> r.playerUuid.equals(payload.victimUuid()) && r.ageSeconds < 1.5f);
			ragdoll = new PlayerRagdoll(
				payload.victimUuid(),
				skinTex,
				slim,
				new Vec3d(payload.x(), payload.y(), payload.z()),
				new Vec3d(payload.vx(), payload.vy(), payload.vz()),
				payload.yaw(),
				payload.killerName()
			);
			RAGDOLLS.add(ragdoll);
			while (RAGDOLLS.size() > MAX_RAGDOLLS) {
				RAGDOLLS.remove(0);
			}
		}

		// Local player died -> trigger HL2/Source death camera, crimson tint, impact, and HEV flatline!
		boolean isLocal = client.player != null && client.player.getUuid().equals(payload.victimUuid());
		if (isLocal) {
			localDeathRagdoll = ragdoll;
			localDeathStartMs = System.currentTimeMillis();
			localKillerName = payload.killerName();
			localDeathActive = true;
			ecgFlatlined = true;
			ecgFlatlineStartMs = System.currentTimeMillis();
			screenShake = 1.0f;

			// Impact crunch + iconic HL2 HEV_DEAD0 cardiogram beep-beep-beep -> flatline sound!
			NextbotAudioManager.play2D("builtin:source_impact", 1.0f, 1.0f);
			if (settings.flatlineSoundEnabled) {
				NextbotAudioManager.play2D("builtin:source_flatline", 1.05f, 1.0f);
			}
		} else {
			// Other player got nextbot-slapped nearby -> play 3D impact
			NextbotAudioManager.play3D("builtin:source_impact", payload.x(), payload.y() + 1.0, payload.z(), 0.9f, 1.0f);
		}
	}

	/**
	 * Test button helper in Settings tab: triggers impact + HL2 flatline sound + spawns a visual test ragdoll!
	 */
	public static void triggerPreviewTest(MinecraftClient client) {
		if (client == null || client.player == null) return;
		ModSettings settings = NextbotConfigManager.getSettings();
		if (settings.ragdollEnabled) {
			Vec3d look = client.player.getRotationVector();
			Vec3d spawnPos = client.player.getEntityPos().add(look.x * 2.5, 0.2, look.z * 2.5);
			Vec3d launch = new Vec3d(look.x * 1.4, 0.72, look.z * 1.4);
			Identifier skin = client.player.getSkin().body().texturePath();
			boolean slim = client.player.getSkin().model() == PlayerSkinType.SLIM;
			PlayerRagdoll r = new PlayerRagdoll(
				UUID.randomUUID(),
				skin,
				slim,
				spawnPos,
				launch,
				client.player.getYaw(),
				"Preview"
			);
			RAGDOLLS.add(r);
			while (RAGDOLLS.size() > MAX_RAGDOLLS) RAGDOLLS.remove(0);
		}
		NextbotAudioManager.play2D("builtin:source_impact", 0.9f, 1.0f);
		NextbotAudioManager.play2D("builtin:source_flatline", 1.0f, 1.0f);
		ecgFlatlined = true;
		ecgFlatlineStartMs = System.currentTimeMillis();
	}

	public static void tick(MinecraftClient client) {
		ClientWorld world = client.world;
		if (world == null || client.player == null) {
			clearAll();
			return;
		}

		// Reset local death state as soon as player respawns alive
		if (localDeathActive && client.player.isAlive() && client.player.getHealth() > 0f) {
			localDeathActive = false;
			localDeathRagdoll = null;
			ecgFlatlined = false;
		}
		// Reset preview flatline after 5 seconds when alive
		if (ecgFlatlined && !localDeathActive && (System.currentTimeMillis() - ecgFlatlineStartMs) > 5200L) {
			ecgFlatlined = false;
		}

		if (screenShake > 0f) {
			screenShake = Math.max(0f, screenShake - 0.08f);
		}

		// Remove expired ragdolls
		Iterator<PlayerRagdoll> it = RAGDOLLS.iterator();
		while (it.hasNext()) {
			if (it.next().isExpired()) it.remove();
		}

		// Proximity Cardiogram ECG telemetry, accelerating beeps, & behind-the-back panic intensity
		float minDist = 999f;
		NextbotEntity nearestBot = null;
		for (Entity e : world.getEntities()) {
			if (e instanceof NextbotEntity bot && bot.isAlive()) {
				float d = (float) Math.sqrt(bot.squaredDistanceTo(client.player));
				if (d < minDist) {
					minDist = d;
					nearestBot = bot;
				}
			}
		}
		nearestNextbotDistance = minDist;

		ModSettings settings = NextbotConfigManager.getSettings();
		float targetPanic = 0f;
		boolean behind = false;
		if (!client.isPaused() && !localDeathActive && client.player.isAlive() && nearestBot != null && settings.proximityFearEffect) {
			// Check whether the nearest Nextbot is behind the player's back
			Vec3d look = client.player.getRotationVector();
			double lx = look.x, lz = look.z;
			double lLen = Math.hypot(lx, lz);
			double bx = nearestBot.getX() - client.player.getX();
			double bz = nearestBot.getZ() - client.player.getZ();
			double bLen = Math.hypot(bx, bz);
			if (lLen > 1e-4 && bLen > 1e-4) {
				double dot = (lx * bx + lz * bz) / (lLen * bLen);
				behind = dot < 0.15; // behind or flanking peripheral vision
			}
			// Ramp smoothly from ~9.5-11.5 blocks (clearly visible by 8 blocks, peaking intensely up close / behind back!)
			float maxFearDist = behind ? 11.5f : 9.5f;
			if (minDist < maxFearDist) {
				float linear = Math.max(0f, Math.min(1f, 1.0f - (minDist - 1.6f) / (maxFearDist - 1.6f)));
				targetPanic = Math.min(1.0f, linear * (behind ? 1.25f : 1.0f));
			}
		}
		nearestBotBehindPlayer = behind;
		// Smooth attack / decay
		float rate = targetPanic > proximityPanic ? 0.30f : 0.16f;
		proximityPanic += (targetPanic - proximityPanic) * rate;
		if (proximityPanic < 0.004f) proximityPanic = 0f;

		if (!client.isPaused() && !localDeathActive && !ecgFlatlined && client.player.isAlive()) {
			if (minDist < 26.0f) {
				// Ramp BPM from 78 at 26 blocks up to 215 right before contact!
				float danger = Math.max(0f, Math.min(1f, 1.0f - (minDist - 2.0f) / 24.0f));
				ecgBpm = 78f + danger * 138f;
				long intervalMs = (long) (60000.0 / ecgBpm);
				long now = System.currentTimeMillis();
				if (now - lastEcgBeepMs >= intervalMs) {
					lastEcgBeepMs = now;
					lastEcgPulseMs = now;
					if (settings.cardiogramBeepsEnabled) {
						float vol = 0.22f + danger * 0.52f;
						float pitch = 0.96f + danger * 0.20f;
						NextbotAudioManager.play2D("builtin:source_heartbeat_beep", vol, pitch);
					}
				}
			} else {
				ecgBpm = 72f;
			}
		}
	}

	public static void stepPhysicsFrame(ClientWorld world) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null || client.isPaused() || world == null) return;
		for (PlayerRagdoll r : RAGDOLLS) {
			r.stepFrame(world);
		}
	}

	public static void clearAll() {
		RAGDOLLS.clear();
		localDeathRagdoll = null;
		localDeathActive = false;
		ecgFlatlined = false;
		nearestNextbotDistance = 999f;
		proximityPanic = 0f;
		nearestBotBehindPlayer = false;
	}
}
