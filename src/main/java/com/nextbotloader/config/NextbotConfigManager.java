package com.nextbotloader.config;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.model.NextbotProfile;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Language;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Manages persistent JSON config and local media storage for built-in, GMod, and custom Nextbots.
 */
public final class NextbotConfigManager {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path CONFIG_DIR = FabricLoader.getInstance().getConfigDir().resolve("nextbot_loader");
	private static final Path MEDIA_DIR = CONFIG_DIR.resolve("media");
	private static final Path CONFIG_FILE = CONFIG_DIR.resolve("config.json");

	private static ConfigData data = new ConfigData();
	private static boolean loaded = false;

	private static class ConfigData {
		ModSettings settings = new ModSettings();
		NextbotProfile builtinObungaOverride = null;
		List<NextbotProfile> customNextbots = new ArrayList<>();
	}

	private NextbotConfigManager() {}

	public static synchronized void ensureLoaded() {
		if (loaded) return;
		loaded = true;
		try {
			Files.createDirectories(MEDIA_DIR);
		} catch (IOException e) {
			NextbotLoaderMod.LOGGER.error("Failed to create media dir", e);
		}

		if (Files.exists(CONFIG_FILE)) {
			try {
				String json = Files.readString(CONFIG_FILE, StandardCharsets.UTF_8);
				ConfigData parsed = GSON.fromJson(json, ConfigData.class);
				if (parsed != null) {
					if (parsed.settings == null) parsed.settings = new ModSettings();
					if (parsed.customNextbots == null) parsed.customNextbots = new ArrayList<>();
					data = parsed;
				}
			} catch (Exception e) {
				NextbotLoaderMod.LOGGER.error("Failed to read nextbot_loader config.json, resetting defaults", e);
				data = new ConfigData();
			}
		} else {
			save();
		}
	}

	public static synchronized void save() {
		try {
			Files.createDirectories(MEDIA_DIR);
			Files.writeString(CONFIG_FILE, GSON.toJson(data), StandardCharsets.UTF_8);
		} catch (IOException e) {
			NextbotLoaderMod.LOGGER.error("Failed to save config.json", e);
		}
	}

	public static Path getConfigDir() {
		ensureLoaded();
		return CONFIG_DIR;
	}

	public static Path getMediaDir() {
		ensureLoaded();
		return MEDIA_DIR;
	}

	public static ModSettings getSettings() {
		ensureLoaded();
		return data.settings;
	}

	public static synchronized NextbotProfile getObungaProfile() {
		ensureLoaded();
		if (data.builtinObungaOverride != null) {
			NextbotProfile p = data.builtinObungaOverride.copy();
			p.id = NextbotProfile.BUILTIN_OBUNGA_ID;
			p.builtin = true;
			return p;
		}
		return NextbotProfile.createObunga();
	}

	public static synchronized List<NextbotProfile> getAllProfiles() {
		ensureLoaded();
		List<NextbotProfile> all = new ArrayList<>();
		all.add(getObungaProfile());
		all.addAll(data.customNextbots);
		// Favorites pinned at the very top (stable order preserved within each group)
		List<NextbotProfile> sorted = new ArrayList<>(all.size());
		for (NextbotProfile p : all) {
			if (p.favorite) sorted.add(p);
		}
		for (NextbotProfile p : all) {
			if (!p.favorite) sorted.add(p);
		}
		return Collections.unmodifiableList(sorted);
	}

	public static synchronized boolean toggleFavorite(String id) {
		ensureLoaded();
		if (id == null) return false;
		if (NextbotProfile.BUILTIN_OBUNGA_ID.equals(id)) {
			NextbotProfile ob = getObungaProfile();
			ob.favorite = !ob.favorite;
			data.builtinObungaOverride = ob;
			save();
			return ob.favorite;
		}
		for (NextbotProfile p : data.customNextbots) {
			if (p.id.equals(id)) {
				p.favorite = !p.favorite;
				save();
				return p.favorite;
			}
		}
		return false;
	}

	public static synchronized List<NextbotProfile> getCustomProfiles() {
		ensureLoaded();
		return new ArrayList<>(data.customNextbots);
	}

	public static synchronized Optional<NextbotProfile> findById(String id) {
		if (id == null) return Optional.empty();
		for (NextbotProfile p : getAllProfiles()) {
			if (p.id.equals(id)) return Optional.of(p);
		}
		return Optional.empty();
	}

	public static synchronized void addCustomProfile(NextbotProfile profile) {
		ensureLoaded();
		if (NextbotProfile.BUILTIN_OBUNGA_ID.equals(profile.id)) {
			NextbotProfile ov = profile.copy();
			ov.id = NextbotProfile.BUILTIN_OBUNGA_ID;
			ov.builtin = true;
			data.builtinObungaOverride = ov;
			save();
			return;
		}
		profile.builtin = false;
		if (profile.id == null || profile.id.isBlank()) {
			profile.id = NextbotProfile.makeCustomId(profile.displayName);
		}
		// Replace in-place if editing an existing profile to preserve order
		int existingIdx = -1;
		for (int i = 0; i < data.customNextbots.size(); i++) {
			if (data.customNextbots.get(i).id.equals(profile.id)) {
				existingIdx = i;
				break;
			}
		}
		if (existingIdx >= 0) {
			// Preserve favorite status when re-importing/updating unless explicitly set
			if (!profile.favorite && data.customNextbots.get(existingIdx).favorite) {
				profile.favorite = true;
			}
			data.customNextbots.set(existingIdx, profile);
		} else {
			data.customNextbots.add(profile);
		}
		save();
	}

	public static synchronized void resetBuiltinObunga() {
		ensureLoaded();
		data.builtinObungaOverride = null;
		save();
	}

	public static synchronized boolean removeCustomProfile(String id) {
		ensureLoaded();
		boolean removed = data.customNextbots.removeIf(p -> p.id.equals(id) && !p.builtin);
		if (removed) save();
		return removed;
	}

	public static String importMediaFile(Path sourceFile, String prefix) throws IOException {
		ensureLoaded();
		if (sourceFile == null || !Files.isRegularFile(sourceFile)) {
			throw new IOException(String.format(Language.getInstance().get("error.nextbot_loader.file_not_exists"), sourceFile));
		}
		String fileName = sourceFile.getFileName().toString();
		String ext = "";
		int dot = fileName.lastIndexOf('.');
		if (dot >= 0) {
			ext = fileName.substring(dot).toLowerCase(Locale.ROOT);
		}
		String cleanPrefix = (prefix == null ? "file" : prefix)
			.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9_\\-]+", "_");
		if (cleanPrefix.isEmpty()) cleanPrefix = "file";
		if (cleanPrefix.length() > 24) cleanPrefix = cleanPrefix.substring(0, 24);

		Path absSrc = sourceFile.toAbsolutePath().normalize();
		Path absMedia = MEDIA_DIR.toAbsolutePath().normalize();
		if (absSrc.startsWith(absMedia)) {
			return absMedia.relativize(absSrc).toString().replace('\\', '/');
		}

		String targetName = cleanPrefix + "_" + System.currentTimeMillis() + ext;
		Path targetPath = MEDIA_DIR.resolve(targetName);
		Files.copy(absSrc, targetPath, StandardCopyOption.REPLACE_EXISTING);
		return targetName;
	}

	public static Path resolveMediaPath(String storedPath) {
		ensureLoaded();
		if (storedPath == null || storedPath.isBlank() || storedPath.startsWith("builtin:")) {
			return null;
		}
		Path direct = Path.of(storedPath);
		if (direct.isAbsolute() && Files.exists(direct)) {
			return direct;
		}
		Path inMedia = MEDIA_DIR.resolve(storedPath);
		if (Files.exists(inMedia)) {
			return inMedia;
		}
		if (Files.exists(direct)) {
			return direct;
		}
		return inMedia;
	}
}
