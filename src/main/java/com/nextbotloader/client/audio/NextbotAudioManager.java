package com.nextbotloader.client.audio;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.client.media.FfmpegHelper;
import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.NextbotEntity;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.client.sound.OggAudioStream;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Clean, distortion-free OpenAL 3D Spatial + 2D Audio Engine for Nextbot Loader.
 * Supports built-in audio, custom .mp3 (JLayer), .ogg (OggAudioStream), .wav/.aiff/.au,
 * and .mp4/.m4a/.flac/.opus (via optional ffmpeg).
 *
 * Keeps AL_VELOCITY at (0,0,0) so bunny-hopping never triggers OpenAL Doppler pitch distortion,
 * and clamps gain cleanly to <= 1.0 to avoid digital clipping.
 */
public final class NextbotAudioManager {
	private static final ExecutorService DECODER_POOL = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "nextbotloader-audio-decoder");
		t.setDaemon(true);
		return t;
	});

	private static final Map<String, DecodedPcm> PCM_CACHE = new ConcurrentHashMap<>();
	private static final Set<String> LOADING_KEYS = ConcurrentHashMap.newKeySet();
	private static final Map<String, String> LOAD_ERRORS = new ConcurrentHashMap<>();
	private static final Map<String, Integer> AL_BUFFERS = new HashMap<>();

	private static final Map<Integer, EntityAudioState> ENTITY_SOURCES = new HashMap<>();
	private static final List<Integer> ONESHOT_SOURCES = new ArrayList<>();
	private static int previewSource = 0;

	private static final class DecodedPcm {
		final byte[] monoPcm16;
		final int sampleRate;

		DecodedPcm(byte[] monoPcm16, int sampleRate) {
			this.monoPcm16 = monoPcm16;
			this.sampleRate = sampleRate;
		}
	}

	private static final class EntityAudioState {
		final int sourceId;
		final String soundKey;
		boolean paused;

		EntityAudioState(int sourceId, String soundKey) {
			this.sourceId = sourceId;
			this.soundKey = soundKey;
		}
	}

	private NextbotAudioManager() {}

	public static boolean isOpenAlReady() {
		try {
			return ALC10.alcGetCurrentContext() != 0L;
		} catch (Throwable t) {
			return false;
		}
	}

	public static String getLastError(String soundKey) {
		return LOAD_ERRORS.get(soundKey);
	}

	public static void invalidate(String soundKey) {
		if (soundKey == null) return;
		PCM_CACHE.remove(soundKey);
		LOAD_ERRORS.remove(soundKey);
		Integer buf = AL_BUFFERS.remove(soundKey);
		if (buf != null && buf != 0 && isOpenAlReady()) {
			stopSourcesUsingKey(soundKey);
			AL10.alDeleteBuffers(buf);
		}
	}

	private static void stopSourcesUsingKey(String soundKey) {
		Iterator<Map.Entry<Integer, EntityAudioState>> it = ENTITY_SOURCES.entrySet().iterator();
		while (it.hasNext()) {
			EntityAudioState st = it.next().getValue();
			if (st.soundKey.equals(soundKey)) {
				deleteSource(st.sourceId);
				it.remove();
			}
		}
	}

	public static void tick(MinecraftClient client) {
		if (!isOpenAlReady()) return;

		Iterator<Integer> oneIt = ONESHOT_SOURCES.iterator();
		while (oneIt.hasNext()) {
			int src = oneIt.next();
			int state = AL10.alGetSourcei(src, AL10.AL_SOURCE_STATE);
			if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) {
				deleteSource(src);
				oneIt.remove();
			}
		}

		ClientWorld world = client.world;
		if (world == null || client.player == null) {
			stopAllEntitySources();
			return;
		}

		boolean paused = client.isPaused();
		float masterVol = getEffectiveMasterVolume(client);

		Set<Integer> seenEntityIds = new HashSet<>();
		for (Entity entity : world.getEntities()) {
			if (!(entity instanceof NextbotEntity bot) || !bot.isAlive()) continue;
			seenEntityIds.add(bot.getId());

			String soundKey = resolveEffectiveSoundKey(bot);
			if (soundKey == null || soundKey.isBlank()) continue;

			EntityAudioState existing = ENTITY_SOURCES.get(bot.getId());
			if (existing != null && !existing.soundKey.equals(soundKey)) {
				deleteSource(existing.sourceId);
				ENTITY_SOURCES.remove(bot.getId());
				existing = null;
			}

			if (existing == null) {
				int bufId = getOrLoadBuffer(soundKey);
				if (bufId == 0) continue;

				int src = AL10.alGenSources();
				if (src == 0) continue;

				AL10.alSourcei(src, AL10.AL_BUFFER, bufId);
				AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_TRUE);
				AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
				AL10.alSourcef(src, AL10.AL_PITCH, 1.0f);
				AL10.alSource3f(src, AL10.AL_VELOCITY, 0f, 0f, 0f);
				AL10.alSourcef(src, AL10.AL_REFERENCE_DISTANCE, 5.5f);
				AL10.alSourcef(src, AL10.AL_MAX_DISTANCE, Math.max(12.0f, bot.getSoundRangeStat()));
				AL10.alSourcef(src, AL10.AL_ROLLOFF_FACTOR, 1.0f);

				Vec3d pos = bot.getEntityPos();
				AL10.alSource3f(src, AL10.AL_POSITION, (float) pos.x, (float) (pos.y + 1.2), (float) pos.z);
				AL10.alSourcef(src, AL10.AL_GAIN, computeBotGain(bot, client, masterVol));
				if (!paused) {
					AL10.alSourcePlay(src);
				}
				existing = new EntityAudioState(src, soundKey);
				existing.paused = paused;
				ENTITY_SOURCES.put(bot.getId(), existing);
			} else {
				Vec3d pos = bot.getEntityPos();
				AL10.alSource3f(existing.sourceId, AL10.AL_POSITION, (float) pos.x, (float) (pos.y + 1.2), (float) pos.z);
				// Explicitly zero velocity to prevent OpenAL Doppler pitch distortion when jumping/bouncing!
				AL10.alSource3f(existing.sourceId, AL10.AL_VELOCITY, 0f, 0f, 0f);
				AL10.alSourcef(existing.sourceId, AL10.AL_PITCH, 1.0f);
				AL10.alSourcef(existing.sourceId, AL10.AL_MAX_DISTANCE, Math.max(12.0f, bot.getSoundRangeStat()));
				AL10.alSourcef(existing.sourceId, AL10.AL_GAIN, computeBotGain(bot, client, masterVol));

				if (paused && !existing.paused) {
					AL10.alSourcePause(existing.sourceId);
					existing.paused = true;
				} else if (!paused && existing.paused) {
					AL10.alSourcePlay(existing.sourceId);
					existing.paused = false;
				} else if (!paused && AL10.alGetSourcei(existing.sourceId, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
					AL10.alSourcePlay(existing.sourceId);
				}
			}
		}

		Iterator<Map.Entry<Integer, EntityAudioState>> it = ENTITY_SOURCES.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<Integer, EntityAudioState> e = it.next();
			if (!seenEntityIds.contains(e.getKey())) {
				deleteSource(e.getValue().sourceId);
				it.remove();
			}
		}
	}

	public static void play2D(String soundKey, float volume, float pitch) {
		if (!isOpenAlReady() || soundKey == null || soundKey.isBlank()) return;
		MinecraftClient client = MinecraftClient.getInstance();
		float master = client != null ? getEffectiveMasterVolume(client) : 1.0f;
		float finalGain = Math.max(0.0f, Math.min(1.0f, volume * master));
		if (finalGain <= 0.001f) return;

		int bufId = getOrLoadBufferSyncIfBuiltin(soundKey);
		if (bufId == 0) return;

		int src = AL10.alGenSources();
		if (src == 0) return;
		AL10.alSourcei(src, AL10.AL_BUFFER, bufId);
		AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_FALSE);
		AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
		AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
		AL10.alSource3f(src, AL10.AL_VELOCITY, 0f, 0f, 0f);
		AL10.alSourcef(src, AL10.AL_GAIN, finalGain);
		AL10.alSourcef(src, AL10.AL_PITCH, Math.max(0.5f, Math.min(2.0f, pitch)));
		AL10.alSourcePlay(src);
		ONESHOT_SOURCES.add(src);
	}

	public static void play3D(String soundKey, double x, double y, double z, float volume, float pitch) {
		if (!isOpenAlReady() || soundKey == null || soundKey.isBlank()) return;
		MinecraftClient client = MinecraftClient.getInstance();
		float master = client != null ? getEffectiveMasterVolume(client) : 1.0f;
		float finalGain = Math.max(0.0f, Math.min(1.0f, volume * master));
		if (finalGain <= 0.001f) return;

		int bufId = getOrLoadBufferSyncIfBuiltin(soundKey);
		if (bufId == 0) return;

		int src = AL10.alGenSources();
		if (src == 0) return;
		AL10.alSourcei(src, AL10.AL_BUFFER, bufId);
		AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_FALSE);
		AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
		AL10.alSource3f(src, AL10.AL_POSITION, (float) x, (float) y, (float) z);
		AL10.alSource3f(src, AL10.AL_VELOCITY, 0f, 0f, 0f);
		AL10.alSourcef(src, AL10.AL_REFERENCE_DISTANCE, 3.0f);
		AL10.alSourcef(src, AL10.AL_MAX_DISTANCE, 24.0f);
		AL10.alSourcef(src, AL10.AL_GAIN, finalGain);
		AL10.alSourcef(src, AL10.AL_PITCH, Math.max(0.5f, Math.min(2.0f, pitch)));
		AL10.alSourcePlay(src);
		ONESHOT_SOURCES.add(src);
	}

	public static void playPreview(String soundKey) {
		stopPreview();
		if (!isOpenAlReady() || soundKey == null || soundKey.isBlank()) return;
		DECODER_POOL.submit(() -> {
			DecodedPcm pcm = decodeAudioKey(soundKey);
			if (pcm == null) return;
			PCM_CACHE.put(soundKey, pcm);
			MinecraftClient client = MinecraftClient.getInstance();
			if (client != null) {
				client.execute(() -> {
					if (!isOpenAlReady()) return;
					stopPreview();
					int buf = uploadPcmToAl(soundKey, pcm);
					if (buf == 0) return;
					int src = AL10.alGenSources();
					if (src == 0) return;
					AL10.alSourcei(src, AL10.AL_BUFFER, buf);
					AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_FALSE);
					AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
					AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
					AL10.alSource3f(src, AL10.AL_VELOCITY, 0f, 0f, 0f);
					AL10.alSourcef(src, AL10.AL_GAIN, Math.min(0.95f, getEffectiveMasterVolume(client)));
					AL10.alSourcePlay(src);
					previewSource = src;
				});
			}
		});
	}

	public static void stopPreview() {
		if (previewSource != 0 && isOpenAlReady()) {
			deleteSource(previewSource);
			previewSource = 0;
		}
	}

	public static void stopAllEntitySources() {
		if (!isOpenAlReady()) {
			ENTITY_SOURCES.clear();
			return;
		}
		for (EntityAudioState st : ENTITY_SOURCES.values()) {
			deleteSource(st.sourceId);
		}
		ENTITY_SOURCES.clear();
	}

	public static void shutdown() {
		stopAllEntitySources();
		stopPreview();
		if (isOpenAlReady()) {
			for (int src : ONESHOT_SOURCES) deleteSource(src);
			ONESHOT_SOURCES.clear();
			for (int buf : AL_BUFFERS.values()) {
				if (buf != 0) AL10.alDeleteBuffers(buf);
			}
		}
		AL_BUFFERS.clear();
		PCM_CACHE.clear();
	}

	private static String resolveEffectiveSoundKey(NextbotEntity bot) {
		String sp = bot.getSoundPath();
		if (sp != null && !sp.isBlank()) return sp;
		String mp = bot.getMediaPath();
		if (mp != null && (mp.toLowerCase(Locale.ROOT).endsWith(".mp4") || mp.toLowerCase(Locale.ROOT).endsWith(".webm")) && FfmpegHelper.isAvailable()) {
			return mp;
		}
		return null;
	}

	private static float getEffectiveMasterVolume(MinecraftClient client) {
		ModSettings settings = NextbotConfigManager.getSettings();
		float mcMaster = client.options.getSoundVolume(SoundCategory.MASTER);
		float mcHostile = client.options.getSoundVolume(SoundCategory.HOSTILE);
		return Math.max(0.0f, Math.min(1.0f, mcMaster * Math.max(0.25f, mcHostile) * settings.globalVolume));
	}

	private static float computeBotGain(NextbotEntity bot, MinecraftClient client, float masterVol) {
		if (client.player == null) return 0f;
		double dist = Math.sqrt(bot.squaredDistanceTo(client.player));
		float maxRange = Math.max(10.0f, bot.getSoundRangeStat());
		if (dist >= maxRange) return 0.0f;
		float smoothFade = (float) Math.pow(Math.max(0.0, 1.0 - dist / maxRange), 1.35);
		// Clamped <= 1.0 so loud tracks never clip in OpenAL
		return Math.max(0.0f, Math.min(1.0f, bot.getSoundVolumeStat() * masterVol * (0.18f + 0.82f * smoothFade)));
	}

	private static int getOrLoadBufferSyncIfBuiltin(String soundKey) {
		Integer existing = AL_BUFFERS.get(soundKey);
		if (existing != null && existing != 0) return existing;

		DecodedPcm pcm = PCM_CACHE.get(soundKey);
		if (pcm == null && soundKey.startsWith("builtin:")) {
			pcm = decodeAudioKey(soundKey);
			if (pcm != null) PCM_CACHE.put(soundKey, pcm);
		}
		if (pcm != null) {
			return uploadPcmToAl(soundKey, pcm);
		}
		return getOrLoadBuffer(soundKey);
	}

	private static int getOrLoadBuffer(String soundKey) {
		Integer existing = AL_BUFFERS.get(soundKey);
		if (existing != null && existing != 0) return existing;

		DecodedPcm pcm = PCM_CACHE.get(soundKey);
		if (pcm != null) {
			return uploadPcmToAl(soundKey, pcm);
		}

		if (!LOAD_ERRORS.containsKey(soundKey) && LOADING_KEYS.add(soundKey)) {
			DECODER_POOL.submit(() -> {
				try {
					DecodedPcm decoded = decodeAudioKey(soundKey);
					if (decoded != null) {
						PCM_CACHE.put(soundKey, decoded);
						LOAD_ERRORS.remove(soundKey);
					} else {
						LOAD_ERRORS.put(soundKey, I18n.translate("error.nextbot_loader.audio_load_failed"));
					}
				} finally {
					LOADING_KEYS.remove(soundKey);
				}
			});
		}
		return 0;
	}

	private static int uploadPcmToAl(String key, DecodedPcm pcm) {
		Integer existing = AL_BUFFERS.get(key);
		if (existing != null && existing != 0) return existing;
		if (!isOpenAlReady()) return 0;

		int buf = AL10.alGenBuffers();
		if (buf == 0) return 0;
		ByteBuffer nativeBuf = MemoryUtil.memAlloc(pcm.monoPcm16.length);
		try {
			nativeBuf.put(pcm.monoPcm16).flip();
			AL10.alBufferData(buf, AL10.AL_FORMAT_MONO16, nativeBuf, pcm.sampleRate);
		} finally {
			MemoryUtil.memFree(nativeBuf);
		}
		AL_BUFFERS.put(key, buf);
		return buf;
	}

	private static void deleteSource(int src) {
		if (src == 0) return;
		try {
			AL10.alSourceStop(src);
			AL10.alSourcei(src, AL10.AL_BUFFER, 0);
			AL10.alDeleteSources(src);
		} catch (Throwable ignored) {}
	}

	private static DecodedPcm decodeAudioKey(String soundKey) {
		try {
			if (soundKey.startsWith("builtin:")) {
				String name = soundKey.substring("builtin:".length());
				String[] folders = {"/assets/" + NextbotLoaderMod.MOD_ID + "/audio/", "/assets/" + NextbotLoaderMod.MOD_ID + "/sounds/"};
				for (String folder : folders) {
					try (InputStream oggIn = NextbotAudioManager.class.getResourceAsStream(folder + name + ".ogg")) {
						if (oggIn != null) return decodeOggStream(oggIn);
					}
					try (InputStream mp3In = NextbotAudioManager.class.getResourceAsStream(folder + name + ".mp3")) {
						if (mp3In != null) return decodeMp3Stream(mp3In);
					}
					try (InputStream wavIn = NextbotAudioManager.class.getResourceAsStream(folder + name + ".wav")) {
						if (wavIn != null) return decodeWavBytes(wavIn.readAllBytes());
					}
				}
				LOAD_ERRORS.put(soundKey, "Missing builtin audio: " + name);
				return null;
			}

			Path file = NextbotConfigManager.resolveMediaPath(soundKey);
			if (file == null || !Files.isRegularFile(file)) {
				LOAD_ERRORS.put(soundKey, I18n.translate("error.nextbot_loader.audio_not_found", soundKey));
				return null;
			}
			String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
			if (lower.endsWith(".ogg") || lower.endsWith(".oga")) {
				try (InputStream is = new BufferedInputStream(Files.newInputStream(file))) {
					return decodeOggStream(is);
				}
			} else if (lower.endsWith(".mp3")) {
				return decodeMp3File(file);
			} else if (lower.endsWith(".wav") || lower.endsWith(".aiff") || lower.endsWith(".aif") || lower.endsWith(".au")) {
				return decodeJavaSoundFile(file);
			} else {
				if (FfmpegHelper.isAvailable()) {
					byte[] wavBytes = FfmpegHelper.decodeAudioToMonoWav(file);
					return decodeWavBytes(wavBytes);
				}
				LOAD_ERRORS.put(soundKey, I18n.translate("error.nextbot_loader.audio_need_ffmpeg", lower));
				return null;
			}
		} catch (Exception e) {
			NextbotLoaderMod.LOGGER.error("Failed to decode audio {}", soundKey, e);
			LOAD_ERRORS.put(soundKey, e.getMessage() != null ? e.getMessage() : "Audio decode error");
			return null;
		}
	}

	private static DecodedPcm decodeOggStream(InputStream is) throws IOException {
		try (OggAudioStream ogg = new OggAudioStream(is)) {
			AudioFormat fmt = ogg.getFormat();
			ByteBuffer buf = ogg.readAll();
			byte[] raw = new byte[buf.remaining()];
			buf.get(raw);
			byte[] mono = convertToMono16LE(raw, fmt);
			return new DecodedPcm(mono, (int) fmt.getSampleRate());
		}
	}

	private static DecodedPcm decodeMp3File(Path file) throws Exception {
		try (InputStream is = new BufferedInputStream(Files.newInputStream(file))) {
			return decodeMp3Stream(is);
		}
	}

	private static DecodedPcm decodeMp3Stream(InputStream is) throws Exception {
		ByteArrayOutputStream pcmOut = new ByteArrayOutputStream(256 * 1024);
		int sampleRate = 44100;
		Bitstream bitstream = new Bitstream(is);
		Decoder decoder = new Decoder();
		Header header;
		while ((header = bitstream.readFrame()) != null) {
			SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
			if (output != null) {
				sampleRate = output.getSampleFrequency();
				int channels = Math.max(1, output.getChannelCount());
				short[] samples = output.getBuffer();
				int len = output.getBufferLength();
				if (channels == 1) {
					for (int i = 0; i < len; i++) {
						short s = samples[i];
						pcmOut.write(s & 0xFF);
						pcmOut.write((s >> 8) & 0xFF);
					}
				} else {
					for (int i = 0; i + channels - 1 < len; i += channels) {
						int sum = 0;
						for (int c = 0; c < channels; c++) sum += samples[i + c];
						short s = (short) (sum / channels);
						pcmOut.write(s & 0xFF);
						pcmOut.write((s >> 8) & 0xFF);
					}
				}
			}
			bitstream.closeFrame();
			if (pcmOut.size() > 8 * 1024 * 1024) break;
		}
		bitstream.close();
		if (pcmOut.size() == 0) {
			throw new IOException(I18n.translate("error.nextbot_loader.mp3_empty"));
		}
		return new DecodedPcm(pcmOut.toByteArray(), sampleRate);
	}

	private static DecodedPcm decodeJavaSoundFile(Path file) throws Exception {
		try (AudioInputStream ais = AudioSystem.getAudioInputStream(file.toFile())) {
			return decodeAudioInputStream(ais);
		}
	}

	private static DecodedPcm decodeWavBytes(byte[] wavBytes) throws Exception {
		try (AudioInputStream ais = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wavBytes))) {
			return decodeAudioInputStream(ais);
		}
	}

	private static DecodedPcm decodeAudioInputStream(AudioInputStream source) throws IOException {
		AudioFormat base = source.getFormat();
		AudioFormat target = new AudioFormat(
			AudioFormat.Encoding.PCM_SIGNED,
			base.getSampleRate() > 0 ? base.getSampleRate() : 44100f,
			16,
			Math.max(1, base.getChannels()),
			Math.max(1, base.getChannels()) * 2,
			base.getSampleRate() > 0 ? base.getSampleRate() : 44100f,
			false
		);
		try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(target, source)) {
			byte[] raw = pcmStream.readAllBytes();
			byte[] mono = convertToMono16LE(raw, target);
			return new DecodedPcm(mono, (int) target.getSampleRate());
		}
	}

	private static byte[] convertToMono16LE(byte[] raw, AudioFormat fmt) {
		int channels = Math.max(1, fmt.getChannels());
		int sampleSizeBits = fmt.getSampleSizeInBits();
		boolean bigEndian = fmt.isBigEndian();

		if (channels == 1 && sampleSizeBits == 16 && !bigEndian) {
			return raw;
		}

		if (sampleSizeBits == 16) {
			int frameBytes = channels * 2;
			int frameCount = raw.length / frameBytes;
			byte[] mono = new byte[frameCount * 2];
			for (int f = 0; f < frameCount; f++) {
				int sum = 0;
				for (int c = 0; c < channels; c++) {
					int off = f * frameBytes + c * 2;
					short sample = bigEndian
						? (short) ((raw[off] << 8) | (raw[off + 1] & 0xFF))
						: (short) ((raw[off + 1] << 8) | (raw[off] & 0xFF));
					sum += sample;
				}
				short avg = (short) (sum / channels);
				mono[f * 2] = (byte) (avg & 0xFF);
				mono[f * 2 + 1] = (byte) ((avg >> 8) & 0xFF);
			}
			return mono;
		} else if (sampleSizeBits == 8) {
			int frameCount = raw.length / channels;
			byte[] mono = new byte[frameCount * 2];
			for (int f = 0; f < frameCount; f++) {
				int sum = 0;
				for (int c = 0; c < channels; c++) {
					int u8 = raw[f * channels + c] & 0xFF;
					sum += (u8 - 128) * 256;
				}
				short avg = (short) (sum / channels);
				mono[f * 2] = (byte) (avg & 0xFF);
				mono[f * 2 + 1] = (byte) ((avg >> 8) & 0xFF);
			}
			return mono;
		}

		return raw;
	}
}
