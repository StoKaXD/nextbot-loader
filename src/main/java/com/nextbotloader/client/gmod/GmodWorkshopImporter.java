package com.nextbotloader.client.gmod;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.model.NextbotProfile;
import net.minecraft.client.resource.language.I18n;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Scans Garry's Mod Workshop directories (steamapps/workshop/content/4000, garrysmod/addons)
 * and standalone .gma files for 2D Sprite Nextbots (Sanic/Obunga-style billboards).
 *
 * Strictly EXCLUDES 3D-model Nextbots (DrGBase, VJ Base, custom .mdl characters without 2D DrawSprite).
 * Pure-Java extraction of .gma archives, .vtf textures (single-frame -> PNG, multi-frame -> animated GIF),
 * and chase audio (.mp3 / .wav / .ogg).
 */
public final class GmodWorkshopImporter {
	private static final int MAX_LUA_BYTES = 512 * 1024;
	private static final int MAX_VTF_BYTES = 32 * 1024 * 1024;
	private static final int MAX_AUDIO_BYTES = 24 * 1024 * 1024;
	private static final int MAX_VTF_ANIM_FRAMES = 48;

	private static final Pattern PAT_LOCAL_STR = Pattern.compile("(?m)(?:local\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*[\"']([^\"'\\r\\n]+)[\"']");
	private static final Pattern PAT_MATERIAL = Pattern.compile("Material\\s*\\(\\s*([^\\),\\r\\n]+)");
	private static final Pattern PAT_SOUND_STR = Pattern.compile("(?:Sound|CreateSound|EmitSound|PrecacheSound)\\s*\\([^\\r\\n)]*[\"']([^\"'\\r\\n]+\\.(?:mp3|wav|ogg))[\"']", Pattern.CASE_INSENSITIVE);
	private static final Pattern PAT_ANY_SOUND = Pattern.compile("[\"']([^\"'\\r\\n]{2,160}\\.(?:mp3|wav|ogg))[\"']", Pattern.CASE_INSENSITIVE);
	private static final Pattern PAT_PRINT_NAME = Pattern.compile("(?:ENT\\.PrintName|Name)\\s*=\\s*[\"']([^\"'\\r\\n]{1,64})[\"']");
	private static final Pattern PAT_LANG_ADD = Pattern.compile("language\\.Add\\s*\\(\\s*[\"'][^\"']+[\"']\\s*,\\s*[\"']([^\"'\\r\\n]{1,64})[\"']\\s*\\)");
	private static final Pattern PAT_BASE_ASSIGN = Pattern.compile("ENT\\.Base\\s*=\\s*[\"']([^\"'\\r\\n]+)[\"']", Pattern.CASE_INSENSITIVE);
	private static final Pattern PAT_VMT_BASETEXTURE = Pattern.compile("(?i)[\"']?\\$basetexture[\"']?\\s+[\"']?([^\"'\\s\\r\\n]+)[\"']?");
	private static final Pattern PAT_SPEED_CVAR = Pattern.compile("(?i)CreateConVar\\s*\\(\\s*[\"'][^\"']*speed[^\"']*[\"']\\s*,\\s*[\"']?(\\d{2,4})[\"']?");
	private static final Pattern PAT_VDF_PATH = Pattern.compile("\"path\"\\s+\"([^\"]+)\"");

	public static final class DiscoveredNextbot {
		public final String uniqueKey;        // deterministic ID slug for deduplication
		public final String displayName;
		public final String entityClass;
		public final String sourceLabel;      // e.g. "GMA • 2806535993" or "FOLDER • npc_obunga"
		public final Path sourcePath;         // .gma file or unpacked addon root dir
		public final boolean fromGma;
		public final String imageEntryPath;   // path inside addon (e.g. materials/npc_obunga/obunga.vtf)
		public final String soundEntryPath;   // path inside addon (e.g. sound/npc_obunga/panic.mp3) or ""
		public final float suggestedSpeed;
		public final String formatSummary;    // e.g. "VTF + MP3"
		public final BufferedImage thumbnail; // small decoded preview image (64x64..128x128)
		public boolean selected = true;
		public boolean alreadyImported = false;

		DiscoveredNextbot(
			String uniqueKey,
			String displayName,
			String entityClass,
			String sourceLabel,
			Path sourcePath,
			boolean fromGma,
			String imageEntryPath,
			String soundEntryPath,
			float suggestedSpeed,
			String formatSummary,
			BufferedImage thumbnail
		) {
			this.uniqueKey = uniqueKey;
			this.displayName = displayName;
			this.entityClass = entityClass;
			this.sourceLabel = sourceLabel;
			this.sourcePath = sourcePath;
			this.fromGma = fromGma;
			this.imageEntryPath = imageEntryPath;
			this.soundEntryPath = soundEntryPath;
			this.suggestedSpeed = suggestedSpeed;
			this.formatSummary = formatSummary;
			this.thumbnail = thumbnail;
		}
	}

	public static final class ScanResult {
		public final List<DiscoveredNextbot> found = new ArrayList<>();
		public int scannedSources = 0;
		public int skipped3dNextbots = 0;
		public int skippedOtherAddons = 0;
		public String error = null;
	}

	@FunctionalInterface
	public interface ProgressListener {
		void onProgress(int scanned, int total, int foundCount, int skipped3dCount);
	}

	/**
	 * Uniform abstraction over a packed .gma archive or an unpacked GMod addon directory.
	 */
	private interface AddonSource extends java.io.Closeable {
		String getAddonTitle();
		String getSourceLabel();
		Path getSourcePath();
		boolean isGma();
		List<String> listPaths();
		boolean exists(String normalizedPath);
		long getSize(String normalizedPath);
		byte[] readBytes(String normalizedPath, int maxBytes) throws IOException;
		default String readUtf8(String normalizedPath, int maxBytes) throws IOException {
			byte[] b = readBytes(normalizedPath, maxBytes);
			return b == null ? "" : new String(b, StandardCharsets.UTF_8);
		}
	}

	private static final class GmaAddonSource implements AddonSource {
		private final GmaReader reader;
		private final Map<String, GmaReader.Entry> map = new HashMap<>();
		private final List<String> paths = new ArrayList<>();

		GmaAddonSource(Path gmaFile) throws IOException {
			this.reader = GmaReader.open(gmaFile);
			for (GmaReader.Entry e : reader.getEntries()) {
				map.put(e.path, e);
				paths.add(e.path);
			}
		}

		@Override public String getAddonTitle() { return reader.getAddonName(); }
		@Override public String getSourceLabel() {
			Path parent = reader.getFilePath().getParent();
			String parentName = parent != null ? parent.getFileName().toString() : "";
			String fn = reader.getFilePath().getFileName().toString();
			return parentName.matches("\\d{6,12}") ? ("Workshop #" + parentName) : fn;
		}
		@Override public Path getSourcePath() { return reader.getFilePath(); }
		@Override public boolean isGma() { return true; }
		@Override public List<String> listPaths() { return paths; }
		@Override public boolean exists(String p) { return map.containsKey(norm(p)); }
		@Override public long getSize(String p) {
			GmaReader.Entry e = map.get(norm(p));
			return e != null ? e.size : 0L;
		}
		@Override public byte[] readBytes(String p, int maxBytes) throws IOException {
			return reader.readBytes(map.get(norm(p)), maxBytes);
		}
		@Override public void close() throws IOException { reader.close(); }
	}

	private static final class FolderAddonSource implements AddonSource {
		private final Path root;
		private final Map<String, Path> map = new HashMap<>();
		private final List<String> paths = new ArrayList<>();

		FolderAddonSource(Path root) throws IOException {
			this.root = root;
			try (Stream<Path> walk = Files.walk(root, 6)) {
				walk.filter(Files::isRegularFile).forEach(p -> {
					String rel = root.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
					map.put(rel, p);
					paths.add(rel);
				});
			}
		}

		@Override public String getAddonTitle() { return root.getFileName().toString(); }
		@Override public String getSourceLabel() { return "Folder • " + root.getFileName(); }
		@Override public Path getSourcePath() { return root; }
		@Override public boolean isGma() { return false; }
		@Override public List<String> listPaths() { return paths; }
		@Override public boolean exists(String p) { return map.containsKey(norm(p)); }
		@Override public long getSize(String p) {
			Path f = map.get(norm(p));
			if (f == null) return 0L;
			try { return Files.size(f); } catch (IOException e) { return 0L; }
		}
		@Override public byte[] readBytes(String p, int maxBytes) throws IOException {
			Path f = map.get(norm(p));
			if (f == null) return null;
			long sz = Files.size(f);
			if (sz <= maxBytes) return Files.readAllBytes(f);
			byte[] buf = new byte[maxBytes];
			try (var in = Files.newInputStream(f)) {
				int off = 0, r;
				while (off < maxBytes && (r = in.read(buf, off, maxBytes - off)) != -1) off += r;
			}
			return buf;
		}
		@Override public void close() {}
	}

	private GmodWorkshopImporter() {}

	/**
	 * Auto-detects existing Garry's Mod Steam Workshop (content/4000) and addons folders on the machine.
	 */
	public static List<Path> detectCommonGmodDirs() {
		Set<Path> candidates = new LinkedHashSet<>();

		// 1. Parse Steam libraryfolders.vdf to discover custom Steam libraries across drives
		List<Path> steamRoots = new ArrayList<>();
		for (String drive : new String[]{"C:", "D:", "E:", "F:", "G:"}) {
			steamRoots.add(Path.of(drive, "Program Files (x86)", "Steam"));
			steamRoots.add(Path.of(drive, "Program Files", "Steam"));
			steamRoots.add(Path.of(drive, "Steam"));
			steamRoots.add(Path.of(drive, "SteamLibrary"));
			steamRoots.add(Path.of(drive, "Games", "Steam"));
			steamRoots.add(Path.of(drive, "Games", "SteamLibrary"));
		}
		// Linux / macOS Steam defaults
		String home = System.getProperty("user.home", "");
		if (!home.isEmpty()) {
			steamRoots.add(Path.of(home, ".steam", "steam"));
			steamRoots.add(Path.of(home, ".local", "share", "Steam"));
			steamRoots.add(Path.of(home, "Library", "Application Support", "Steam"));
		}

		Set<Path> libraryRoots = new LinkedHashSet<>(steamRoots);
		for (Path sr : steamRoots) {
			Path vdf = sr.resolve("steamapps").resolve("libraryfolders.vdf");
			if (Files.isRegularFile(vdf)) {
				try {
					String content = Files.readString(vdf, StandardCharsets.UTF_8);
					Matcher m = PAT_VDF_PATH.matcher(content);
					while (m.find()) {
						String raw = m.group(1).replace("\\\\", "\\");
						libraryRoots.add(Path.of(raw));
					}
				} catch (Exception ignored) {}
			}
		}

		for (Path lib : libraryRoots) {
			Path workshop4000 = lib.resolve("steamapps").resolve("workshop").resolve("content").resolve("4000");
			if (Files.isDirectory(workshop4000)) {
				candidates.add(workshop4000.toAbsolutePath().normalize());
			}
			Path addonsDir = lib.resolve("steamapps").resolve("common").resolve("GarrysMod").resolve("garrysmod").resolve("addons");
			if (Files.isDirectory(addonsDir)) {
				candidates.add(addonsDir.toAbsolutePath().normalize());
			}
		}

		return new ArrayList<>(candidates);
	}

	/**
	 * Scans a directory (or single .gma file) for 2D Sprite Garry's Mod Nextbots.
	 */
	public static ScanResult scanPath(Path rootPath, ProgressListener listener) {
		ScanResult result = new ScanResult();
		if (rootPath == null || !Files.exists(rootPath)) {
			result.error = I18n.translate("error.nextbot_loader.gmod_path_not_found");
			return result;
		}

		List<Path> gmaFiles = new ArrayList<>();
		List<Path> addonFolders = new ArrayList<>();

		try {
			if (Files.isRegularFile(rootPath)) {
				if (GmaReader.isGmaFile(rootPath)) {
					gmaFiles.add(rootPath);
				} else {
					result.error = I18n.translate("error.nextbot_loader.gmod_not_gma");
					return result;
				}
			} else {
				// If the selected folder itself is an unpacked addon (contains lua/entities)
				if (Files.isDirectory(rootPath.resolve("lua").resolve("entities"))) {
					addonFolders.add(rootPath);
				} else {
					try (Stream<Path> walk = Files.walk(rootPath, 3, FileVisitOption.FOLLOW_LINKS)) {
						walk.forEach(p -> {
							try {
								if (Files.isRegularFile(p)) {
									String fn = p.getFileName().toString().toLowerCase(Locale.ROOT);
									if (fn.endsWith(".gma") || fn.endsWith(".bin")) {
										if (GmaReader.isGmaFile(p)) {
											gmaFiles.add(p);
										}
									}
								} else if (Files.isDirectory(p) && !p.equals(rootPath)) {
									if (Files.isDirectory(p.resolve("lua").resolve("entities"))) {
										addonFolders.add(p);
									}
								}
							} catch (Exception ignored) {}
						});
					}
				}
			}
		} catch (Exception e) {
			result.error = I18n.translate("error.nextbot_loader.gmod_read_dir", e.getMessage());
			return result;
		}

		int totalSources = gmaFiles.size() + addonFolders.size();
		if (totalSources == 0) {
			result.error = I18n.translate("error.nextbot_loader.gmod_no_addons");
			return result;
		}

		Set<String> existingIds = new LinkedHashSet<>();
		for (NextbotProfile p : NextbotConfigManager.getAllProfiles()) {
			existingIds.add(p.id);
		}

		int scanned = 0;
		for (Path gma : gmaFiles) {
			scanned++;
			result.scannedSources = scanned;
			try (AddonSource src = new GmaAddonSource(gma)) {
				inspectAddonSource(src, result, existingIds);
			} catch (Exception e) {
				NextbotLoaderMod.LOGGER.debug("Skipping unreadable GMA {}: {}", gma.getFileName(), e.getMessage());
			}
			if (listener != null) listener.onProgress(scanned, totalSources, result.found.size(), result.skipped3dNextbots);
		}

		for (Path folder : addonFolders) {
			scanned++;
			result.scannedSources = scanned;
			try (AddonSource src = new FolderAddonSource(folder)) {
				inspectAddonSource(src, result, existingIds);
			} catch (Exception e) {
				NextbotLoaderMod.LOGGER.debug("Skipping unreadable addon folder {}: {}", folder.getFileName(), e.getMessage());
			}
			if (listener != null) listener.onProgress(scanned, totalSources, result.found.size(), result.skipped3dNextbots);
		}

		result.found.sort(Comparator.comparing(d -> d.displayName.toLowerCase(Locale.ROOT)));
		return result;
	}

	/**
	 * Imports a discovered 2D GMod Nextbot permanently into config/nextbot_loader/media/ and config.json.
	 */
	public static NextbotProfile importNextbot(DiscoveredNextbot bot) throws IOException {
		try (AddonSource src = bot.fromGma ? new GmaAddonSource(bot.sourcePath) : new FolderAddonSource(bot.sourcePath)) {
			byte[] imgBytes = src.readBytes(bot.imageEntryPath, MAX_VTF_BYTES);
			if (imgBytes == null || imgBytes.length == 0) {
				throw new IOException(I18n.translate("error.nextbot_loader.gmod_read_tex", bot.imageEntryPath));
			}

			String slug = sanitizeSlug(bot.uniqueKey);
			Path mediaDir = NextbotConfigManager.getMediaDir();
			String storedMediaName;

			if (bot.imageEntryPath.endsWith(".vtf")) {
				VtfDecoder.DecodedVtf vtf = VtfDecoder.decode(imgBytes, MAX_VTF_ANIM_FRAMES);
				if (vtf.frames().length > 1) {
					storedMediaName = "gmod_" + slug + ".gif";
					writeAnimatedGif(vtf.frames(), 80, mediaDir.resolve(storedMediaName));
				} else {
					storedMediaName = "gmod_" + slug + ".png";
					ImageIO.write(vtf.frames()[0], "png", mediaDir.resolve(storedMediaName).toFile());
				}
			} else {
				String ext = getExtension(bot.imageEntryPath);
				if (ext.isEmpty()) ext = ".png";
				storedMediaName = "gmod_" + slug + ext;
				Files.write(mediaDir.resolve(storedMediaName), imgBytes);
			}

			String storedSoundName = "";
			if (bot.soundEntryPath != null && !bot.soundEntryPath.isBlank() && src.exists(bot.soundEntryPath)) {
				byte[] sndBytes = src.readBytes(bot.soundEntryPath, MAX_AUDIO_BYTES);
				if (sndBytes != null && sndBytes.length > 0) {
					String ext = getExtension(bot.soundEntryPath);
					if (ext.isEmpty()) ext = ".mp3";
					storedSoundName = "gmod_snd_" + slug + ext;
					Files.write(mediaDir.resolve(storedSoundName), sndBytes);
				}
			}

			NextbotProfile profile = new NextbotProfile();
			profile.id = "gmod_" + slug;
			profile.displayName = bot.displayName;
			profile.subtitle = "GMod Workshop • " + bot.sourceLabel;
			profile.builtin = false;
			profile.mediaPath = storedMediaName;
			profile.soundPath = storedSoundName;
			profile.speed = bot.suggestedSpeed;
			profile.jumpStrength = 0.74f;
			profile.width = 2.0f;
			profile.height = 2.65f;
			profile.soundVolume = 1.0f;
			profile.soundRange = 48.0f;
			profile.instantKill = true;
			profile.killRadius = 1.70f;
			profile.accentColor = 0xFF1F9CF0; // Garry's Mod Blue!

			NextbotConfigManager.addCustomProfile(profile);
			bot.alreadyImported = true;
			return profile;
		}
	}

	private static void inspectAddonSource(AddonSource src, ScanResult result, Set<String> existingIds) throws IOException {
		// Group lua/entities/* files by logical entity class name
		Map<String, List<String>> entityLuaGroups = new LinkedHashMap<>();
		boolean addonHasCustomModels = false;

		for (String p : src.listPaths()) {
			if (p.startsWith("models/") && p.endsWith(".mdl")) {
				addonHasCustomModels = true;
			}
			if (!p.startsWith("lua/entities/") || !p.endsWith(".lua")) continue;
			String rest = p.substring("lua/entities/".length());
			int slash = rest.indexOf('/');
			String className = (slash >= 0)
				? rest.substring(0, slash)
				: rest.substring(0, rest.length() - ".lua".length());
			if (className.isEmpty()) continue;
			entityLuaGroups.computeIfAbsent(className, k -> new ArrayList<>()).add(p);
		}

		if (entityLuaGroups.isEmpty()) {
			result.skippedOtherAddons++;
			return;
		}

		boolean anyNextbotInAddon = false;
		for (Map.Entry<String, List<String>> group : entityLuaGroups.entrySet()) {
			String entityClass = group.getKey();
			StringBuilder luaBuf = new StringBuilder();
			for (String luaPath : group.getValue()) {
				luaBuf.append('\n').append(src.readUtf8(luaPath, MAX_LUA_BYTES));
			}
			String lua = luaBuf.toString();
			String luaLower = lua.toLowerCase(Locale.ROOT);

			// 1. Check if this entity is a Nextbot at all
			boolean looksLikeNextbot = luaLower.contains("base_nextbot")
				|| luaLower.contains("type = \"nextbot\"")
				|| luaLower.contains("type = 'nextbot'")
				|| luaLower.contains("type=\"nextbot\"")
				|| luaLower.contains("nextbot")
				|| (luaLower.contains("drawsprite") && (luaLower.contains("chase") || luaLower.contains("panic") || entityClass.startsWith("npc_")));

			if (!looksLikeNextbot) continue;
			anyNextbotInAddon = true;

			// 2. STRICT 3D-MODEL NEXTBOT REJECTION ("только без поддержки некстботов с 3д моделями")
			boolean uses3dFramework = is3dModelFramework(luaLower);
			boolean draws2dSprite = luaLower.contains("render.drawsprite")
				|| luaLower.contains("render.drawquadeasy")
				|| luaLower.contains("drawsprite(")
				|| luaLower.contains("sprite_size");

			if (uses3dFramework) {
				result.skipped3dNextbots++;
				continue;
			}
			if (addonHasCustomModels && !draws2dSprite) {
				// Custom .mdl files inside addon without explicit 2D sprite rendering -> 3D model nextbot!
				result.skipped3dNextbots++;
				continue;
			}
			if (!draws2dSprite) {
				// No 2D billboard draw call -> likely 3D model / standard model-based nextbot!
				result.skipped3dNextbots++;
				continue;
			}

			// 3. Resolve 2D sprite texture (.vtf / .png / .jpg) — NEVER allow materials/models/*
			Map<String, String> luaVars = parseSimpleStringVars(lua);
			String spritePath = resolveSpriteTexture(src, entityClass, lua, luaVars);
			if (spritePath == null || spritePath.startsWith("materials/models/")) {
				result.skipped3dNextbots++;
				continue;
			}

			// 4. Decode quick thumbnail to verify the texture is valid & readable
			BufferedImage thumb = decodeThumbnail(src, spritePath);
			if (thumb == null) {
				result.skippedOtherAddons++;
				continue;
			}

			// 5. Resolve chase/loop audio (.mp3 / .wav / .ogg)
			String soundPath = resolveChaseSound(src, entityClass, lua, luaVars);

			// 6. Extract clean display name & speed
			String name = extractDisplayName(entityClass, lua, src.getAddonTitle(), entityLuaGroups.size() == 1);
			float speed = extractSuggestedSpeed(lua);

			String imgExt = getExtension(spritePath).replace(".", "").toUpperCase(Locale.ROOT);
			String sndExt = (soundPath != null && !soundPath.isEmpty())
				? getExtension(soundPath).replace(".", "").toUpperCase(Locale.ROOT)
				: "NO AUDIO";
			String fmt = imgExt + " + " + sndExt;

			String key = sanitizeSlug(entityClass + "_" + Math.abs(src.getSourcePath().getFileName().toString().hashCode() % 10000));
			DiscoveredNextbot discovered = new DiscoveredNextbot(
				key,
				name,
				entityClass,
				src.getSourceLabel(),
				src.getSourcePath(),
				src.isGma(),
				spritePath,
				soundPath != null ? soundPath : "",
				speed,
				fmt,
				thumb
			);
			discovered.alreadyImported = existingIds.contains("gmod_" + key);
			result.found.add(discovered);
		}

		if (!anyNextbotInAddon) {
			result.skippedOtherAddons++;
		}
	}

	private static boolean is3dModelFramework(String luaLower) {
		Matcher m = PAT_BASE_ASSIGN.matcher(luaLower);
		while (m.find()) {
			String base = m.group(1).toLowerCase(Locale.ROOT);
			if (base.contains("drgbase") || base.contains("vj_") || base.contains("npc_vj")
				|| base.contains("base_ai") || base.contains("base_npc")
				|| base.contains("zeta") || base.contains("lambda")) {
				return true;
			}
		}
		return luaLower.contains("drgbase_nextbot")
			|| luaLower.contains("drg.addnextbot")
			|| luaLower.contains("npc_vj_creature_base")
			|| luaLower.contains("npc_vj_human_base")
			|| luaLower.contains("ent.models = {");
	}

	private static Map<String, String> parseSimpleStringVars(String lua) {
		Map<String, String> vars = new HashMap<>();
		Matcher m = PAT_LOCAL_STR.matcher(lua);
		while (m.find()) {
			vars.putIfAbsent(m.group(1), m.group(2));
		}
		return vars;
	}

	/**
	 * Evaluates simple Lua string expressions like:
	 *   "npc_obunga/obunga"
	 *   NPCName .. "/obunga"
	 *   "npc_sanic/" .. name .. ".png"
	 */
	private static String evalSimpleLuaStringExpr(String expr, Map<String, String> vars) {
		if (expr == null) return null;
		String trimmed = expr.trim();
		// Stop before trailing ')' or ',' if present
		int close = trimmed.indexOf(')');
		if (close >= 0) trimmed = trimmed.substring(0, close).trim();
		String[] parts = trimmed.split("\\.\\.");
		StringBuilder sb = new StringBuilder();
		for (String part : parts) {
			String p = part.trim();
			if ((p.startsWith("\"") && p.endsWith("\"") && p.length() >= 2)
				|| (p.startsWith("'") && p.endsWith("'") && p.length() >= 2)) {
				sb.append(p, 1, p.length() - 1);
			} else if (vars.containsKey(p)) {
				sb.append(vars.get(p));
			} else {
				return null;
			}
		}
		return sb.length() > 0 ? sb.toString() : null;
	}

	private static String resolveSpriteTexture(AddonSource src, String entityClass, String lua, Map<String, String> vars) throws IOException {
		// Priority 1: Material(...) calls in Lua (skip killicons if a real sprite exists)
		List<String> matCandidates = new ArrayList<>();
		Matcher m = PAT_MATERIAL.matcher(lua);
		while (m.find()) {
			String val = evalSimpleLuaStringExpr(m.group(1), vars);
			if (val != null && !val.isBlank()) {
				matCandidates.add(norm(val));
			}
		}

		// Try non-killicon material references first
		for (boolean allowKillicon : new boolean[]{false, true}) {
			for (String rawMat : matCandidates) {
				if (!allowKillicon && rawMat.contains("killicon")) continue;
				String resolved = resolveMaterialPathToTexture(src, rawMat);
				if (resolved != null && !resolved.startsWith("materials/models/")) {
					return resolved;
				}
			}
		}

		// Priority 2: Fallback search inside materials/ (excluding materials/models/, killicons, tiny HUD icons)
		String clsLower = entityClass.toLowerCase(Locale.ROOT);
		String shortCls = clsLower.startsWith("npc_") ? clsLower.substring(4) : clsLower;
		String bestPath = null;
		int bestScore = Integer.MIN_VALUE;

		for (String p : src.listPaths()) {
			if (!p.startsWith("materials/")) continue;
			if (p.startsWith("materials/models/")) continue; // STRICT: reject 3D model textures!
			if (!(p.endsWith(".vtf") || p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg"))) continue;

			int score = 0;
			if (p.contains(clsLower)) score += 60;
			else if (!shortCls.isEmpty() && p.contains(shortCls)) score += 35;
			if (p.endsWith(".vtf")) score += 20;
			if (p.endsWith(".png")) score += 15;
			if (p.contains("killicon")) score -= 80;
			if (p.contains("materials/entities/")) score -= 25; // spawnmenu icon is fallback, main sprite preferred
			if (p.contains("vgui/")) score -= 30;
			// Prefer larger higher-res sprite textures
			long sz = src.getSize(p);
			if (sz > 8192) score += 10;

			if (score > bestScore) {
				bestScore = score;
				bestPath = p;
			}
		}

		return bestPath;
	}

	private static String resolveMaterialPathToTexture(AddonSource src, String rawMat) throws IOException {
		String p = rawMat.startsWith("materials/") ? rawMat : ("materials/" + rawMat);
		// Exact match if extension already included (.png/.jpg/.vtf)
		if ((p.endsWith(".vtf") || p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg")) && src.exists(p)) {
			return p;
		}
		// Check .vmt first to read $basetexture
		String vmtPath = p.endsWith(".vmt") ? p : (p + ".vmt");
		if (src.exists(vmtPath)) {
			String vmt = src.readUtf8(vmtPath, 32768);
			Matcher bm = PAT_VMT_BASETEXTURE.matcher(vmt);
			if (bm.find()) {
				String baseTex = norm(bm.group(1));
				String full = baseTex.startsWith("materials/") ? baseTex : ("materials/" + baseTex);
				if (src.exists(full)) return full;
				if (src.exists(full + ".vtf")) return full + ".vtf";
				if (src.exists(full + ".png")) return full + ".png";
			}
		}
		// Direct extension guesses
		String base = stripExt(p);
		for (String ext : new String[]{".vtf", ".png", ".jpg", ".jpeg"}) {
			if (src.exists(base + ext)) return base + ext;
		}
		return null;
	}

	private static String resolveChaseSound(AddonSource src, String entityClass, String lua, Map<String, String> vars) {
		Set<String> luaReferenced = new LinkedHashSet<>();
		for (Pattern pat : new Pattern[]{PAT_SOUND_STR, PAT_ANY_SOUND}) {
			Matcher m = pat.matcher(lua);
			while (m.find()) {
				String s = norm(m.group(1));
				String full = s.startsWith("sound/") ? s : ("sound/" + s);
				if (src.exists(full)) {
					luaReferenced.add(full);
				}
			}
		}

		String clsLower = entityClass.toLowerCase(Locale.ROOT);
		String shortCls = clsLower.startsWith("npc_") ? clsLower.substring(4) : clsLower;

		// Score both Lua-referenced and all sound/ files in addon
		List<String> candidates = new ArrayList<>();
		for (String p : src.listPaths()) {
			if (!p.startsWith("sound/")) continue;
			if (p.endsWith(".mp3") || p.endsWith(".wav") || p.endsWith(".ogg")) {
				candidates.add(p);
			}
		}
		if (candidates.isEmpty()) return "";

		String best = null;
		int bestScore = Integer.MIN_VALUE;
		for (String p : candidates) {
			int score = 0;
			if (luaReferenced.contains(p)) score += 50;
			if (p.contains(clsLower)) score += 45;
			else if (!shortCls.isEmpty() && p.contains(shortCls)) score += 25;

			String fn = p.substring(p.lastIndexOf('/') + 1);
			if (fn.contains("panic") || fn.contains("chase") || fn.contains("music") || fn.contains("loop")
				|| fn.contains("theme") || fn.contains("song") || fn.contains("ambient") || fn.contains("run")) {
				score += 55;
			}
			if (fn.contains("jump") || fn.contains("spring") || fn.contains("boing") || fn.contains("step")) {
				score -= 60;
			}
			if (fn.contains("kill") || fn.contains("death") || fn.contains("hit") || fn.contains("hurt")) {
				score -= 40;
			}
			// Prefer longer tracks (larger file size) over 0.3s SFX blips
			long sz = src.getSize(p);
			if (sz > 60_000) score += 25;
			else if (sz > 20_000) score += 10;

			if (score > bestScore) {
				bestScore = score;
				best = p;
			}
		}
		return best != null ? best : "";
	}

	private static BufferedImage decodeThumbnail(AddonSource src, String spritePath) {
		try {
			byte[] bytes = src.readBytes(spritePath, MAX_VTF_BYTES);
			if (bytes == null || bytes.length == 0) return null;
			BufferedImage full;
			if (spritePath.endsWith(".vtf")) {
				VtfDecoder.DecodedVtf vtf = VtfDecoder.decode(bytes, 1);
				full = vtf.frames()[0];
			} else {
				full = ImageIO.read(new ByteArrayInputStream(bytes));
			}
			if (full == null) return null;
			int maxDim = 96;
			double scale = Math.min(1.0, Math.min((double) maxDim / full.getWidth(), (double) maxDim / full.getHeight()));
			int w = Math.max(1, (int) Math.round(full.getWidth() * scale));
			int h = Math.max(1, (int) Math.round(full.getHeight() * scale));
			BufferedImage thumb = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			Graphics2D g = thumb.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			g.drawImage(full, 0, 0, w, h, null);
			g.dispose();
			return thumb;
		} catch (Exception e) {
			NextbotLoaderMod.LOGGER.debug("Could not decode GMod sprite {}: {}", spritePath, e.getMessage());
			return null;
		}
	}

	private static String extractDisplayName(String entityClass, String lua, String addonTitle, boolean singleEntityAddon) {
		Matcher pm = PAT_PRINT_NAME.matcher(lua);
		if (pm.find()) {
			String n = pm.group(1).trim();
			if (!n.isEmpty() && !n.equalsIgnoreCase("nextbot") && !n.equalsIgnoreCase("sanic")) {
				return n;
			}
		}
		Matcher lm = PAT_LANG_ADD.matcher(lua);
		if (lm.find()) {
			String n = lm.group(1).trim();
			if (!n.isEmpty()) return n;
		}
		if (singleEntityAddon && addonTitle != null && !addonTitle.isBlank()) {
			String cleaned = addonTitle.replaceAll("(?i)\\[?nextbot\\]?", "").trim();
			if (!cleaned.isEmpty()) return cleaned.length() > 36 ? cleaned.substring(0, 36) : cleaned;
		}
		// Humanize entity class (e.g. npc_obunga -> Obunga)
		String base = entityClass.replaceFirst("(?i)^npc_", "").replace('_', ' ').trim();
		if (base.isEmpty()) return entityClass;
		return Character.toUpperCase(base.charAt(0)) + base.substring(1);
	}

	private static float extractSuggestedSpeed(String lua) {
		Matcher m = PAT_SPEED_CVAR.matcher(lua);
		if (m.find()) {
			try {
				int gmodUnits = Integer.parseInt(m.group(1));
				// Map GMod units/sec (300..900) to our Minecraft speed scale (0.48..0.92)
				float norm = Math.max(0f, Math.min(1f, (gmodUnits - 250f) / 700f));
				return 0.48f + norm * 0.44f;
			} catch (NumberFormatException ignored) {}
		}
		return 0.66f;
	}

	/**
	 * Writes a multi-frame VTF into a looping animated GIF using JDK's built-in GIF ImageWriter.
	 */
	private static void writeAnimatedGif(BufferedImage[] frames, int delayMs, Path outFile) throws IOException {
		ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
		ImageWriteParam param = writer.getDefaultWriteParam();
		try (ImageOutputStream ios = ImageIO.createImageOutputStream(outFile.toFile())) {
			writer.setOutput(ios);
			writer.prepareWriteSequence(null);
			int delayCs = Math.max(2, delayMs / 10);

			for (int i = 0; i < frames.length; i++) {
				BufferedImage frame = frames[i];
				IIOMetadata meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_ARGB), param);
				String formatName = meta.getNativeMetadataFormatName();
				IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree(formatName);

				IIOMetadataNode gce = getOrCreateNode(root, "GraphicControlExtension");
				gce.setAttribute("disposalMethod", "restoreToBackgroundColor");
				gce.setAttribute("userInputFlag", "FALSE");
				gce.setAttribute("transparentColorFlag", "FALSE");
				gce.setAttribute("delayTime", Integer.toString(delayCs));
				gce.setAttribute("transparentColorIndex", "0");

				if (i == 0) {
					IIOMetadataNode appExts = getOrCreateNode(root, "ApplicationExtensions");
					IIOMetadataNode appExt = new IIOMetadataNode("ApplicationExtension");
					appExt.setAttribute("applicationID", "NETSCAPE");
					appExt.setAttribute("authenticationCode", "2.0");
					appExt.setUserObject(new byte[]{0x1, 0x0, 0x0}); // loop forever
					appExts.appendChild(appExt);
				}

				meta.setFromTree(formatName, root);
				writer.writeToSequence(new IIOImage(frame, null, meta), param);
			}
			writer.endWriteSequence();
		} finally {
			writer.dispose();
		}
	}

	private static IIOMetadataNode getOrCreateNode(IIOMetadataNode root, String name) {
		for (int i = 0; i < root.getLength(); i++) {
			if (root.item(i).getNodeName().equalsIgnoreCase(name)) {
				return (IIOMetadataNode) root.item(i);
			}
		}
		IIOMetadataNode node = new IIOMetadataNode(name);
		root.appendChild(node);
		return node;
	}

	private static String norm(String s) {
		if (s == null) return "";
		String out = s.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
		while (out.startsWith("/")) out = out.substring(1);
		return out;
	}

	private static String getExtension(String path) {
		if (path == null) return "";
		int dot = path.lastIndexOf('.');
		int slash = path.lastIndexOf('/');
		return (dot > slash && dot >= 0) ? path.substring(dot).toLowerCase(Locale.ROOT) : "";
	}

	private static String stripExt(String path) {
		int dot = path.lastIndexOf('.');
		int slash = path.lastIndexOf('/');
		return (dot > slash && dot >= 0) ? path.substring(0, dot) : path;
	}

	private static String sanitizeSlug(String raw) {
		String s = (raw == null ? "bot" : raw).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
		if (s.isEmpty()) s = "bot";
		return s.length() > 32 ? s.substring(0, 32) : s;
	}
}
