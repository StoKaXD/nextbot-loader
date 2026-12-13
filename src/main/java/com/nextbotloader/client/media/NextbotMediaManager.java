package com.nextbotloader.client.media;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.client.gmod.VtfDecoder;
import com.nextbotloader.config.NextbotConfigManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;
import org.jcodec.api.FrameGrab;
import org.jcodec.common.DemuxerTrackMeta;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.io.SeekableByteChannel;
import org.jcodec.common.model.Picture;
import org.jcodec.scale.AWTUtil;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loads, caches, decodes, and animates Nextbot visuals:
 * - Built-in PNG assets (Tung Tung Tung Sahur, 67 Kid)
 * - Static images (.png, .jpg, .jpeg, .bmp, .webp)
 * - Animated GIFs (.gif) with proper frame disposal, offsets, and timing
 * - Animated MP4 videos (.mp4, .mov, .webm) decoded asynchronously via pure-Java JCodec (with ffmpeg fallback)
 */
public final class NextbotMediaManager {
	public static final Identifier BUILTIN_OBUNGA_TEX = Identifier.of(NextbotLoaderMod.MOD_ID, "textures/nextbots/obunga.png");

	private static final int MAX_STATIC_DIM = 1024;
	private static final int MAX_ANIM_DIM = 420;
	private static final int MAX_GIF_FRAMES = 240;
	private static final int MAX_VIDEO_FRAMES = 220;

	private static final ExecutorService DECODER_POOL = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "nextbotloader-media-decoder");
		t.setDaemon(true);
		return t;
	});

	private static final Map<String, MediaEntry> CACHE = new ConcurrentHashMap<>();
	private static final AtomicInteger TEX_COUNTER = new AtomicInteger(0);

	private NextbotMediaManager() {}

	public static final class MediaHandle {
		public final Identifier textureId;
		public final float aspectRatio; // width / height
		public final boolean loading;
		public final String error;

		public MediaHandle(Identifier textureId, float aspectRatio, boolean loading, String error) {
			this.textureId = textureId;
			this.aspectRatio = aspectRatio;
			this.loading = loading;
			this.error = error;
		}
	}

	private static final class DecodedMedia {
		final int width;
		final int height;
		final int[][] argbFrames;
		final int[] delaysMs;

		DecodedMedia(int width, int height, int[][] argbFrames, int[] delaysMs) {
			this.width = width;
			this.height = height;
			this.argbFrames = argbFrames;
			this.delaysMs = delaysMs;
		}
	}

	private static final class MediaEntry {
		final String key;
		volatile boolean loading = true;
		volatile String error = null;
		volatile DecodedMedia decoded = null;

		// GPU state (render thread only)
		Identifier textureId = null;
		NativeImageBackedTexture gpuTexture = null;
		int uploadedFrameIndex = -1;
		long animStartMs = System.currentTimeMillis();
		int totalDurationMs = 1000;
		float aspectRatio = 0.78f;

		MediaEntry(String key) {
			this.key = key;
		}
	}

	/**
	 * Returns the current GPU texture Identifier to render for the given mediaPath.
	 * Automatically advances GIF/MP4 frames smoothly on the render thread.
	 */
	public static MediaHandle resolveForRender(String mediaPath) {
		if (mediaPath == null || mediaPath.isBlank() || mediaPath.equals("builtin:obunga")) {
			return new MediaHandle(BUILTIN_OBUNGA_TEX, 0.80f, false, null);
		}

		MediaEntry entry = CACHE.computeIfAbsent(mediaPath, NextbotMediaManager::startAsyncLoad);

		// Render-thread GPU texture creation / frame update
		DecodedMedia dec = entry.decoded;
		if (dec != null && dec.argbFrames.length > 0) {
			if (entry.gpuTexture == null) {
				initGpuTexture(entry, dec);
			}
			if (entry.gpuTexture != null) {
				int frameIdx = selectCurrentFrame(entry, dec);
				if (frameIdx != entry.uploadedFrameIndex) {
					uploadFrameToGpu(entry, dec, frameIdx);
				}
				return new MediaHandle(entry.textureId, entry.aspectRatio, false, null);
			}
		}

		// Fallback while loading or on error
		return new MediaHandle(BUILTIN_OBUNGA_TEX, entry.aspectRatio, entry.loading, entry.error);
	}

	public static void invalidate(String mediaPath) {
		if (mediaPath == null) return;
		MediaEntry removed = CACHE.remove(mediaPath);
		if (removed != null) {
			destroyEntryGpu(removed);
		}
	}

	public static void clearAll() {
		for (MediaEntry entry : CACHE.values()) {
			destroyEntryGpu(entry);
		}
		CACHE.clear();
	}

	private static void destroyEntryGpu(MediaEntry entry) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client != null && entry.textureId != null) {
			Identifier id = entry.textureId;
			client.execute(() -> client.getTextureManager().destroyTexture(id));
		}
	}

	private static void initGpuTexture(MediaEntry entry, DecodedMedia dec) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null) return;
		NativeImage img = new NativeImage(NativeImage.Format.RGBA, dec.width, dec.height, false);
		Identifier texId = Identifier.of(NextbotLoaderMod.MOD_ID, "dynamic/nextbot_" + TEX_COUNTER.incrementAndGet());
		NativeImageBackedTexture tex = new NativeImageBackedTexture(() -> texId.toString(), img);
		client.getTextureManager().registerTexture(texId, tex);

		entry.textureId = texId;
		entry.gpuTexture = tex;
		entry.uploadedFrameIndex = -1;
		entry.aspectRatio = Math.max(0.35f, Math.min(2.5f, (float) dec.width / (float) dec.height));

		int total = 0;
		for (int d : dec.delaysMs) total += Math.max(20, d);
		entry.totalDurationMs = Math.max(40, total);
		entry.animStartMs = System.currentTimeMillis();
	}

	private static int selectCurrentFrame(MediaEntry entry, DecodedMedia dec) {
		if (dec.argbFrames.length <= 1) return 0;
		long elapsed = (System.currentTimeMillis() - entry.animStartMs) % entry.totalDurationMs;
		int acc = 0;
		for (int i = 0; i < dec.delaysMs.length; i++) {
			acc += Math.max(20, dec.delaysMs[i]);
			if (elapsed < acc) return i;
		}
		return 0;
	}

	private static void uploadFrameToGpu(MediaEntry entry, DecodedMedia dec, int frameIndex) {
		NativeImage img = entry.gpuTexture.getImage();
		if (img == null) return;
		int[] pixels = dec.argbFrames[frameIndex];
		int w = dec.width;
		int h = dec.height;
		int idx = 0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				img.setColorArgb(x, y, pixels[idx++]);
			}
		}
		entry.gpuTexture.upload();
		entry.uploadedFrameIndex = frameIndex;
	}

	private static MediaEntry startAsyncLoad(String mediaPath) {
		MediaEntry entry = new MediaEntry(mediaPath);
		DECODER_POOL.submit(() -> {
			try {
				Path file = NextbotConfigManager.resolveMediaPath(mediaPath);
				if (file == null || !Files.isRegularFile(file)) {
					entry.error = I18n.translate("error.nextbot_loader.media_not_found", mediaPath);
					entry.loading = false;
					return;
				}
				String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
				DecodedMedia result;
				if (lower.endsWith(".gif")) {
					result = decodeGif(file);
				} else if (lower.endsWith(".vtf")) {
					result = decodeVtfFile(file);
				} else if (lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm") || lower.endsWith(".mkv")) {
					result = decodeVideo(file);
				} else {
					result = decodeStaticImage(file);
				}

				if (result == null || result.argbFrames.length == 0) {
					entry.error = I18n.translate("error.nextbot_loader.media_decode_failed", file.getFileName());
				} else {
					entry.decoded = result;
					entry.aspectRatio = Math.max(0.35f, Math.min(2.5f, (float) result.width / (float) result.height));
				}
			} catch (Exception e) {
				NextbotLoaderMod.LOGGER.error("Failed to decode media {}", mediaPath, e);
				entry.error = e.getMessage() != null ? e.getMessage() : I18n.translate("error.nextbot_loader.media_decode_error");
			} finally {
				entry.loading = false;
			}
		});
		return entry;
	}

	private static DecodedMedia decodeStaticImage(Path file) throws IOException {
		BufferedImage raw = ImageIO.read(file.toFile());
		if (raw == null && FfmpegHelper.isAvailable()) {
			// Fallback for .webp or unusual formats via ffmpeg
			List<BufferedImage> frames = FfmpegHelper.decodeVideoFrames(file, MAX_STATIC_DIM, MAX_STATIC_DIM, 1, 1);
			if (!frames.isEmpty()) raw = frames.get(0);
		}
		if (raw == null) {
			throw new IOException(I18n.translate("error.nextbot_loader.media_unsupported_img", file.getFileName()));
		}
		BufferedImage scaled = scaleIfNeeded(raw, MAX_STATIC_DIM);
		int[] argb = toArgbArray(scaled);
		return new DecodedMedia(scaled.getWidth(), scaled.getHeight(), new int[][]{argb}, new int[]{1000});
	}

	private static DecodedMedia decodeVtfFile(Path file) throws IOException {
		byte[] bytes = Files.readAllBytes(file);
		VtfDecoder.DecodedVtf vtf = VtfDecoder.decode(bytes, 48);
		BufferedImage[] frames = vtf.frames();
		int maxDim = frames.length > 1 ? MAX_ANIM_DIM : MAX_STATIC_DIM;
		BufferedImage first = scaleIfNeeded(frames[0], maxDim);
		int outW = first.getWidth();
		int outH = first.getHeight();
		int[][] arr = new int[frames.length][];
		int[] delays = new int[frames.length];
		for (int i = 0; i < frames.length; i++) {
			BufferedImage f = (i == 0) ? first : scaleExact(frames[i], outW, outH);
			arr[i] = toArgbArray(f);
			delays[i] = 80;
		}
		return new DecodedMedia(outW, outH, arr, delays);
	}

	/**
	 * Pure-Java animated GIF decoder respecting frame offsets, transparency, disposal methods, and timing.
	 */
	private static DecodedMedia decodeGif(Path file) throws IOException {
		Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
		if (!readers.hasNext()) {
			return decodeStaticImage(file);
		}
		ImageReader reader = readers.next();
		try (ImageInputStream iis = ImageIO.createImageInputStream(file.toFile())) {
			reader.setInput(iis, false);

			int canvasW = -1;
			int canvasH = -1;
			IIOMetadata streamMeta = reader.getStreamMetadata();
			if (streamMeta != null) {
				Node root = streamMeta.getAsTree(streamMeta.getNativeMetadataFormatName());
				Node lsd = findChildNode(root, "LogicalScreenDescriptor");
				if (lsd != null) {
					canvasW = getIntAttr(lsd, "logicalScreenWidth", -1);
					canvasH = getIntAttr(lsd, "logicalScreenHeight", -1);
				}
			}

			int numFrames = Math.min(reader.getNumImages(true), MAX_GIF_FRAMES);
			if (numFrames <= 0) {
				throw new IOException("Empty GIF file");
			}

			BufferedImage first = reader.read(0);
			if (canvasW <= 0) canvasW = first.getWidth();
			if (canvasH <= 0) canvasH = first.getHeight();

			// Determine scaled output size
			int outW = canvasW;
			int outH = canvasH;
			if (outW > MAX_ANIM_DIM || outH > MAX_ANIM_DIM) {
				double scale = Math.min((double) MAX_ANIM_DIM / outW, (double) MAX_ANIM_DIM / outH);
				outW = Math.max(1, (int) Math.round(outW * scale));
				outH = Math.max(1, (int) Math.round(outH * scale));
			}

			BufferedImage canvas = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
			BufferedImage backup = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);

			List<int[]> framePixels = new ArrayList<>(numFrames);
			List<Integer> delays = new ArrayList<>(numFrames);

			for (int i = 0; i < numFrames; i++) {
				BufferedImage frame = (i == 0) ? first : reader.read(i);
				IIOMetadata meta = reader.getImageMetadata(i);

				int left = 0, top = 0, delayMs = 80;
				String disposal = "none";

				if (meta != null) {
					Node root = meta.getAsTree(meta.getNativeMetadataFormatName());
					Node desc = findChildNode(root, "ImageDescriptor");
					if (desc != null) {
						left = getIntAttr(desc, "imageLeftPosition", 0);
						top = getIntAttr(desc, "imageTopPosition", 0);
					}
					Node gce = findChildNode(root, "GraphicControlExtension");
					if (gce != null) {
						int delayCs = getIntAttr(gce, "delayTime", 8);
						delayMs = delayCs <= 1 ? 80 : delayCs * 10;
						NamedNodeMap attrs = gce.getAttributes();
						Node dispNode = attrs != null ? attrs.getNamedItem("disposalMethod") : null;
						if (dispNode != null) disposal = dispNode.getNodeValue();
					}
				}

				// Save backup if disposal is restoreToPrevious
				if ("restoreToPrevious".equals(disposal)) {
					Graphics2D bg = backup.createGraphics();
					bg.setComposite(AlphaComposite.Src);
					bg.drawImage(canvas, 0, 0, null);
					bg.dispose();
				}

				Graphics2D g = canvas.createGraphics();
				g.drawImage(frame, left, top, null);
				g.dispose();

				BufferedImage outFrame = (outW == canvasW && outH == canvasH)
					? canvas
					: scaleExact(canvas, outW, outH);
				framePixels.add(toArgbArray(outFrame));
				delays.add(Math.max(20, delayMs));

				// Apply disposal after capturing frame
				if ("restoreToBackgroundColor".equals(disposal)) {
					Graphics2D cg = canvas.createGraphics();
					cg.setComposite(AlphaComposite.Clear);
					cg.setColor(new Color(0, 0, 0, 0));
					cg.fillRect(left, top, frame.getWidth(), frame.getHeight());
					cg.dispose();
				} else if ("restoreToPrevious".equals(disposal)) {
					Graphics2D cg = canvas.createGraphics();
					cg.setComposite(AlphaComposite.Src);
					cg.drawImage(backup, 0, 0, null);
					cg.dispose();
				}
			}

			int[][] arr = framePixels.toArray(new int[0][]);
			int[] delayArr = delays.stream().mapToInt(Integer::intValue).toArray();
			return new DecodedMedia(outW, outH, arr, delayArr);
		} finally {
			reader.dispose();
		}
	}

	/**
	 * Decodes MP4/MOV/WebM videos into animated frames using bundled pure-Java JCodec,
	 * automatically falling back to system ffmpeg if the codec is unsupported (e.g. HEVC/VP9/AV1).
	 */
	private static DecodedMedia decodeVideo(Path file) throws IOException {
		// Tier 1: Pure-Java JCodec (H.264 MP4 works out-of-the-box without external installs)
		try (SeekableByteChannel ch = NIOUtils.readableChannel(file.toFile())) {
			FrameGrab grab = FrameGrab.createFrameGrab(ch);
			DemuxerTrackMeta meta = grab.getVideoTrack().getMeta();
			double totalDurationSec = meta != null ? meta.getTotalDuration() : 5.0;
			int totalFrames = meta != null ? meta.getTotalFrames() : 120;
			double srcFps = (totalDurationSec > 0.05 && totalFrames > 0)
				? (totalFrames / totalDurationSec)
				: 24.0;

			// Sub-sample to max ~18 fps and MAX_VIDEO_FRAMES so memory stays crisp and fast
			int frameStep = Math.max(1, (int) Math.round(srcFps / 18.0));
			if (totalFrames > 0 && (totalFrames / frameStep) > MAX_VIDEO_FRAMES) {
				frameStep = Math.max(frameStep, (int) Math.ceil((double) totalFrames / MAX_VIDEO_FRAMES));
			}
			int frameDelayMs = Math.max(33, (int) Math.round((1000.0 * frameStep) / Math.max(5.0, srcFps)));

			List<int[]> pixels = new ArrayList<>();
			int outW = -1;
			int outH = -1;
			int rawIndex = 0;

			Picture pic;
			while ((pic = grab.getNativeFrame()) != null && pixels.size() < MAX_VIDEO_FRAMES) {
				if (rawIndex % frameStep == 0) {
					BufferedImage bi = AWTUtil.toBufferedImage(pic);
					if (outW <= 0) {
						double scale = Math.min(1.0, Math.min((double) MAX_ANIM_DIM / bi.getWidth(), (double) MAX_ANIM_DIM / bi.getHeight()));
						outW = Math.max(1, (int) Math.round(bi.getWidth() * scale));
						outH = Math.max(1, (int) Math.round(bi.getHeight() * scale));
					}
					BufferedImage scaled = (bi.getWidth() == outW && bi.getHeight() == outH)
						? bi
						: scaleExact(bi, outW, outH);
					pixels.add(toArgbArray(scaled));
				}
				rawIndex++;
			}

			if (!pixels.isEmpty() && outW > 0) {
				int[] delays = new int[pixels.size()];
				java.util.Arrays.fill(delays, frameDelayMs);
				NextbotLoaderMod.LOGGER.info("Decoded MP4 via JCodec: {} ({} frames, {}x{})", file.getFileName(), pixels.size(), outW, outH);
				return new DecodedMedia(outW, outH, pixels.toArray(new int[0][]), delays);
			}
		} catch (Exception jcodecErr) {
			NextbotLoaderMod.LOGGER.warn("JCodec could not decode {} ({}), trying ffmpeg fallback...", file.getFileName(), jcodecErr.getMessage());
		}

		// Tier 2: ffmpeg fallback for H.265/HEVC, VP9, AV1, WebM
		if (FfmpegHelper.isAvailable()) {
			int targetFps = 16;
			List<BufferedImage> frames = FfmpegHelper.decodeVideoFrames(file, MAX_ANIM_DIM, MAX_ANIM_DIM, targetFps, MAX_VIDEO_FRAMES);
			if (!frames.isEmpty()) {
				int outW = frames.get(0).getWidth();
				int outH = frames.get(0).getHeight();
				int[][] arr = new int[frames.size()][];
				int[] delays = new int[frames.size()];
				for (int i = 0; i < frames.size(); i++) {
					BufferedImage f = frames.get(i);
					if (f.getWidth() != outW || f.getHeight() != outH) {
						f = scaleExact(f, outW, outH);
					}
					arr[i] = toArgbArray(f);
					delays[i] = 1000 / targetFps;
				}
				NextbotLoaderMod.LOGGER.info("Decoded video via ffmpeg: {} ({} frames, {}x{})", file.getFileName(), frames.size(), outW, outH);
				return new DecodedMedia(outW, outH, arr, delays);
			}
		}

		throw new IOException(I18n.translate("error.nextbot_loader.media_unsupported_mp4", file.getFileName()));
	}

	private static BufferedImage scaleIfNeeded(BufferedImage src, int maxDim) {
		int w = src.getWidth();
		int h = src.getHeight();
		if (w <= maxDim && h <= maxDim && src.getType() == BufferedImage.TYPE_INT_ARGB) {
			return src;
		}
		double scale = Math.min(1.0, Math.min((double) maxDim / w, (double) maxDim / h));
		int nw = Math.max(1, (int) Math.round(w * scale));
		int nh = Math.max(1, (int) Math.round(h * scale));
		return scaleExact(src, nw, nh);
	}

	private static BufferedImage scaleExact(BufferedImage src, int w, int h) {
		BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = out.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(src, 0, 0, w, h, null);
		g.dispose();
		return out;
	}

	private static int[] toArgbArray(BufferedImage img) {
		int w = img.getWidth();
		int h = img.getHeight();
		int[] out = new int[w * h];
		img.getRGB(0, 0, w, h, out, 0, w);
		return out;
	}

	private static Node findChildNode(Node root, String name) {
		if (root == null) return null;
		NodeList list = root.getChildNodes();
		for (int i = 0; i < list.getLength(); i++) {
			Node child = list.item(i);
			if (name.equals(child.getNodeName())) return child;
		}
		return null;
	}

	private static int getIntAttr(Node node, String attrName, int fallback) {
		if (node == null || node.getAttributes() == null) return fallback;
		Node item = node.getAttributes().getNamedItem(attrName);
		if (item == null) return fallback;
		try {
			return Integer.parseInt(item.getNodeValue());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
