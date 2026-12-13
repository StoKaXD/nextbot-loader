package com.nextbotloader.client.media;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.config.NextbotConfigManager;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Optional ffmpeg helper for fallback decoding of exotic video/audio codecs
 * (e.g., HEVC/VP9/AV1 MP4, WebP, M4A, FLAC, OPUS, AAC audio inside MP4).
 * Standard PNG/JPG/GIF/H.264-MP4 and OGG/MP3/WAV work 100% pure-Java with ZERO external tools!
 */
public final class FfmpegHelper {
	private static volatile Boolean checked = null;
	private static volatile String ffmpegExecutable = null;

	private FfmpegHelper() {}

	public static synchronized String findExecutable() {
		if (checked != null) return ffmpegExecutable;
		checked = true;

		// 1. Check mod tools directory first: config/nextbot_loader/tools/ffmpeg(.exe)
		Path toolsDir = NextbotConfigManager.getConfigDir().resolve("tools");
		for (String name : new String[]{"ffmpeg.exe", "ffmpeg"}) {
			Path candidate = toolsDir.resolve(name);
			if (Files.isRegularFile(candidate)) {
				ffmpegExecutable = candidate.toAbsolutePath().toString();
				NextbotLoaderMod.LOGGER.info("Found local ffmpeg at {}", ffmpegExecutable);
				return ffmpegExecutable;
			}
		}

		// 2. Check system PATH
		try {
			Process p = new ProcessBuilder("ffmpeg", "-version")
				.redirectErrorStream(true)
				.start();
			if (p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0) {
				ffmpegExecutable = "ffmpeg";
				NextbotLoaderMod.LOGGER.info("Found system ffmpeg on PATH");
				return ffmpegExecutable;
			}
		} catch (Exception ignored) {
		}

		ffmpegExecutable = null;
		return null;
	}

	public static boolean isAvailable() {
		return findExecutable() != null;
	}

	/**
	 * Extracts mono 16-bit 44100 Hz WAV bytes from any audio/video file via ffmpeg.
	 */
	public static byte[] decodeAudioToMonoWav(Path inputFile) throws IOException {
		String exe = findExecutable();
		if (exe == null) {
			throw new IOException("ffmpeg not found");
		}

		ProcessBuilder pb = new ProcessBuilder(
			exe, "-v", "error",
			"-i", inputFile.toAbsolutePath().toString(),
			"-vn",
			"-ac", "1",
			"-ar", "44100",
			"-f", "wav",
			"-acodec", "pcm_s16le",
			"pipe:1"
		);
		Process process = pb.start();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Thread errDrainer = new Thread(() -> {
			try (InputStream err = process.getErrorStream()) {
				err.readAllBytes();
			} catch (IOException ignored) {}
		}, "nextbotloader-ffmpeg-err");
		errDrainer.setDaemon(true);
		errDrainer.start();

		try (InputStream in = process.getInputStream()) {
			byte[] buf = new byte[16384];
			int read;
			while ((read = in.read(buf)) != -1) {
				out.write(buf, 0, read);
				if (out.size() > 64 * 1024 * 1024) {
					process.destroyForcibly();
					break;
				}
			}
		}

		try {
			process.waitFor(20, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (out.size() < 44) {
			throw new IOException("ffmpeg produced no audio for " + inputFile.getFileName());
		}
		return out.toByteArray();
	}

	/**
	 * Decodes a video file into raw RGBA BufferedImages using ffmpeg at targetFps (capped to maxFrames).
	 */
	public static List<BufferedImage> decodeVideoFrames(Path inputFile, int targetWidth, int targetHeight, int targetFps, int maxFrames) throws IOException {
		String exe = findExecutable();
		if (exe == null) {
			throw new IOException("ffmpeg not found");
		}

		String filter = String.format("fps=%d,scale=%d:%d:force_original_aspect_ratio=decrease", targetFps, targetWidth, targetHeight);
		// Use image2pipe PNG so we preserve exact post-scaled dimensions cleanly
		ProcessBuilder pb = new ProcessBuilder(
			exe, "-v", "error",
			"-i", inputFile.toAbsolutePath().toString(),
			"-vf", filter,
			"-frames:v", String.valueOf(maxFrames),
			"-f", "image2pipe",
			"-vcodec", "png",
			"pipe:1"
		);
		Process process = pb.start();
		Thread errDrainer = new Thread(() -> {
			try (InputStream err = process.getErrorStream()) {
				err.readAllBytes();
			} catch (IOException ignored) {}
		}, "nextbotloader-ffmpeg-verr");
		errDrainer.setDaemon(true);
		errDrainer.start();

		byte[] allBytes;
		try (InputStream in = process.getInputStream()) {
			allBytes = in.readAllBytes();
		}
		try {
			process.waitFor(30, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		// Split concatenated PNG stream on 8-byte PNG signature 89 50 4E 47 0D 0A 1A 0A
		List<BufferedImage> frames = new ArrayList<>();
		byte[] sig = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
		List<Integer> offsets = new ArrayList<>();
		for (int i = 0; i <= allBytes.length - sig.length; i++) {
			boolean match = true;
			for (int j = 0; j < sig.length; j++) {
				if (allBytes[i + j] != sig[j]) {
					match = false;
					break;
				}
			}
			if (match) offsets.add(i);
		}

		for (int idx = 0; idx < offsets.size(); idx++) {
			int start = offsets.get(idx);
			int end = (idx + 1 < offsets.size()) ? offsets.get(idx + 1) : allBytes.length;
			try (java.io.ByteArrayInputStream bais = new java.io.ByteArrayInputStream(allBytes, start, end - start)) {
				BufferedImage img = javax.imageio.ImageIO.read(bais);
				if (img != null) frames.add(img);
			}
		}
		return frames;
	}
}
