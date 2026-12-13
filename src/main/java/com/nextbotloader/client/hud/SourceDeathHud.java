package com.nextbotloader.client.hud;

import com.nextbotloader.client.ragdoll.SourceDeathManager;
import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

/**
 * Renders:
 * 1. Half-Life 2 / Source Engine crimson fullscreen death tint.
 * 2. Escalating VHS glitch vignette & chromatic distortion bars when a Nextbot closes within ~3-5 blocks.
 * 3. Live ECG Cardiogram oscilloscope monitor when a Nextbot is chasing nearby or on flatline.
 */
public final class SourceDeathHud {
	private static final int ECG_SAMPLES = 96;
	private static final float[] ECG_RING = new float[ECG_SAMPLES];
	private static int ecgWriteIdx = 0;
	private static long lastSampleMs = 0L;

	private SourceDeathHud() {}

	public static void render(DrawContext ctx) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null || client.world == null || client.player == null) return;

		int sw = ctx.getScaledWindowWidth();
		int sh = ctx.getScaledWindowHeight();
		ModSettings settings = NextbotConfigManager.getSettings();

		// 1. Source Engine crimson death tint
		if (SourceDeathManager.isLocalDeathActive()) {
			float t = SourceDeathManager.getLocalDeathElapsedSeconds();
			float alphaF;
			if (t < 0.25f) {
				float p = t / 0.25f;
				alphaF = 45f + 65f * (1f - (1f - p) * (1f - p));
			} else {
				float p = Math.min(1f, (t - 0.25f) / 3.2f);
				alphaF = 110f + 58f * (1f - (1f - p) * (1f - p));
			}
			int a = Math.max(0, Math.min(200, (int) alphaF));
			int crimsonOverlay = (a << 24) | 0xB80000;
			ctx.fill(0, 0, sw, sh, crimsonOverlay);

			int barAlpha = Math.min(220, a + 45);
			ctx.fillGradient(0, 0, sw, 48, (barAlpha << 24) | 0x3A0000, 0x003A0000);
			ctx.fillGradient(0, sh - 60, sw, sh, 0x003A0000, (barAlpha << 24) | 0x3A0000);
		} else if (settings.proximityFearEffect) {
			// 2. Escalating VHS glitch vignette when Nextbot is dangerously close (~3-6 blocks, extra strong behind back!)
			float panic = SourceDeathManager.getProximityPanic();
			if (panic > 0.02f) {
				renderProximityGlitchVignette(ctx, sw, sh, panic);
			}
		}

		// 3. Live ECG Cardiogram Monitor Widget
		float dist = SourceDeathManager.getNearestNextbotDistance();
		boolean flatlined = SourceDeathManager.isEcgFlatlined();
		if (settings.ecgHudEnabled && (dist < 28.0f || flatlined)) {
			updateEcgWaveform(flatlined);
			renderEcgWidget(ctx, client.textRenderer, dist, flatlined);
		}
	}

	private static void renderProximityGlitchVignette(DrawContext ctx, int sw, int sh, float panic) {
		long nowMs = System.currentTimeMillis();
		// Subtle heartbeat pulse synced with proximity danger
		float pulse = 0.82f + 0.18f * (float) Math.sin(nowMs * 0.018);
		float intensity = Math.min(1.0f, panic * pulse);

		// Dark-crimson vignette border gradients (top, bottom, left, right)
		int edgeH = Math.max(28, Math.round(sh * (0.13f + 0.16f * intensity)));
		int edgeW = Math.max(24, Math.round(sw * (0.09f + 0.12f * intensity)));
		int vAlpha = Math.min(190, Math.round((float) Math.pow(intensity, 1.2) * 185f));
		int darkEdge = (vAlpha << 24) | 0x2A0008;
		int redEdge = (Math.min(160, Math.round(intensity * 135f)) << 24) | 0x9E0018;

		// Top & bottom crimson-black vignette
		ctx.fillGradient(0, 0, sw, edgeH, darkEdge, 0x002A0008);
		ctx.fillGradient(0, sh - edgeH, sw, sh, 0x002A0008, darkEdge);
		// Left & right stepped crimson edges
		int strips = 8;
		int stepW = Math.max(1, edgeW / strips);
		for (int i = 0; i < strips; i++) {
			float f = 1.0f - ((float) i / (float) strips);
			int sa = Math.round(f * f * vAlpha * 0.90f);
			if (sa <= 2) continue;
			int col = (sa << 24) | 0x4A0010;
			int lx = i * stepW;
			int rx = sw - (i + 1) * stepW;
			ctx.fill(lx, 0, lx + stepW, sh, col);
			ctx.fill(rx, 0, rx + stepW, sh, col);
		}
		// Faint full-screen danger tint when very close
		if (intensity > 0.60f) {
			int tintA = Math.round((intensity - 0.60f) * 95f);
			ctx.fill(0, 0, sw, sh, (tintA << 24) | 0x600010);
		}

		// Flickering VHS chromatic glitch bars (kick in once closer than ~7-8 blocks)
		if (intensity > 0.20f) {
			float glitchStrength = (intensity - 0.20f) / 0.80f;
			long frameBucket = nowMs / 45L; // ~22 Hz VHS jitter clock
			int barCount = Math.max(1, Math.round(glitchStrength * 10f));
			for (int i = 0; i < barCount; i++) {
				long h = hash(frameBucket * 31L + i * 977L);
				int gy = (int) (Math.abs(h) % Math.max(1, sh));
				int gh = 1 + (int) (Math.abs(h >> 12) % (glitchStrength > 0.6f ? 4 : 2));
				int gw = Math.max(18, (int) (sw * (0.08f + ((h >> 20) & 0xFF) / 255.0f * (0.28f * glitchStrength))));
				// Bias glitch bars toward screen edges so center crosshair remains readable
				boolean leftSide = ((h >> 30) & 1L) == 0;
				int gx = leftSide
					? (int) ((Math.abs(h >> 8) % Math.max(1, sw / 3)))
					: Math.max(0, sw - gw - (int) ((Math.abs(h >> 8) % Math.max(1, sw / 3))));

				int ga = Math.min(135, Math.round(glitchStrength * (55f + ((h >> 16) & 0x3F))));
				int shift = 2 + Math.round(glitchStrength * 5f);
				// Red/cyan chromatic aberration pair
				ctx.fill(Math.max(0, gx - shift), gy, Math.min(sw, gx - shift + gw), Math.min(sh, gy + gh), (ga << 24) | 0xFF1A40);
				ctx.fill(Math.max(0, gx + shift), gy, Math.min(sw, gx + shift + gw), Math.min(sh, gy + gh), ((ga * 3 / 4) << 24) | 0x00EEFF);
			}
		}

		// Subtle horizontal VHS scanlines when very close
		if (intensity > 0.35f) {
			int scanA = Math.min(44, Math.round((intensity - 0.35f) * 65f));
			int scanCol = (scanA << 24) | 0x000000;
			int offset = (int) ((nowMs / 60L) % 4L);
			for (int y = offset; y < sh; y += 4) {
				ctx.fill(0, y, sw, y + 1, scanCol);
			}
		}

		// Subtle directional edge flash if Nextbot is right behind your back!
		if (SourceDeathManager.isNearestBotBehindPlayer() && intensity > 0.45f) {
			int pulseEdge = Math.min(140, Math.round((intensity - 0.45f) * 210f * pulse));
			ctx.fillGradient(0, sh - 22, sw, sh, 0x00FF1030, (pulseEdge << 24) | 0xD80028);
			ctx.fill(0, 0, sw, 2, redEdge);
		}
	}

	private static long hash(long x) {
		x ^= (x << 21);
		x ^= (x >>> 35);
		x ^= (x << 4);
		return x;
	}

	private static void updateEcgWaveform(boolean flatlined) {
		long now = System.currentTimeMillis();
		if (now - lastSampleMs < 18L) return;
		lastSampleMs = now;

		float val = 0f;
		if (!flatlined) {
			long sincePulse = now - SourceDeathManager.getLastEcgPulseMs();
			if (sincePulse >= 0 && sincePulse < 35) {
				val = 0.22f * (float) Math.sin((sincePulse / 35.0) * Math.PI);
			} else if (sincePulse >= 45 && sincePulse < 65) {
				val = -0.25f;
			} else if (sincePulse >= 65 && sincePulse < 95) {
				val = 1.0f;
			} else if (sincePulse >= 95 && sincePulse < 120) {
				val = -0.42f;
			} else if (sincePulse >= 145 && sincePulse < 210) {
				val = 0.30f * (float) Math.sin(((sincePulse - 145) / 65.0) * Math.PI);
			}
		}

		ECG_RING[ecgWriteIdx] = val;
		ecgWriteIdx = (ecgWriteIdx + 1) % ECG_SAMPLES;
	}

	private static void renderEcgWidget(DrawContext ctx, TextRenderer tr, float dist, boolean flatlined) {
		int x = 12;
		int y = ctx.getScaledWindowHeight() - 62;
		int w = 138;
		int h = 48;

		ctx.fill(x, y, x + w, y + h, 0xB8090E12);
		int borderColor = flatlined ? 0xFFFF2233 : (dist < 10f ? 0xFFFF5533 : (dist < 18f ? 0xFFFFB020 : 0xFF28E07B));
		ctx.fill(x, y, x + w, y + 1, borderColor);
		ctx.fill(x, y + h - 1, x + w, y + h, borderColor);
		ctx.fill(x, y, x + 1, y + h, borderColor);
		ctx.fill(x + w - 1, y, x + w, y + h, borderColor);

		for (int gx = x + 16; gx < x + w; gx += 16) {
			ctx.fill(gx, y + 14, gx + 1, y + h - 3, 0x2238FF99);
		}
		int midY = y + 32;
		ctx.fill(x + 3, midY, x + w - 3, midY + 1, 0x2838FF99);

		String header = flatlined
			? "§c§lECG  0 BPM  FLATLINE"
			: String.format("ECG  %d BPM  %.0fm", Math.round(SourceDeathManager.getEcgBpm()), dist);
		ctx.drawTextWithShadow(tr, header, x + 6, y + 4, borderColor);

		int plotLeft = x + 5;
		int plotW = w - 10;
		int prevPy = midY;
		for (int i = 0; i < ECG_SAMPLES; i++) {
			int idx = (ecgWriteIdx + i) % ECG_SAMPLES;
			float sample = ECG_RING[idx];
			int px = plotLeft + (i * plotW) / ECG_SAMPLES;
			int py = midY - Math.round(sample * 12.0f);

			float fade = (float) i / (float) ECG_SAMPLES;
			int alpha = Math.max(40, Math.min(255, (int) (40 + fade * 215)));
			int lineColor = (alpha << 24) | (borderColor & 0x00FFFFFF);

			int yMin = Math.min(prevPy, py);
			int yMax = Math.max(prevPy, py);
			ctx.fill(px, yMin, px + 2, yMax + 2, lineColor);
			prevPy = py;
		}
	}
}
