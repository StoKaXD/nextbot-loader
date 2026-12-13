package com.nextbotloader.client.gmod;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java reader for Garry's Mod Addon (.gma / GMAD) binary archives.
 * Indexes all file entries in milliseconds without loading the full archive into RAM,
 * then extracts only requested entries on demand.
 */
public final class GmaReader implements AutoCloseable {
	public static final class Entry {
		public final String path;       // normalized lowercase forward-slash path
		public final String rawPath;    // original path inside archive
		public final long offset;       // absolute byte offset inside .gma file
		public final long size;

		Entry(String rawPath, long offset, long size) {
			this.rawPath = rawPath;
			this.path = rawPath.replace('\\', '/').toLowerCase(Locale.ROOT);
			this.offset = offset;
			this.size = size;
		}
	}

	private final Path filePath;
	private final RandomAccessFile raf;
	private final String addonName;
	private final String addonDescription;
	private final String addonAuthor;
	private final List<Entry> entries;

	private GmaReader(
		Path filePath,
		RandomAccessFile raf,
		String addonName,
		String addonDescription,
		String addonAuthor,
		List<Entry> entries
	) {
		this.filePath = filePath;
		this.raf = raf;
		this.addonName = addonName;
		this.addonDescription = addonDescription;
		this.addonAuthor = addonAuthor;
		this.entries = Collections.unmodifiableList(entries);
	}

	/**
	 * Quick check whether a file starts with the 4-byte "GMAD" magic header.
	 */
	public static boolean isGmaFile(Path path) {
		try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
			if (f.length() < 32) return false;
			byte[] magic = new byte[4];
			f.readFully(magic);
			return magic[0] == 'G' && magic[1] == 'M' && magic[2] == 'A' && magic[3] == 'D';
		} catch (IOException e) {
			return false;
		}
	}

	public static GmaReader open(Path path) throws IOException {
		RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r");
		try {
			byte[] magic = new byte[4];
			raf.readFully(magic);
			if (magic[0] != 'G' || magic[1] != 'M' || magic[2] != 'A' || magic[3] != 'D') {
				throw new IOException("Not a valid GMAD archive: " + path.getFileName());
			}

			int version = raf.readUnsignedByte();
			if (version < 1 || version > 10) {
				throw new IOException("Unsupported GMAD version: " + version);
			}

			// SteamID (uint64 LE) + Timestamp (uint64 LE)
			raf.skipBytes(16);

			// Required content strings (terminated by empty string) for version > 1
			if (version > 1) {
				while (true) {
					String req = readNullString(raf, 4096);
					if (req.isEmpty()) break;
				}
			}

			String name = readNullString(raf, 4096);
			String desc = readNullString(raf, 65536);
			String author = readNullString(raf, 4096);
			// Addon version (int32 LE)
			raf.skipBytes(4);

			// Read directory entries (sizes & paths first; offsets computed after directory ends)
			record RawEntry(String path, long size) {}
			List<RawEntry> rawEntries = new ArrayList<>();
			while (raf.getFilePointer() + 4 <= raf.length()) {
				int fileNum = readIntLE(raf);
				if (fileNum == 0) break;
				String entryPath = readNullString(raf, 4096);
				long size = readLongLE(raf);
				// CRC32 (uint32 LE)
				raf.skipBytes(4);
				if (size < 0 || size > 512L * 1024L * 1024L) {
					throw new IOException("Corrupt GMA entry size: " + size);
				}
				rawEntries.add(new RawEntry(entryPath, size));
			}

			long dataCursor = raf.getFilePointer();
			long fileLen = raf.length();
			List<Entry> indexed = new ArrayList<>(rawEntries.size());
			for (RawEntry re : rawEntries) {
				if (dataCursor + re.size > fileLen) break;
				indexed.add(new Entry(re.path, dataCursor, re.size));
				dataCursor += re.size;
			}

			return new GmaReader(path, raf, name, desc, author, indexed);
		} catch (IOException | RuntimeException e) {
			try { raf.close(); } catch (IOException ignored) {}
			throw e;
		}
	}

	public Path getFilePath() { return filePath; }
	public String getAddonName() { return addonName; }
	public String getAddonDescription() { return addonDescription; }
	public String getAddonAuthor() { return addonAuthor; }
	public List<Entry> getEntries() { return entries; }

	public Entry findEntry(String normalizedPath) {
		String target = normalizedPath.replace('\\', '/').toLowerCase(Locale.ROOT);
		while (target.startsWith("/")) target = target.substring(1);
		for (Entry e : entries) {
			if (e.path.equals(target)) return e;
		}
		return null;
	}

	public byte[] readBytes(Entry entry, int maxBytes) throws IOException {
		if (entry == null) return null;
		int len = (int) Math.min(entry.size, maxBytes);
		byte[] buf = new byte[len];
		synchronized (raf) {
			raf.seek(entry.offset);
			raf.readFully(buf);
		}
		return buf;
	}

	public String readUtf8(Entry entry, int maxBytes) throws IOException {
		byte[] bytes = readBytes(entry, maxBytes);
		return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
	}

	@Override
	public void close() throws IOException {
		raf.close();
	}

	private static String readNullString(RandomAccessFile raf, int maxLen) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(64);
		for (int i = 0; i < maxLen; i++) {
			int b = raf.read();
			if (b <= 0) break;
			out.write(b);
		}
		return out.toString(StandardCharsets.UTF_8);
	}

	private static int readIntLE(RandomAccessFile raf) throws IOException {
		int b0 = raf.readUnsignedByte();
		int b1 = raf.readUnsignedByte();
		int b2 = raf.readUnsignedByte();
		int b3 = raf.readUnsignedByte();
		return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
	}

	private static long readLongLE(RandomAccessFile raf) throws IOException {
		long lo = readIntLE(raf) & 0xFFFFFFFFL;
		long hi = readIntLE(raf) & 0xFFFFFFFFL;
		return lo | (hi << 32);
	}
}
