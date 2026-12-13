package com.nextbotloader.client.gmod;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pure-Java Valve Texture Format (.vtf) decoder supporting VTF 7.0 through 7.5.
 * Decodes all formats commonly used by Garry's Mod 2D Nextbots:
 * DXT1, DXT1_ONEBITALPHA, DXT3, DXT5, RGBA8888, ABGR8888, ARGB8888, BGRA8888,
 * BGRX8888, RGB888, BGR888, RGB565, BGR565, BGRA4444, BGRA5551, BGRX5551, I8, IA88.
 * Also supports multi-frame animated VTFs!
 */
public final class VtfDecoder {
	public static final int FMT_NONE = -1;
	public static final int FMT_RGBA8888 = 0;
	public static final int FMT_ABGR8888 = 1;
	public static final int FMT_RGB888 = 2;
	public static final int FMT_BGR888 = 3;
	public static final int FMT_RGB565 = 4;
	public static final int FMT_I8 = 5;
	public static final int FMT_IA88 = 6;
	public static final int FMT_P8 = 7;
	public static final int FMT_A8 = 8;
	public static final int FMT_RGB888_BLUESCREEN = 9;
	public static final int FMT_BGR888_BLUESCREEN = 10;
	public static final int FMT_ARGB8888 = 11;
	public static final int FMT_BGRA8888 = 12;
	public static final int FMT_DXT1 = 13;
	public static final int FMT_DXT3 = 14;
	public static final int FMT_DXT5 = 15;
	public static final int FMT_BGRX8888 = 16;
	public static final int FMT_BGR565 = 17;
	public static final int FMT_BGRX5551 = 18;
	public static final int FMT_BGRA4444 = 19;
	public static final int FMT_DXT1_ONEBITALPHA = 20;
	public static final int FMT_BGRA5551 = 21;

	private static final int FLAG_ENVMAP = 0x00004000;

	public record DecodedVtf(int width, int height, BufferedImage[] frames) {}

	private VtfDecoder() {}

	/**
	 * Decodes the highest-resolution mipmap (all frames up to maxFrames) from VTF bytes.
	 */
	public static DecodedVtf decode(byte[] data, int maxFrames) throws IOException {
		if (data == null || data.length < 64) {
			throw new IOException("VTF file too small");
		}
		if (data[0] != 'V' || data[1] != 'T' || data[2] != 'F' || data[3] != 0) {
			throw new IOException("Invalid VTF signature");
		}

		ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		int verMajor = bb.getInt(4);
		int verMinor = bb.getInt(8);
		int headerSize = bb.getInt(12);
		int width = bb.getShort(16) & 0xFFFF;
		int height = bb.getShort(18) & 0xFFFF;
		int flags = bb.getInt(20);
		int frames = Math.max(1, bb.getShort(24) & 0xFFFF);
		int highResFormat = bb.getInt(52);
		int mipmapCount = Math.max(1, bb.get(56) & 0xFF);
		int lowResFormat = bb.getInt(57);
		int lowResW = bb.get(61) & 0xFF;
		int lowResH = bb.get(62) & 0xFF;

		int depth = 1;
		if (verMajor == 7 && verMinor >= 2 && data.length >= 65) {
			depth = Math.max(1, bb.getShort(63) & 0xFFFF);
		}

		if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
			throw new IOException("Invalid VTF dimensions: " + width + "x" + height);
		}

		int faces = (flags & FLAG_ENVMAP) != 0 ? 6 : 1;
		int mip0FrameBytes = calcImageSize(width, height, highResFormat);
		if (mip0FrameBytes <= 0) {
			throw new IOException("Unsupported VTF image format: " + highResFormat);
		}

		// Locate high-res data offset (VTF 7.3+ uses resource directory; 7.0-7.2 uses headerSize + lowResSize)
		int highResStart = -1;
		if (verMajor == 7 && verMinor >= 3 && data.length >= 80) {
			int numResources = bb.getInt(68);
			if (numResources > 0 && numResources < 64 && 80 + numResources * 8 <= data.length) {
				for (int i = 0; i < numResources; i++) {
					int entryOff = 80 + i * 8;
					int t0 = data[entryOff] & 0xFF;
					int t1 = data[entryOff + 1] & 0xFF;
					int t2 = data[entryOff + 2] & 0xFF;
					int rsrcOffset = bb.getInt(entryOff + 4);
					if (t0 == 0x30 && t1 == 0x00 && t2 == 0x00) {
						highResStart = rsrcOffset;
						break;
					}
				}
			}
		}

		if (highResStart < 0) {
			int lowResBytes = (lowResFormat != FMT_NONE && lowResW > 0 && lowResH > 0)
				? Math.max(0, calcImageSize(lowResW, lowResH, lowResFormat))
				: 0;
			highResStart = headerSize + lowResBytes;
		}

		// In VTF, mipmaps are stored smallest -> largest; mipmap 0 (full res) is last!
		long smallerMipsBytes = 0;
		for (int m = mipmapCount - 1; m >= 1; m--) {
			int mw = Math.max(1, width >> m);
			int mh = Math.max(1, height >> m);
			int md = Math.max(1, depth >> m);
			smallerMipsBytes += (long) calcImageSize(mw, mh, highResFormat) * frames * faces * md;
		}

		long mip0StartLong = highResStart + smallerMipsBytes;
		long mip0TotalBytes = (long) mip0FrameBytes * frames * faces * depth;

		// Fallback: if calculated offset overshoots due to non-standard cubemap padding, align to end of file
		if (mip0StartLong + mip0FrameBytes > data.length) {
			long fromEnd = data.length - mip0TotalBytes;
			if (fromEnd >= headerSize && fromEnd + mip0FrameBytes <= data.length) {
				mip0StartLong = fromEnd;
			} else if (data.length - mip0FrameBytes >= headerSize) {
				mip0StartLong = data.length - mip0FrameBytes;
				frames = 1;
			} else {
				throw new IOException("VTF file truncated before full-resolution mipmap");
			}
		}

		int framesToDecode = Math.max(1, Math.min(frames, maxFrames));
		BufferedImage[] images = new BufferedImage[framesToDecode];
		long frameStride = (long) mip0FrameBytes * faces * depth;

		for (int f = 0; f < framesToDecode; f++) {
			int offset = (int) (mip0StartLong + f * frameStride);
			if (offset + mip0FrameBytes > data.length) {
				if (f == 0) throw new IOException("VTF mip0 frame out of bounds");
				BufferedImage[] trimmed = new BufferedImage[f];
				System.arraycopy(images, 0, trimmed, 0, f);
				images = trimmed;
				break;
			}
			images[f] = decodeFrame(data, offset, width, height, highResFormat);
		}

		return new DecodedVtf(width, height, images);
	}

	public static int calcImageSize(int width, int height, int format) {
		return switch (format) {
			case FMT_DXT1, FMT_DXT1_ONEBITALPHA -> {
				int bw = Math.max(1, (width + 3) / 4);
				int bh = Math.max(1, (height + 3) / 4);
				yield bw * bh * 8;
			}
			case FMT_DXT3, FMT_DXT5 -> {
				int bw = Math.max(1, (width + 3) / 4);
				int bh = Math.max(1, (height + 3) / 4);
				yield bw * bh * 16;
			}
			case FMT_RGBA8888, FMT_ABGR8888, FMT_ARGB8888, FMT_BGRA8888, FMT_BGRX8888 -> width * height * 4;
			case FMT_RGB888, FMT_BGR888, FMT_RGB888_BLUESCREEN, FMT_BGR888_BLUESCREEN -> width * height * 3;
			case FMT_RGB565, FMT_BGR565, FMT_IA88, FMT_BGRA4444, FMT_BGRA5551, FMT_BGRX5551 -> width * height * 2;
			case FMT_I8, FMT_A8 -> width * height;
			default -> -1;
		};
	}

	private static BufferedImage decodeFrame(byte[] data, int offset, int width, int height, int format) throws IOException {
		int[] argb = new int[width * height];
		switch (format) {
			case FMT_DXT1 -> decodeDxt1(data, offset, width, height, argb, false);
			case FMT_DXT1_ONEBITALPHA -> decodeDxt1(data, offset, width, height, argb, true);
			case FMT_DXT3 -> decodeDxt3(data, offset, width, height, argb);
			case FMT_DXT5 -> decodeDxt5(data, offset, width, height, argb);
			case FMT_RGBA8888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 4) {
					int r = data[p] & 0xFF, g = data[p + 1] & 0xFF, b = data[p + 2] & 0xFF, a = data[p + 3] & 0xFF;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_ABGR8888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 4) {
					int a = data[p] & 0xFF, b = data[p + 1] & 0xFF, g = data[p + 2] & 0xFF, r = data[p + 3] & 0xFF;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_ARGB8888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 4) {
					int a = data[p] & 0xFF, r = data[p + 1] & 0xFF, g = data[p + 2] & 0xFF, b = data[p + 3] & 0xFF;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGRA8888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 4) {
					int b = data[p] & 0xFF, g = data[p + 1] & 0xFF, r = data[p + 2] & 0xFF, a = data[p + 3] & 0xFF;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGRX8888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 4) {
					int b = data[p] & 0xFF, g = data[p + 1] & 0xFF, r = data[p + 2] & 0xFF;
					argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_RGB888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 3) {
					int r = data[p] & 0xFF, g = data[p + 1] & 0xFF, b = data[p + 2] & 0xFF;
					argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_RGB888_BLUESCREEN -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 3) {
					int r = data[p] & 0xFF, g = data[p + 1] & 0xFF, b = data[p + 2] & 0xFF;
					int a = (r == 0 && g == 0 && b == 255) ? 0 : 255;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGR888 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 3) {
					int b = data[p] & 0xFF, g = data[p + 1] & 0xFF, r = data[p + 2] & 0xFF;
					argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGR888_BLUESCREEN -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 3) {
					int b = data[p] & 0xFF, g = data[p + 1] & 0xFF, r = data[p + 2] & 0xFF;
					int a = (r == 0 && g == 0 && b == 255) ? 0 : 255;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_RGB565 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 2) {
					int v = (data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8);
					int r = ((v >> 11) & 0x1F) * 255 / 31;
					int g = ((v >> 5) & 0x3F) * 255 / 63;
					int b = (v & 0x1F) * 255 / 31;
					argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGR565 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 2) {
					int v = (data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8);
					int b = ((v >> 11) & 0x1F) * 255 / 31;
					int g = ((v >> 5) & 0x3F) * 255 / 63;
					int r = (v & 0x1F) * 255 / 31;
					argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGRA4444 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 2) {
					int v = (data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8);
					int b = (v & 0xF) * 17;
					int g = ((v >> 4) & 0xF) * 17;
					int r = ((v >> 8) & 0xF) * 17;
					int a = ((v >> 12) & 0xF) * 17;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_BGRA5551, FMT_BGRX5551 -> {
				boolean hasAlpha = format == FMT_BGRA5551;
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 2) {
					int v = (data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8);
					int b = (v & 0x1F) * 255 / 31;
					int g = ((v >> 5) & 0x1F) * 255 / 31;
					int r = ((v >> 10) & 0x1F) * 255 / 31;
					int a = (!hasAlpha || ((v >> 15) & 1) != 0) ? 255 : 0;
					argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
				}
			}
			case FMT_I8 -> {
				for (int i = 0; i < argb.length; i++) {
					int v = data[offset + i] & 0xFF;
					argb[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
				}
			}
			case FMT_IA88 -> {
				int p = offset;
				for (int i = 0; i < argb.length; i++, p += 2) {
					int v = data[p] & 0xFF;
					int a = data[p + 1] & 0xFF;
					argb[i] = (a << 24) | (v << 16) | (v << 8) | v;
				}
			}
			case FMT_A8 -> {
				for (int i = 0; i < argb.length; i++) {
					int a = data[offset + i] & 0xFF;
					argb[i] = (a << 24) | 0xFFFFFF;
				}
			}
			default -> throw new IOException("Unsupported VTF pixel format: " + format);
		}

		BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		img.setRGB(0, 0, width, height, argb, 0, width);
		return img;
	}

	private static void decodeDxt1(byte[] data, int offset, int width, int height, int[] out, boolean oneBitAlpha) {
		int bw = Math.max(1, (width + 3) / 4);
		int bh = Math.max(1, (height + 3) / 4);
		int p = offset;
		int[] colors = new int[4];

		for (int by = 0; by < bh; by++) {
			for (int bx = 0; bx < bw; bx++) {
				int c0 = (data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8);
				int c1 = (data[p + 2] & 0xFF) | ((data[p + 3] & 0xFF) << 8);
				int bits = (data[p + 4] & 0xFF) | ((data[p + 5] & 0xFF) << 8)
					| ((data[p + 6] & 0xFF) << 16) | ((data[p + 7] & 0xFF) << 24);
				p += 8;

				unpackRgb565Palette(c0, c1, colors, true, oneBitAlpha);

				for (int py = 0; py < 4; py++) {
					int y = by * 4 + py;
					if (y >= height) continue;
					for (int px = 0; px < 4; px++) {
						int x = bx * 4 + px;
						int idx = (bits >>> ((py * 4 + px) * 2)) & 0x3;
						if (x < width) {
							out[y * width + x] = colors[idx];
						}
					}
				}
			}
		}
	}

	private static void decodeDxt3(byte[] data, int offset, int width, int height, int[] out) {
		int bw = Math.max(1, (width + 3) / 4);
		int bh = Math.max(1, (height + 3) / 4);
		int p = offset;
		int[] colors = new int[4];

		for (int by = 0; by < bh; by++) {
			for (int bx = 0; bx < bw; bx++) {
				long alphaBits = 0L;
				for (int i = 0; i < 8; i++) {
					alphaBits |= (long) (data[p + i] & 0xFF) << (i * 8);
				}
				int c0 = (data[p + 8] & 0xFF) | ((data[p + 9] & 0xFF) << 8);
				int c1 = (data[p + 10] & 0xFF) | ((data[p + 11] & 0xFF) << 8);
				int bits = (data[p + 12] & 0xFF) | ((data[p + 13] & 0xFF) << 8)
					| ((data[p + 14] & 0xFF) << 16) | ((data[p + 15] & 0xFF) << 24);
				p += 16;

				unpackRgb565Palette(c0, c1, colors, false, false);

				for (int py = 0; py < 4; py++) {
					int y = by * 4 + py;
					if (y >= height) continue;
					for (int px = 0; px < 4; px++) {
						int x = bx * 4 + px;
						int pi = py * 4 + px;
						int a4 = (int) ((alphaBits >>> (pi * 4)) & 0xF);
						int a = a4 * 17;
						int idx = (bits >>> (pi * 2)) & 0x3;
						if (x < width) {
							out[y * width + x] = (a << 24) | (colors[idx] & 0x00FFFFFF);
						}
					}
				}
			}
		}
	}

	private static void decodeDxt5(byte[] data, int offset, int width, int height, int[] out) {
		int bw = Math.max(1, (width + 3) / 4);
		int bh = Math.max(1, (height + 3) / 4);
		int p = offset;
		int[] colors = new int[4];
		int[] alphas = new int[8];

		for (int by = 0; by < bh; by++) {
			for (int bx = 0; bx < bw; bx++) {
				int a0 = data[p] & 0xFF;
				int a1 = data[p + 1] & 0xFF;
				alphas[0] = a0;
				alphas[1] = a1;
				if (a0 > a1) {
					alphas[2] = (6 * a0 + 1 * a1) / 7;
					alphas[3] = (5 * a0 + 2 * a1) / 7;
					alphas[4] = (4 * a0 + 3 * a1) / 7;
					alphas[5] = (3 * a0 + 4 * a1) / 7;
					alphas[6] = (2 * a0 + 5 * a1) / 7;
					alphas[7] = (1 * a0 + 6 * a1) / 7;
				} else {
					alphas[2] = (4 * a0 + 1 * a1) / 5;
					alphas[3] = (3 * a0 + 2 * a1) / 5;
					alphas[4] = (2 * a0 + 3 * a1) / 5;
					alphas[5] = (1 * a0 + 4 * a1) / 5;
					alphas[6] = 0;
					alphas[7] = 255;
				}

				long alphaIdxBits = 0L;
				for (int i = 0; i < 6; i++) {
					alphaIdxBits |= (long) (data[p + 2 + i] & 0xFF) << (i * 8);
				}

				int c0 = (data[p + 8] & 0xFF) | ((data[p + 9] & 0xFF) << 8);
				int c1 = (data[p + 10] & 0xFF) | ((data[p + 11] & 0xFF) << 8);
				int bits = (data[p + 12] & 0xFF) | ((data[p + 13] & 0xFF) << 8)
					| ((data[p + 14] & 0xFF) << 16) | ((data[p + 15] & 0xFF) << 24);
				p += 16;

				unpackRgb565Palette(c0, c1, colors, false, false);

				for (int py = 0; py < 4; py++) {
					int y = by * 4 + py;
					if (y >= height) continue;
					for (int px = 0; px < 4; px++) {
						int x = bx * 4 + px;
						int pi = py * 4 + px;
						int aIdx = (int) ((alphaIdxBits >>> (pi * 3)) & 0x7);
						int a = alphas[aIdx];
						int cIdx = (bits >>> (pi * 2)) & 0x3;
						if (x < width) {
							out[y * width + x] = (a << 24) | (colors[cIdx] & 0x00FFFFFF);
						}
					}
				}
			}
		}
	}

	private static void unpackRgb565Palette(int c0, int c1, int[] colors, boolean dxt1Mode, boolean dxt1TransparentAlpha) {
		int r0 = ((c0 >> 11) & 0x1F) * 255 / 31;
		int g0 = ((c0 >> 5) & 0x3F) * 255 / 63;
		int b0 = (c0 & 0x1F) * 255 / 31;

		int r1 = ((c1 >> 11) & 0x1F) * 255 / 31;
		int g1 = ((c1 >> 5) & 0x3F) * 255 / 63;
		int b1 = (c1 & 0x1F) * 255 / 31;

		colors[0] = 0xFF000000 | (r0 << 16) | (g0 << 8) | b0;
		colors[1] = 0xFF000000 | (r1 << 16) | (g1 << 8) | b1;

		if (!dxt1Mode || c0 > c1) {
			colors[2] = 0xFF000000 | (((2 * r0 + r1) / 3) << 16) | (((2 * g0 + g1) / 3) << 8) | ((2 * b0 + b1) / 3);
			colors[3] = 0xFF000000 | (((r0 + 2 * r1) / 3) << 16) | (((g0 + 2 * g1) / 3) << 8) | ((b0 + 2 * b1) / 3);
		} else {
			colors[2] = 0xFF000000 | (((r0 + r1) / 2) << 16) | (((g0 + g1) / 2) << 8) | ((b0 + b1) / 2);
			colors[3] = dxt1TransparentAlpha ? 0x00000000 : 0xFF000000;
		}
	}
}
