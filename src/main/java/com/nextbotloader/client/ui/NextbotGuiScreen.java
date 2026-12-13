package com.nextbotloader.client.ui;

import com.nextbotloader.NextbotLoaderMod;
import com.nextbotloader.client.NextbotLoaderClient;
import com.nextbotloader.client.audio.NextbotAudioManager;
import com.nextbotloader.client.gmod.GmodWorkshopImporter;
import com.nextbotloader.client.media.NextbotMediaManager;
import com.nextbotloader.client.ragdoll.SourceDeathManager;
import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.entity.NextbotEntity;
import com.nextbotloader.model.NextbotProfile;
import com.nextbotloader.network.NextbotNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Main GUI for Nextbot Loader:
 * - Tab 1: Nextbots (Search, Spawn / Batch Spawn / Random, Edit any nextbot, Delete, Import from Garry's Mod)
 * - Tab 2: + Add / Edit Nextbot (Sprite PNG/JPG/GIF/MP4/VTF + Audio MP3/OGG/WAV/..., file picker + drag-and-drop)
 * - Tab 3: Garry's Mod Workshop Importer (2D sprites only, live search, .gma/.vtf unpacker)
 * - Tab 4: Settings (Ragdoll, Source Deathcam, HL2 Flatline, ECG, Bhop, Proximity Shake & Glitch, Test button)
 */
public class NextbotGuiScreen extends Screen {
	private enum Tab {
		NEXTBOTS("gui.nextbot_loader.tab.nextbots"),
		ADD_CUSTOM("gui.nextbot_loader.tab.add_custom"),
		GMOD_IMPORT("gui.nextbot_loader.tab.gmod"),
		SETTINGS("gui.nextbot_loader.tab.settings");

		final String translationKey;
		Tab(String translationKey) { this.translationKey = translationKey; }
	}

	private static String tr(String key, Object... args) {
		return I18n.translate(key, args);
	}

	private static Tab lastTab = Tab.NEXTBOTS;
	private static float spawnDistance = 12.0f;
	private static int batchPreset = 1; // 1, 3, 5, or 0 for custom count
	private static String cachedCustomSpawnCount = "10";
	private static final Random RANDOM = new Random();
	private static final AtomicInteger GMOD_THUMB_COUNTER = new AtomicInteger(0);

	// Persistent session cache so closing/reopening the GUI keeps GMod scan results, thumbnails, search & scroll!
	private static List<Path> cachedDetectedGmodDirs = List.of();
	private static final List<GmodWorkshopImporter.DiscoveredNextbot> CACHED_GMOD_FOUND = new ArrayList<>();
	private static final Map<String, Identifier> CACHED_GMOD_THUMBS = new HashMap<>();
	private static volatile boolean cachedGmodScanning = false;
	private static volatile boolean cachedGmodImporting = false;
	private static volatile String cachedGmodStatusKey = "gui.nextbot_loader.gmod.status.default";
	private static volatile Object[] cachedGmodStatusArgs = new Object[0];
	private static volatile String cachedGmodStatusRaw = null;
	private static volatile int cachedGmodStatusColor = 0xFF8FA4B8;
	private static String cachedGmodPath = "";
	private static String cachedGmodSearch = "";
	private static String cachedNextbotSearch = "";
	private static float cachedListScroll = 0f;
	private static float cachedGmodScroll = 0f;

	private static void setGmodStatusKey(String key, int color, Object... args) {
		cachedGmodStatusRaw = null;
		cachedGmodStatusKey = key;
		cachedGmodStatusArgs = args != null ? args : new Object[0];
		cachedGmodStatusColor = color;
	}

	private static void setGmodStatusRaw(String raw, int color) {
		cachedGmodStatusRaw = raw;
		cachedGmodStatusColor = color;
	}

	private static String getGmodStatusText() {
		if (cachedGmodStatusRaw != null) return cachedGmodStatusRaw;
		return tr(cachedGmodStatusKey, cachedGmodStatusArgs);
	}

	private Tab currentTab = lastTab;

	// Panel geometry
	private int px, py, pw, ph;
	private int contentX, contentY, contentW, contentH;

	// Scroll positions
	private float listScroll = cachedListScroll;
	private float maxListScroll = 0f;
	private float gmodScroll = cachedGmodScroll;
	private float maxGmodScroll = 0f;

	// Create / Edit Nextbot state
	private String editingProfileId = null;
	private boolean editingBuiltin = false;
	private boolean editingFavorite = false;
	private int editingAccentColor = 0xFF39D9FF;
	private String editingSubtitle = "Custom Nextbot";

	private TextFieldWidget nameField;
	private TextFieldWidget mediaField;
	private TextFieldWidget soundField;
	private float customSpeed = 0.64f;
	private float customJump = 0.72f;
	private float customScale = 2.5f;
	private float customVolume = 1.0f;
	private float customRange = 46.0f;
	private boolean customInstantKill = true;

	private String statusMessage = null;
	private int statusColor = 0xFF8FA4B8;
	private final AtomicBoolean dialogOpen = new AtomicBoolean(false);

	// Search bars, batch custom count & GMod path field
	private TextFieldWidget nextbotSearchField;
	private TextFieldWidget customCountField;
	private TextFieldWidget gmodSearchField;
	private TextFieldWidget gmodPathField;

	// Slider dragging
	private String activeSlider = null;
	private int activeSliderX = 0;
	private int activeSliderW = 1;

	private final List<ButtonHitbox> hitboxes = new ArrayList<>();

	private record ButtonHitbox(int x, int y, int w, int h, Runnable action) {
		boolean contains(double mx, double my) {
			return mx >= x && mx <= x + w && my >= y && my <= y + h;
		}
	}

	public NextbotGuiScreen() {
		super(Text.literal("Nextbot Loader"));
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	@Override
	protected void init() {
		super.init();
		pw = Math.min(580, Math.max(460, this.width - 36));
		ph = Math.min(380, Math.max(296, this.height - 32));
		px = (this.width - pw) / 2;
		py = (this.height - ph) / 2;

		contentX = px + 14;
		contentY = py + 50;
		contentW = pw - 28;
		contentH = ph - 64;

		int leftColW = contentW - 154;
		int fieldX = contentX + 6;
		int fieldW = leftColW - 76;

		String prevName = nameField != null ? nameField.getText() : "";
		String prevMedia = mediaField != null ? mediaField.getText() : "";
		String prevSound = soundField != null ? soundField.getText() : "";

		int formTopOffset = editingProfileId != null ? 18 : 0;

		nameField = new TextFieldWidget(this.textRenderer, fieldX, contentY + 18 + formTopOffset, leftColW - 10, 18, Text.translatable("gui.nextbot_loader.custom.name_field"));
		nameField.setMaxLength(64);
		nameField.setText(prevName);
		nameField.setPlaceholder(Text.translatable("gui.nextbot_loader.custom.name_placeholder"));

		mediaField = new TextFieldWidget(this.textRenderer, fieldX, contentY + 54 + formTopOffset, fieldW, 18, Text.translatable("gui.nextbot_loader.custom.sprite_field"));
		mediaField.setMaxLength(512);
		mediaField.setText(prevMedia);
		mediaField.setPlaceholder(Text.literal(".png, .jpg, .gif, .mp4, .vtf ..."));

		soundField = new TextFieldWidget(this.textRenderer, fieldX, contentY + 90 + formTopOffset, fieldW - 36, 18, Text.translatable("gui.nextbot_loader.custom.sound_field"));
		soundField.setMaxLength(512);
		soundField.setText(prevSound);
		soundField.setPlaceholder(Text.literal(".mp3, .ogg, .wav, .mp4 ..."));

		if (cachedDetectedGmodDirs.isEmpty()) {
			cachedDetectedGmodDirs = GmodWorkshopImporter.detectCommonGmodDirs();
		}
		String defaultGmodPath = "";
		if (gmodPathField != null && !gmodPathField.getText().isBlank()) {
			defaultGmodPath = gmodPathField.getText();
		} else if (!cachedGmodPath.isBlank()) {
			defaultGmodPath = cachedGmodPath;
		} else {
			String saved = NextbotConfigManager.getSettings().lastGmodWorkshopDir;
			if (saved != null && !saved.isBlank() && Files.exists(Path.of(saved))) {
				defaultGmodPath = saved;
			} else if (!cachedDetectedGmodDirs.isEmpty()) {
				defaultGmodPath = cachedDetectedGmodDirs.get(0).toString();
			}
		}

		int gmodFieldW = contentW - 178;
		gmodPathField = new TextFieldWidget(this.textRenderer, contentX, contentY + 16, gmodFieldW, 18, Text.translatable("gui.nextbot_loader.gmod.path_label"));
		gmodPathField.setMaxLength(512);
		gmodPathField.setText(defaultGmodPath);
		gmodPathField.setPlaceholder(Text.translatable("gui.nextbot_loader.gmod.path_placeholder"));
		gmodPathField.setChangedListener(s -> cachedGmodPath = s);

		String prevBotSearch = nextbotSearchField != null ? nextbotSearchField.getText() : cachedNextbotSearch;
		int gmodBtnWInit = Math.max(150, this.textRenderer.getWidth(tr("gui.nextbot_loader.nextbots.import_gmod")) + 16);
		int nbSearchX = contentX + gmodBtnWInit + 6;
		int nbSearchW = Math.max(100, contentW - (nbSearchX - contentX) - 92);
		nextbotSearchField = new TextFieldWidget(this.textRenderer, nbSearchX, contentY + 1, nbSearchW, 18, Text.translatable("gui.nextbot_loader.nextbots.search"));
		nextbotSearchField.setMaxLength(64);
		nextbotSearchField.setText(prevBotSearch);
		nextbotSearchField.setPlaceholder(Text.translatable("gui.nextbot_loader.nextbots.search_placeholder"));
		nextbotSearchField.setChangedListener(s -> {
			cachedNextbotSearch = s;
			listScroll = 0f;
			cachedListScroll = 0f;
		});

		int listTopInit = contentY + 24;
		int listHInit = contentH - 24 - 32;
		int footYInit = listTopInit + listHInit + 6;
		int customBtnWInit = Math.max(34, this.textRenderer.getWidth(tr("gui.nextbot_loader.nextbots.custom_count")) + 10);
		String prevCustomCount = customCountField != null ? customCountField.getText() : cachedCustomSpawnCount;
		customCountField = new TextFieldWidget(this.textRenderer, contentX + 80 + customBtnWInit, footYInit + 4, 26, 18, Text.translatable("gui.nextbot_loader.nextbots.count_label"));
		customCountField.setMaxLength(2);
		customCountField.setCentered(true);
		customCountField.setTextPredicate(s -> s.matches("\\d*"));
		customCountField.setText(prevCustomCount);
		customCountField.setPlaceholder(Text.literal("10"));
		customCountField.setChangedListener(s -> cachedCustomSpawnCount = s);

		String prevGmodSearch = gmodSearchField != null ? gmodSearchField.getText() : cachedGmodSearch;
		int gmSearchW = 186;
		int gmSearchX = contentX + contentW - gmSearchW - 20;
		gmodSearchField = new TextFieldWidget(this.textRenderer, gmSearchX, contentY + 38, gmSearchW, 17, Text.translatable("gui.nextbot_loader.gmod.search_label"));
		gmodSearchField.setMaxLength(64);
		gmodSearchField.setText(prevGmodSearch);
		gmodSearchField.setPlaceholder(Text.translatable("gui.nextbot_loader.nextbots.search_placeholder"));
		gmodSearchField.setChangedListener(s -> {
			cachedGmodSearch = s;
			gmodScroll = 0f;
			cachedGmodScroll = 0f;
		});

		this.addDrawableChild(nameField);
		this.addDrawableChild(mediaField);
		this.addDrawableChild(soundField);
		this.addDrawableChild(gmodPathField);
		this.addDrawableChild(nextbotSearchField);
		this.addDrawableChild(customCountField);
		this.addDrawableChild(gmodSearchField);

		updateFieldVisibility();
	}

	private int getEffectiveSpawnCount() {
		if (batchPreset > 0) return batchPreset;
		String raw = customCountField != null ? customCountField.getText().trim() : cachedCustomSpawnCount.trim();
		if (raw.isEmpty()) return 1;
		try {
			int val = Integer.parseInt(raw);
			return Math.max(1, Math.min(50, val));
		} catch (NumberFormatException e) {
			return 1;
		}
	}

	private void layoutCustomFormFields() {
		int formTopOffset = editingProfileId != null ? 18 : 0;
		if (nameField != null) nameField.setY(contentY + 18 + formTopOffset);
		if (mediaField != null) mediaField.setY(contentY + 54 + formTopOffset);
		if (soundField != null) soundField.setY(contentY + 90 + formTopOffset);
	}

	private void updateFieldVisibility() {
		boolean showNextbots = currentTab == Tab.NEXTBOTS;
		if (nextbotSearchField != null) {
			nextbotSearchField.visible = showNextbots;
			nextbotSearchField.active = showNextbots;
		}
		if (customCountField != null) {
			boolean showCustomCount = showNextbots && batchPreset == 0;
			customCountField.visible = showCustomCount;
			customCountField.active = showCustomCount;
		}

		boolean showCustom = currentTab == Tab.ADD_CUSTOM;
		if (nameField != null) {
			nameField.visible = showCustom;
			nameField.active = showCustom;
		}
		if (mediaField != null) {
			mediaField.visible = showCustom;
			mediaField.active = showCustom;
		}
		if (soundField != null) {
			soundField.visible = showCustom;
			soundField.active = showCustom;
		}
		layoutCustomFormFields();

		boolean showGmod = currentTab == Tab.GMOD_IMPORT;
		if (gmodPathField != null) {
			gmodPathField.visible = showGmod;
			gmodPathField.active = showGmod;
		}
		if (gmodSearchField != null) {
			gmodSearchField.visible = showGmod;
			gmodSearchField.active = showGmod;
		}
	}

	private void switchTab(Tab target) {
		if (target != Tab.ADD_CUSTOM) {
			cancelEditMode();
		}
		currentTab = target;
		lastTab = target;
		activeSlider = null;
		updateFieldVisibility();
	}

	private void startEditingProfile(NextbotProfile p) {
		editingProfileId = p.id;
		editingBuiltin = p.builtin;
		editingFavorite = p.favorite;
		editingAccentColor = p.accentColor;
		editingSubtitle = p.subtitle != null ? p.subtitle : "Custom Nextbot";

		if (nameField != null) nameField.setText(p.displayName != null ? p.displayName : "");
		if (mediaField != null) mediaField.setText(p.mediaPath != null ? p.mediaPath : "");
		if (soundField != null) soundField.setText(p.soundPath != null ? p.soundPath : "");

		customSpeed = p.speed;
		customJump = p.jumpStrength;
		customScale = p.height;
		customVolume = p.soundVolume;
		customRange = p.soundRange;
		customInstantKill = p.instantKill;

		setStatus(tr("gui.nextbot_loader.custom.status.editing", p.displayName), 0xFF56C8FF);
		currentTab = Tab.ADD_CUSTOM;
		lastTab = Tab.ADD_CUSTOM;
		activeSlider = null;
		updateFieldVisibility();
	}

	private void cancelEditMode() {
		if (editingProfileId != null) {
			editingProfileId = null;
			editingBuiltin = false;
			editingFavorite = false;
			editingAccentColor = 0xFF39D9FF;
			editingSubtitle = "Custom Nextbot";
			if (nameField != null) nameField.setText("");
			if (mediaField != null) mediaField.setText("");
			if (soundField != null) soundField.setText("");
			customSpeed = 0.64f;
			customJump = 0.72f;
			customScale = 2.5f;
			customVolume = 1.0f;
			customRange = 46.0f;
			customInstantKill = true;
			statusMessage = null;
			statusColor = 0xFF8FA4B8;
			layoutCustomFormFields();
		}
	}

	@Override
	public void removed() {
		super.removed();
		NextbotAudioManager.stopPreview();
		// Preserve GMod scan list, thumbnails, scroll & search across GUI reopen!
		cachedListScroll = listScroll;
		cachedGmodScroll = gmodScroll;
		if (gmodPathField != null) cachedGmodPath = gmodPathField.getText();
		if (gmodSearchField != null) cachedGmodSearch = gmodSearchField.getText();
		if (nextbotSearchField != null) cachedNextbotSearch = nextbotSearchField.getText();
		if (customCountField != null) cachedCustomSpawnCount = customCountField.getText();
		NextbotConfigManager.save();
		syncSettingsToServer();
	}

	public static void clearSessionCache() {
		destroyGmodThumbnails();
		synchronized (CACHED_GMOD_FOUND) {
			CACHED_GMOD_FOUND.clear();
		}
	}

	private static void destroyGmodThumbnails() {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc != null && !CACHED_GMOD_THUMBS.isEmpty()) {
			List<Identifier> ids = new ArrayList<>(CACHED_GMOD_THUMBS.values());
			CACHED_GMOD_THUMBS.clear();
			mc.execute(() -> {
				for (Identifier id : ids) {
					mc.getTextureManager().destroyTexture(id);
				}
			});
		} else {
			CACHED_GMOD_THUMBS.clear();
		}
	}

	private Identifier getOrCreateGmodThumb(GmodWorkshopImporter.DiscoveredNextbot bot) {
		if (bot.thumbnail == null) return null;
		Identifier existing = CACHED_GMOD_THUMBS.get(bot.uniqueKey);
		if (existing != null) return existing;

		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc == null) return null;
		BufferedImage bi = bot.thumbnail;
		int w = bi.getWidth();
		int h = bi.getHeight();
		NativeImage ni = new NativeImage(NativeImage.Format.RGBA, w, h, false);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				ni.setColorArgb(x, y, bi.getRGB(x, y));
			}
		}
		Identifier id = Identifier.of(NextbotLoaderMod.MOD_ID, "dynamic/gmod_thumb_" + GMOD_THUMB_COUNTER.incrementAndGet());
		NativeImageBackedTexture tex = new NativeImageBackedTexture(() -> id.toString(), ni);
		mc.getTextureManager().registerTexture(id, tex);
		CACHED_GMOD_THUMBS.put(bot.uniqueKey, id);
		return id;
	}

	@Override
	public void onFilesDropped(List<Path> paths) {
		if (paths == null || paths.isEmpty()) return;

		for (Path p : paths) {
			String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
			if ((Files.isRegularFile(p) && (lower.endsWith(".gma") || lower.endsWith(".bin")))
				|| Files.isDirectory(p)) {
				switchTab(Tab.GMOD_IMPORT);
				gmodPathField.setText(p.toAbsolutePath().toString());
				startGmodScan(p);
				return;
			}
		}

		if (currentTab != Tab.ADD_CUSTOM) {
			switchTab(Tab.ADD_CUSTOM);
		}

		boolean pickedSprite = false;
		boolean pickedAudio = false;
		for (Path p : paths) {
			if (!Files.isRegularFile(p)) continue;
			String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
			if (isSpriteFile(lower)) {
				mediaField.setText(p.toAbsolutePath().toString());
				if (nameField.getText().isBlank()) {
					nameField.setText(stripExtension(p.getFileName().toString()));
				}
				pickedSprite = true;
			} else if (isAudioFile(lower)) {
				soundField.setText(p.toAbsolutePath().toString());
				pickedAudio = true;
			}
		}

		if (pickedSprite && pickedAudio) {
			setStatus(tr("gui.nextbot_loader.custom.status.dropped_both"), 0xFF39E58C);
		} else if (pickedSprite) {
			setStatus(tr("gui.nextbot_loader.custom.status.dropped_sprite"), 0xFF39E58C);
		} else if (pickedAudio) {
			setStatus(tr("gui.nextbot_loader.custom.status.dropped_audio"), 0xFF39E58C);
		} else {
			setStatus(tr("gui.nextbot_loader.custom.status.dropped_invalid"), 0xFFFF5E6C);
		}
	}

	private static boolean isSpriteFile(String lower) {
		return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
			|| lower.endsWith(".gif") || lower.endsWith(".mp4") || lower.endsWith(".bmp")
			|| lower.endsWith(".webp") || lower.endsWith(".mov") || lower.endsWith(".webm")
			|| lower.endsWith(".vtf");
	}

	private static boolean isAudioFile(String lower) {
		return lower.endsWith(".mp3") || lower.endsWith(".ogg") || lower.endsWith(".oga")
			|| lower.endsWith(".wav") || lower.endsWith(".aiff") || lower.endsWith(".aif")
			|| lower.endsWith(".flac") || lower.endsWith(".m4a") || lower.endsWith(".aac")
			|| lower.endsWith(".opus");
	}

	private static String stripExtension(String filename) {
		int dot = filename.lastIndexOf('.');
		String base = dot > 0 ? filename.substring(0, dot) : filename;
		return base.replace('_', ' ').replace('-', ' ');
	}

	private void setStatus(String msg, int color) {
		this.statusMessage = msg;
		this.statusColor = color;
	}

	@Override
	public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
		hitboxes.clear();

		ctx.fill(0, 0, this.width, this.height, 0x8806080D);

		ctx.fill(px - 2, py - 2, px + pw + 2, py + ph + 2, 0xFF28121B);
		ctx.fill(px, py, px + pw, py + ph, 0xF210131A);

		ctx.fillGradient(px, py, px + pw, py + 3, 0xFFFF3355, 0xFF1F9CF0);
		drawBorder(ctx, px, py, pw, ph, 0xFF2A3140);

		// Clean header bar — title ONLY, no slogan!
		ctx.fill(px + 1, py + 3, px + pw - 1, py + 26, 0xFF151924);
		ctx.drawTextWithShadow(this.textRenderer, "§c§lNEXTBOT §f§lLOADER", px + 14, py + 11, 0xFFFFFFFF);

		int closeX = px + pw - 26;
		int closeY = py + 7;
		boolean closeHover = isHover(mouseX, mouseY, closeX, closeY, 18, 16);
		ctx.fill(closeX, closeY, closeX + 18, closeY + 16, closeHover ? 0xFFE53945 : 0xFF232938);
		ctx.drawCenteredTextWithShadow(this.textRenderer, "×", closeX + 9, closeY + 4, 0xFFFFFFFF);
		hitboxes.add(new ButtonHitbox(closeX, closeY, 18, 16, this::close));

		// Tab strip
		int tabY = py + 28;
		int tabH = 18;
		int tabX = px + 14;
		for (Tab tab : Tab.values()) {
			String lbl = (tab == Tab.ADD_CUSTOM && editingProfileId != null)
				? tr("gui.nextbot_loader.tab.edit")
				: tr(tab.translationKey);
			int tw = this.textRenderer.getWidth(lbl) + 18;
			boolean active = tab == currentTab;
			boolean hover = isHover(mouseX, mouseY, tabX, tabY, tw, tabH);
			int activeBg = (tab == Tab.GMOD_IMPORT) ? 0xFF1A8CE0 : 0xFFFF3355;
			int bg = active ? activeBg : (hover ? 0xFF262E40 : 0xFF1A202E);
			ctx.fill(tabX, tabY, tabX + tw, tabY + tabH, bg);
			ctx.drawCenteredTextWithShadow(this.textRenderer, lbl, tabX + tw / 2, tabY + 5, active ? 0xFFFFFFFF : 0xFFB8C4D8);
			final Tab targetTab = tab;
			hitboxes.add(new ButtonHitbox(tabX, tabY, tw, tabH, () -> {
				if (targetTab == Tab.ADD_CUSTOM && currentTab != Tab.ADD_CUSTOM) {
					cancelEditMode();
				}
				switchTab(targetTab);
			}));
			tabX += tw + 5;
		}

		ctx.fill(px + 10, py + 47, px + pw - 10, py + 48, 0xFF283042);

		switch (currentTab) {
			case NEXTBOTS -> renderNextbotsTab(ctx, mouseX, mouseY);
			case ADD_CUSTOM -> renderAddCustomTab(ctx, mouseX, mouseY);
			case GMOD_IMPORT -> renderGmodImportTab(ctx, mouseX, mouseY);
			case SETTINGS -> renderSettingsTab(ctx, mouseX, mouseY);
		}

		super.render(ctx, mouseX, mouseY, delta);
	}

	private void renderNextbotsTab(DrawContext ctx, int mouseX, int mouseY) {
		int topBarH = 24;
		int spawnCount = getEffectiveSpawnCount();

		String gmodLbl = tr("gui.nextbot_loader.nextbots.import_gmod");
		int gmodBtnW = Math.max(150, this.textRenderer.getWidth(gmodLbl) + 16);
		drawSmallButton(ctx, mouseX, mouseY, contentX, contentY, gmodBtnW, 20,
			gmodLbl, 0xFF1576C2, 0xFF1F9CF0, () -> switchTab(Tab.GMOD_IMPORT));

		String nbQuery = nextbotSearchField != null ? nextbotSearchField.getText().trim().toLowerCase(Locale.ROOT) : "";
		if (!nbQuery.isEmpty() && nextbotSearchField != null) {
			int clrSearchX = nextbotSearchField.getX() + nextbotSearchField.getWidth() + 3;
			drawSmallButton(ctx, mouseX, mouseY, clrSearchX, contentY + 1, 16, 18, "×", 0xFF2B2230, 0xFF5A2535, () -> {
				nextbotSearchField.setText("");
				listScroll = 0f;
			});
		}

		int activeCount = countActiveNextbots();
		String activeLbl = tr("gui.nextbot_loader.nextbots.in_world", activeCount);
		int activeW = this.textRenderer.getWidth(activeLbl);
		ctx.drawTextWithShadow(this.textRenderer, activeLbl, contentX + contentW - activeW - 4, contentY + 6, 0xFFCBD6E6);

		int listTop = contentY + topBarH;
		int listH = contentH - topBarH - 32;
		List<NextbotProfile> allProfiles = NextbotConfigManager.getAllProfiles();
		List<NextbotProfile> profiles = new ArrayList<>();
		for (NextbotProfile p : allProfiles) {
			if (nbQuery.isEmpty() || matchesQuery(nbQuery, p.displayName, p.subtitle, p.id)) {
				profiles.add(p);
			}
		}

		int cols = 2;
		int gap = 8;
		int cardW = (contentW - gap * (cols - 1)) / cols;
		int cardH = 74;
		int rows = (profiles.size() + cols - 1) / cols;
		int totalContentH = rows * (cardH + gap);
		maxListScroll = Math.max(0f, totalContentH - listH);
		listScroll = Math.max(0f, Math.min(listScroll, maxListScroll));

		if (profiles.isEmpty()) {
			ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.nextbots.not_found", nbQuery),
				contentX + contentW / 2, listTop + listH / 2 - 4, 0xFF8EA4BF);
		}

		ctx.enableScissor(contentX, listTop, contentX + contentW, listTop + listH);

		for (int i = 0; i < profiles.size(); i++) {
			NextbotProfile p = profiles.get(i);
			int col = i % cols;
			int row = i / cols;
			int cx = contentX + col * (cardW + gap);
			int cy = listTop + row * (cardH + gap) - Math.round(listScroll);

			if (cy + cardH < listTop || cy > listTop + listH) continue;

			boolean inClip = mouseY >= listTop && mouseY <= listTop + listH;
			boolean cardHover = isHover(mouseX, mouseY, cx, cy, cardW, cardH) && inClip;
			ctx.fill(cx, cy, cx + cardW, cy + cardH, cardHover ? 0xFF1D2333 : 0xFF161B27);
			int borderCol = cardHover ? 0xFFFF3B5C : (p.favorite ? 0xFFD9A726 : 0xFF283145);
			drawBorder(ctx, cx, cy, cardW, cardH, borderCol);

			ctx.fill(cx, cy, cx + 3, cy + cardH, (p.favorite ? 0xFFFFD23F : p.accentColor) | 0xFF000000);

			int thumbX = cx + 8;
			int thumbY = cy + 7;
			int thumbW = 48;
			int thumbH = 60;
			ctx.fill(thumbX, thumbY, thumbX + thumbW, thumbY + thumbH, 0xFF0C0F16);
			NextbotMediaManager.MediaHandle media = NextbotMediaManager.resolveForRender(p.mediaPath);
			if (media != null && media.textureId != null) {
				drawContainedTexture(ctx, media.textureId, thumbX + 2, thumbY + 2, thumbW - 4, thumbH - 4, media.aspectRatio);
			}
			drawBorder(ctx, thumbX, thumbY, thumbW, thumbH, 0xFF2D364B);

			// Favorite star toggle (★ / ☆) in top-right corner of card
			int starW = 16;
			int starH = 16;
			int starX = cx + cardW - starW - 5;
			int starY = cy + 5;
			boolean starHover = isHover(mouseX, mouseY, starX, starY, starW, starH) && inClip;
			ctx.fill(starX, starY, starX + starW, starY + starH, starHover ? 0xFF2B3144 : (p.favorite ? 0x33FFD23F : 0x00000000));
			String starGlyph = p.favorite ? "★" : "☆";
			int starColor = p.favorite ? 0xFFFFD23F : (starHover ? 0xFFFFE580 : 0xFF6B7B94);
			ctx.drawCenteredTextWithShadow(this.textRenderer, starGlyph, starX + starW / 2, starY + 4, starColor);
			if (inClip) {
				hitboxes.add(new ButtonHitbox(starX, starY, starW, starH, () -> NextbotConfigManager.toggleFavorite(p.id)));
			}

			int infoX = thumbX + thumbW + 8;
			int infoMaxW = cardW - (thumbW + 22);
			String title = truncateText(p.displayName, infoMaxW - starW - 4);
			ctx.drawTextWithShadow(this.textRenderer, title, infoX, cy + 8, 0xFFFFFFFF);

			String badge = buildFormatBadge(p);
			ctx.drawTextWithShadow(this.textRenderer, badge, infoX, cy + 20, 0xFF8AA4C2);

			String stats = String.format(Locale.ROOT, "SPD %.2f  JMP %.2f  %.1fm", p.speed, p.jumpStrength, p.height);
			ctx.drawTextWithShadow(this.textRenderer, stats, infoX, cy + 32, 0xFF6B7B94);

			// Action buttons: Spawn (with active batch count) + Edit + Delete (for non-builtin)
			int btnY = cy + 48;
			int btnH = 19;
			int editW = p.builtin ? 58 : (infoMaxW < 160 ? 38 : 48);
			int delW = p.builtin ? 0 : (infoMaxW < 160 ? 34 : 38);
			int spacing = p.builtin ? 4 : 8;
			int spawnW = Math.max(54, infoMaxW - editW - delW - spacing);
			String spawnLbl = spawnCount > 1
				? (spawnW >= 68 ? tr("gui.nextbot_loader.nextbots.spawn_count", spawnCount) : ("×" + spawnCount))
				: tr("gui.nextbot_loader.nextbots.spawn");

			boolean spawnHover = isHover(mouseX, mouseY, infoX, btnY, spawnW, btnH) && inClip;
			ctx.fill(infoX, btnY, infoX + spawnW, btnY + btnH, spawnHover ? 0xFFFF4666 : 0xFFD92B4B);
			ctx.drawCenteredTextWithShadow(this.textRenderer, spawnLbl, infoX + spawnW / 2, btnY + 6, 0xFFFFFFFF);
			if (inClip) {
				hitboxes.add(new ButtonHitbox(infoX, btnY, spawnW, btnH, () -> spawnNextbot(p, getEffectiveSpawnCount())));
			}

			int editX = infoX + spawnW + 4;
			boolean editHover = isHover(mouseX, mouseY, editX, btnY, editW, btnH) && inClip;
			ctx.fill(editX, btnY, editX + editW, btnY + btnH, editHover ? 0xFF2F4568 : 0xFF202D44);
			ctx.drawCenteredTextWithShadow(this.textRenderer,
				p.builtin ? tr("gui.nextbot_loader.nextbots.edit") : tr("gui.nextbot_loader.nextbots.edit_short"),
				editX + editW / 2, btnY + 6, 0xFFD8E8FF);
			if (inClip) {
				hitboxes.add(new ButtonHitbox(editX, btnY, editW, btnH, () -> startEditingProfile(p)));
			}

			if (!p.builtin) {
				int delX = editX + editW + 4;
				boolean delHover = isHover(mouseX, mouseY, delX, btnY, delW, btnH) && inClip;
				ctx.fill(delX, btnY, delX + delW, btnY + btnH, delHover ? 0xFF5A202A : 0xFF291D26);
				ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.nextbots.delete_short"), delX + delW / 2, btnY + 6, 0xFFFF9AA5);
				if (inClip) {
					hitboxes.add(new ButtonHitbox(delX, btnY, delW, btnH, () -> {
						NextbotConfigManager.removeCustomProfile(p.id);
						NextbotMediaManager.invalidate(p.mediaPath);
						NextbotAudioManager.invalidate(p.soundPath);
					}));
				}
			}
		}

		ctx.disableScissor();

		if (maxListScroll > 1f) {
			int sbX = contentX + contentW - 3;
			int thumbH = Math.max(24, (int) (listH * (listH / (float) totalContentH)));
			int thumbY = listTop + (int) ((listH - thumbH) * (listScroll / maxListScroll));
			ctx.fill(sbX, listTop, sbX + 3, listTop + listH, 0x44283145);
			ctx.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, 0xCCFF3B5C);
		}

		int footY = listTop + listH + 6;
		ctx.fill(contentX, footY, contentX + contentW, footY + 26, 0xFF151924);
		drawBorder(ctx, contentX, footY, contentW, 26, 0xFF283145);

		// Batch spawn count selector: ×1 | ×3 | ×5 | Своё [+ numeric input box]
		int bx = contentX + 5;
		int by = footY + 4;
		int[] presets = { 1, 3, 5 };
		for (int preset : presets) {
			boolean active = batchPreset == preset;
			int bg = active ? 0xFFD92B4B : 0xFF202738;
			int hoverBg = active ? 0xFFFF4666 : 0xFF2F3A52;
			final int pVal = preset;
			drawSmallButton(ctx, mouseX, mouseY, bx, by, 22, 18, "×" + preset, bg, hoverBg, () -> {
				batchPreset = pVal;
				if (this.getFocused() == customCountField) {
					this.setFocused(null);
				}
				updateFieldVisibility();
			});
			bx += 24;
		}
		boolean customActive = batchPreset == 0;
		String customLbl = tr("gui.nextbot_loader.nextbots.custom_count");
		int customBtnW = Math.max(34, this.textRenderer.getWidth(customLbl) + 10);
		drawSmallButton(ctx, mouseX, mouseY, bx, by, customBtnW, 18, customLbl,
			customActive ? 0xFFD92B4B : 0xFF202738,
			customActive ? 0xFFFF4666 : 0xFF2F3A52, () -> {
				batchPreset = 0;
				updateFieldVisibility();
				if (customCountField != null) {
					this.setFocused(customCountField);
					customCountField.setCursorToEnd(false);
				}
			});
		if (customCountField != null) {
			customCountField.setX(bx + customBtnW + 3);
		}

		// Random Nextbot button right next to batch count controls
		int rndX = customActive ? (bx + customBtnW + 3 + 26 + 4) : (bx + customBtnW + 4);
		String rndLbl = spawnCount > 1
			? tr("gui.nextbot_loader.nextbots.random_count", spawnCount)
			: tr("gui.nextbot_loader.nextbots.random");
		int rndW = Math.max(spawnCount > 1 ? 68 : 72, this.textRenderer.getWidth(rndLbl) + 12);
		drawSmallButton(ctx, mouseX, mouseY, rndX, by, rndW, 18,
			rndLbl, 0xFF6B2FA0, 0xFF8C42CC, this::spawnRandomNextbots);

		int slX = rndX + rndW + 5;
		String clrLbl = contentW >= 510
			? tr("gui.nextbot_loader.nextbots.clear_all")
			: tr("gui.nextbot_loader.nextbots.clear_all_short");
		int clrW = Math.max(contentW >= 510 ? 104 : 78, this.textRenderer.getWidth(clrLbl) + 14);
		int clrX = contentX + contentW - clrW - 5;
		int slW = Math.max(70, clrX - slX - 5);
		String distStr = String.format(Locale.ROOT, "%.0f", spawnDistance);
		String distLbl = slW >= 132
			? tr("gui.nextbot_loader.nextbots.spawn_dist", distStr)
			: tr("gui.nextbot_loader.nextbots.spawn_dist_short", distStr);
		drawInlineSlider(ctx, mouseX, mouseY, "spawn_dist",
			distLbl, slX, footY + 4, slW, 18, (spawnDistance - 4f) / 28f);

		boolean clrHover = isHover(mouseX, mouseY, clrX, footY + 4, clrW, 18);
		ctx.fill(clrX, footY + 4, clrX + clrW, footY + 22, clrHover ? 0xFFB82635 : 0xFF421C25);
		ctx.drawCenteredTextWithShadow(this.textRenderer, clrLbl, clrX + clrW / 2, footY + 9, 0xFFFFD8DC);
		hitboxes.add(new ButtonHitbox(clrX, footY + 4, clrW, 18, this::clearAllNextbots));

		boolean overLimit = false;
		if (customActive && customCountField != null) {
			String raw = customCountField.getText().trim();
			if (!raw.isEmpty()) {
				try {
					overLimit = Integer.parseInt(raw) > 50;
				} catch (NumberFormatException ignored) {}
			}
		}
		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.nextbots.max_limit"),
			contentX + 2, footY + 29, overLimit ? 0xFFFFC145 : 0xFF7D8DA6);
	}

	private void renderGmodImportTab(DrawContext ctx, int mouseX, int mouseY) {
		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.gmod.title"), contentX, contentY + 4, 0xFFFFFFFF);

		int fieldW = contentW - 178;
		int pickX = contentX + fieldW + 4;
		drawSmallButton(ctx, mouseX, mouseY, pickX, contentY + 16, 94, 18, tr("gui.nextbot_loader.gmod.browse_folder"), 0xFF26334D, 0xFF344970,
			this::openGmodFolderDialog);

		int scanX = pickX + 98;
		drawSmallButton(ctx, mouseX, mouseY, scanX, contentY + 16, 76, 18,
			cachedGmodScanning ? tr("gui.nextbot_loader.gmod.scanning") : tr("gui.nextbot_loader.gmod.scan"),
			0xFF1576C2, 0xFF1F9CF0, () -> {
				if (!cachedGmodScanning) {
					String raw = gmodPathField.getText().trim();
					if (raw.isEmpty()) {
						openGmodFolderDialog();
					} else {
						startGmodScan(Path.of(raw));
					}
				}
			});

		int rowY = contentY + 39;
		int maxPillRight = gmodSearchField != null ? (gmodSearchField.getX() - 8) : (contentX + contentW);
		if (!cachedDetectedGmodDirs.isEmpty()) {
			String onPcLbl = tr("gui.nextbot_loader.gmod.on_pc");
			ctx.drawTextWithShadow(this.textRenderer, onPcLbl, contentX, rowY + 4, 0xFF9EB2C9);
			int pillX = contentX + this.textRenderer.getWidth(onPcLbl) + 6;
			int shown = 0;
			for (Path dir : cachedDetectedGmodDirs) {
				if (shown >= 2) break;
				String label = dir.toString().toLowerCase(Locale.ROOT).contains("4000")
					? ("Workshop 4000 (" + dir.getRoot() + ")")
					: ("GMod addons (" + dir.getRoot() + ")");
				int pwBtn = this.textRenderer.getWidth(label) + 12;
				if (pillX + pwBtn > maxPillRight) break;
				drawSmallButton(ctx, mouseX, mouseY, pillX, rowY, pwBtn, 16, label, 0xFF1D293D, 0xFF294063, () -> {
					gmodPathField.setText(dir.toString());
					startGmodScan(dir);
				});
				pillX += pwBtn + 5;
				shown++;
			}
		} else {
			ctx.drawTextWithShadow(this.textRenderer, truncateText(tr("gui.nextbot_loader.gmod.pick_hint"), maxPillRight - contentX),
				contentX, rowY + 4, 0xFF7D8DA6);
		}

		String gmodQuery = gmodSearchField != null ? gmodSearchField.getText().trim().toLowerCase(Locale.ROOT) : "";
		if (gmodSearchField != null) {
			int clrX = gmodSearchField.getX() + gmodSearchField.getWidth() + 3;
			drawSmallButton(ctx, mouseX, mouseY, clrX, contentY + 38, 17, 17, "×",
				gmodQuery.isEmpty() ? 0xFF1A202E : 0xFF3E2230,
				gmodQuery.isEmpty() ? 0xFF262E40 : 0xFF662A3C, () -> {
					gmodSearchField.setText("");
					gmodScroll = 0f;
					cachedGmodScroll = 0f;
				});
		}

		List<GmodWorkshopImporter.DiscoveredNextbot> visibleFound = new ArrayList<>();
		int totalFoundCount;
		int selectedCount = 0;
		synchronized (CACHED_GMOD_FOUND) {
			totalFoundCount = CACHED_GMOD_FOUND.size();
			for (GmodWorkshopImporter.DiscoveredNextbot b : CACHED_GMOD_FOUND) {
				if (b.selected) selectedCount++;
				if (gmodQuery.isEmpty() || matchesQuery(gmodQuery, b.displayName, b.entityClass, b.sourceLabel)) {
					visibleFound.add(b);
				}
			}
		}

		int stY = contentY + 60;
		ctx.fill(contentX, stY, contentX + contentW, stY + 18, 0xFF141824);
		drawBorder(ctx, contentX, stY, contentW, 18, 0xFF243047);
		String filterInfo = (!gmodQuery.isEmpty() && totalFoundCount > 0)
			? tr("gui.nextbot_loader.gmod.shown", visibleFound.size(), totalFoundCount)
			: "";
		int filterInfoW = filterInfo.isEmpty() ? 0 : (this.textRenderer.getWidth(filterInfo) + 12);
		ctx.drawTextWithShadow(this.textRenderer, truncateText(getGmodStatusText(), contentW - 12 - filterInfoW), contentX + 6, stY + 5, cachedGmodStatusColor);
		if (!filterInfo.isEmpty()) {
			ctx.drawTextWithShadow(this.textRenderer, filterInfo, contentX + contentW - filterInfoW + 6, stY + 5, 0xFF56C8FF);
		}

		int listTop = stY + 23;
		int listH = contentH - (listTop - contentY) - 30;
		ctx.fill(contentX, listTop, contentX + contentW, listTop + listH, 0xFF0E121B);
		drawBorder(ctx, contentX, listTop, contentW, listH, 0xFF253045);

		if (visibleFound.isEmpty()) {
			String hint1;
			String hint2;
			if (!gmodQuery.isEmpty() && totalFoundCount > 0) {
				hint1 = tr("gui.nextbot_loader.nextbots.not_found", gmodQuery);
				hint2 = tr("gui.nextbot_loader.gmod.clear_search_hint", totalFoundCount);
			} else if (cachedGmodScanning) {
				hint1 = tr("gui.nextbot_loader.gmod.scanning_hint1");
				hint2 = tr("gui.nextbot_loader.gmod.scanning_hint2");
			} else {
				hint1 = tr("gui.nextbot_loader.gmod.empty_hint1");
				hint2 = tr("gui.nextbot_loader.gmod.empty_hint2");
			}
			ctx.drawCenteredTextWithShadow(this.textRenderer, hint1, contentX + contentW / 2, listTop + listH / 2 - 10, 0xFF9EB2C9);
			ctx.drawCenteredTextWithShadow(this.textRenderer, hint2, contentX + contentW / 2, listTop + listH / 2 + 4, 0xFF6B7B94);
			maxGmodScroll = 0f;
			gmodScroll = 0f;
		} else {
			int itemH = 44;
			int gap = 4;
			int totalH = visibleFound.size() * (itemH + gap) + 4;
			maxGmodScroll = Math.max(0f, totalH - listH);
			gmodScroll = Math.max(0f, Math.min(gmodScroll, maxGmodScroll));

			ctx.enableScissor(contentX + 2, listTop + 2, contentX + contentW - 2, listTop + listH - 2);
			for (int i = 0; i < visibleFound.size(); i++) {
				GmodWorkshopImporter.DiscoveredNextbot bot = visibleFound.get(i);
				int iy = listTop + 4 + i * (itemH + gap) - Math.round(gmodScroll);
				if (iy + itemH < listTop || iy > listTop + listH) continue;

				int ix = contentX + 5;
				int iw = contentW - 14;
				boolean inClip = mouseY >= listTop && mouseY <= listTop + listH;
				boolean rowHover = isHover(mouseX, mouseY, ix, iy, iw, itemH) && inClip;

				ctx.fill(ix, iy, ix + iw, iy + itemH, rowHover ? 0xFF1B2436 : 0xFF151B28);
				drawBorder(ctx, ix, iy, iw, itemH, bot.selected ? 0xFF1F9CF0 : 0xFF263044);

				int cbX = ix + 7;
				int cbY = iy + 14;
				ctx.fill(cbX, cbY, cbX + 16, cbY + 16, bot.selected ? 0xFF1F9CF0 : 0xFF222A3A);
				drawBorder(ctx, cbX, cbY, 16, 16, 0xFF4B6082);
				if (bot.selected) {
					ctx.drawCenteredTextWithShadow(this.textRenderer, "✓", cbX + 8, cbY + 4, 0xFFFFFFFF);
				}
				if (inClip) {
					hitboxes.add(new ButtonHitbox(cbX - 3, iy, 24, itemH, () -> bot.selected = !bot.selected));
				}

				int thX = cbX + 22;
				int thY = iy + 4;
				int thW = 34;
				int thH = 36;
				ctx.fill(thX, thY, thX + thW, thY + thH, 0xFF0A0D14);
				Identifier thumbTex = getOrCreateGmodThumb(bot);
				if (thumbTex != null && bot.thumbnail != null) {
					float asp = (float) bot.thumbnail.getWidth() / (float) Math.max(1, bot.thumbnail.getHeight());
					drawContainedTexture(ctx, thumbTex, thX + 1, thY + 1, thW - 2, thH - 2, asp);
				}
				drawBorder(ctx, thX, thY, thW, thH, 0xFF2C364C);

				int tx = thX + thW + 8;
				int maxTextW = iw - (tx - ix) - 76;
				String title = bot.displayName + (bot.alreadyImported ? tr("gui.nextbot_loader.gmod.already_imported") : "");
				ctx.drawTextWithShadow(this.textRenderer, truncateText(title, maxTextW), tx, iy + 8, 0xFFFFFFFF);
				String meta = "§b" + bot.formatSummary + " §7• " + bot.sourceLabel;
				ctx.drawTextWithShadow(this.textRenderer, truncateText(meta, maxTextW), tx, iy + 22, 0xFF8EA4BF);

				int impW = 64;
				int impX = ix + iw - impW - 6;
				int impY = iy + 12;
				boolean impHover = isHover(mouseX, mouseY, impX, impY, impW, 20) && inClip;
				ctx.fill(impX, impY, impX + impW, impY + 20, impHover ? 0xFF25A9FF : 0xFF1776BF);
				ctx.drawCenteredTextWithShadow(this.textRenderer,
					bot.alreadyImported ? tr("gui.nextbot_loader.gmod.update") : tr("gui.nextbot_loader.gmod.import"),
					impX + impW / 2, impY + 6, 0xFFFFFFFF);
				if (inClip) {
					hitboxes.add(new ButtonHitbox(impX, impY, impW, 20, () -> importSingleGmodBot(bot)));
				}
			}
			ctx.disableScissor();

			if (maxGmodScroll > 1f) {
				int sbX = contentX + contentW - 5;
				int thumbH = Math.max(20, (int) (listH * (listH / (float) totalH)));
				int thumbY = listTop + 2 + (int) ((listH - 4 - thumbH) * (gmodScroll / maxGmodScroll));
				ctx.fill(sbX, listTop + 2, sbX + 3, listTop + listH - 2, 0x44283145);
				ctx.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, 0xCC1F9CF0);
			}
		}

		int botY = listTop + listH + 6;
		final List<GmodWorkshopImporter.DiscoveredNextbot> toggleTarget = visibleFound;
		drawSmallButton(ctx, mouseX, mouseY, contentX, botY, 114, 22, tr("gui.nextbot_loader.gmod.select_toggle"), 0xFF222A3C, 0xFF303C56, () -> {
			synchronized (CACHED_GMOD_FOUND) {
				boolean anyUnselected = false;
				for (GmodWorkshopImporter.DiscoveredNextbot b : toggleTarget) {
					if (!b.selected) { anyUnselected = true; break; }
				}
				for (GmodWorkshopImporter.DiscoveredNextbot b : toggleTarget) {
					b.selected = anyUnselected;
				}
			}
		});

		String impAllLbl = cachedGmodImporting
			? tr("gui.nextbot_loader.gmod.importing")
			: tr("gui.nextbot_loader.gmod.import_selected", selectedCount);
		drawSmallButton(ctx, mouseX, mouseY, contentX + 122, botY, 240, 22, impAllLbl,
			selectedCount > 0 ? 0xFF1576C2 : 0xFF1F2736,
			selectedCount > 0 ? 0xFF1F9CF0 : 0xFF273144,
			this::importSelectedGmodBots);

		drawSmallButton(ctx, mouseX, mouseY, contentX + contentW - 116, botY, 116, 22, tr("gui.nextbot_loader.gmod.to_nextbots"), 0xFF232C3F, 0xFF32405C,
			() -> switchTab(Tab.NEXTBOTS));
	}

	private static boolean matchesQuery(String queryLower, String... fields) {
		if (queryLower == null || queryLower.isEmpty()) return true;
		for (String f : fields) {
			if (f != null && f.toLowerCase(Locale.ROOT).contains(queryLower)) {
				return true;
			}
		}
		return false;
	}

	private void openGmodFolderDialog() {
		if (!dialogOpen.compareAndSet(false, true)) return;
		setGmodStatusKey("gui.nextbot_loader.gmod.status.pick_folder", 0xFFFFD060);
		String dialogTitle = tr("gui.nextbot_loader.gmod.dialog_title");
		Thread t = new Thread(() -> {
			try {
				String initPath = gmodPathField != null && !gmodPathField.getText().isBlank()
					? gmodPathField.getText().trim()
					: (!cachedDetectedGmodDirs.isEmpty() ? cachedDetectedGmodDirs.get(0).toString() : "C:\\Program Files (x86)\\Steam\\");
				String chosen = TinyFileDialogs.tinyfd_selectFolderDialog(
					dialogTitle,
					initPath
				);
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null && chosen != null && !chosen.isBlank()) {
					mc.execute(() -> {
						cachedGmodPath = chosen;
						if (gmodPathField != null) gmodPathField.setText(chosen);
						startGmodScan(Path.of(chosen));
					});
				}
			} catch (Throwable err) {
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null) {
					mc.execute(() -> setGmodStatusKey("gui.nextbot_loader.gmod.status.dialog_unavailable", 0xFFFFC145));
				}
			} finally {
				dialogOpen.set(false);
			}
		}, "nextbotloader-gmod-folder-picker");
		t.setDaemon(true);
		t.start();
	}

	private void startGmodScan(Path targetPath) {
		if (cachedGmodScanning || cachedGmodImporting) return;
		cachedGmodScanning = true;
		gmodScroll = 0f;
		cachedGmodScroll = 0f;
		destroyGmodThumbnails();
		synchronized (CACHED_GMOD_FOUND) {
			CACHED_GMOD_FOUND.clear();
		}

		cachedGmodPath = targetPath.toAbsolutePath().toString();
		NextbotConfigManager.getSettings().lastGmodWorkshopDir = cachedGmodPath;
		NextbotConfigManager.save();

		setGmodStatusKey("gui.nextbot_loader.gmod.status.scanning_target", 0xFFFFD060, targetPath.getFileName());

		Thread t = new Thread(() -> {
			try {
				GmodWorkshopImporter.ScanResult res = GmodWorkshopImporter.scanPath(targetPath, (done, total, foundCount, skip3d) ->
					setGmodStatusKey("gui.nextbot_loader.gmod.status.scanning_progress", 0xFFFFD060, done, total, foundCount)
				);

				synchronized (CACHED_GMOD_FOUND) {
					CACHED_GMOD_FOUND.clear();
					CACHED_GMOD_FOUND.addAll(res.found);
				}

				if (res.error != null) {
					setGmodStatusRaw(res.error, 0xFFFF5E6C);
				} else if (res.found.isEmpty()) {
					setGmodStatusKey("gui.nextbot_loader.gmod.status.none_found", 0xFFFFC145, res.scannedSources);
				} else {
					setGmodStatusKey("gui.nextbot_loader.gmod.status.found", 0xFF39E58C, res.found.size());
				}
			} catch (Exception e) {
				setGmodStatusKey("gui.nextbot_loader.gmod.status.scan_error", 0xFFFF5E6C, e.getMessage());
			} finally {
				cachedGmodScanning = false;
			}
		}, "nextbotloader-gmod-scanner");
		t.setDaemon(true);
		t.start();
	}

	private void importSingleGmodBot(GmodWorkshopImporter.DiscoveredNextbot bot) {
		if (cachedGmodImporting || cachedGmodScanning) return;
		cachedGmodImporting = true;
		setGmodStatusKey("gui.nextbot_loader.gmod.status.importing_one", 0xFFFFD060, bot.displayName);
		Thread t = new Thread(() -> {
			try {
				NextbotProfile p = GmodWorkshopImporter.importNextbot(bot);
				NextbotMediaManager.invalidate(p.mediaPath);
				NextbotAudioManager.invalidate(p.soundPath);
				setGmodStatusKey("gui.nextbot_loader.gmod.status.imported_one", 0xFF39E58C, p.displayName);
			} catch (Exception e) {
				setGmodStatusKey("gui.nextbot_loader.gmod.status.import_error", 0xFFFF5E6C, bot.displayName, e.getMessage());
			} finally {
				cachedGmodImporting = false;
			}
		}, "nextbotloader-gmod-import-one");
		t.setDaemon(true);
		t.start();
	}

	private void importSelectedGmodBots() {
		if (cachedGmodImporting || cachedGmodScanning) return;
		List<GmodWorkshopImporter.DiscoveredNextbot> toImport = new ArrayList<>();
		synchronized (CACHED_GMOD_FOUND) {
			for (GmodWorkshopImporter.DiscoveredNextbot b : CACHED_GMOD_FOUND) {
				if (b.selected) toImport.add(b);
			}
		}
		if (toImport.isEmpty()) {
			setGmodStatusKey("gui.nextbot_loader.gmod.status.select_at_least_one", 0xFFFFC145);
			return;
		}

		cachedGmodImporting = true;
		setGmodStatusKey("gui.nextbot_loader.gmod.status.importing_batch", 0xFFFFD060, 0, toImport.size());

		Thread t = new Thread(() -> {
			int ok = 0;
			int fail = 0;
			for (GmodWorkshopImporter.DiscoveredNextbot bot : toImport) {
				try {
					NextbotProfile p = GmodWorkshopImporter.importNextbot(bot);
					NextbotMediaManager.invalidate(p.mediaPath);
					NextbotAudioManager.invalidate(p.soundPath);
					ok++;
				} catch (Exception e) {
					NextbotLoaderMod.LOGGER.error("Failed to import GMod nextbot {}", bot.displayName, e);
					fail++;
				}
				setGmodStatusKey("gui.nextbot_loader.gmod.status.importing_batch", 0xFFFFD060, ok + fail, toImport.size());
			}
			if (fail == 0) {
				setGmodStatusKey("gui.nextbot_loader.gmod.status.imported_batch_ok", ok > 0 ? 0xFF39E58C : 0xFFFF5E6C, ok);
			} else {
				setGmodStatusKey("gui.nextbot_loader.gmod.status.imported_batch_partial", ok > 0 ? 0xFF39E58C : 0xFFFF5E6C, ok, fail);
			}
			cachedGmodImporting = false;
		}, "nextbotloader-gmod-import-batch");
		t.setDaemon(true);
		t.start();
	}

	private void renderAddCustomTab(DrawContext ctx, int mouseX, int mouseY) {
		int leftColW = contentW - 154;
		int fieldX = contentX + 6;
		int browseW = 62;
		boolean isEditing = editingProfileId != null;
		int oy = isEditing ? 18 : 0;

		if (isEditing) {
			ctx.fill(contentX, contentY, contentX + contentW, contentY + 16, 0xFF19273D);
			drawBorder(ctx, contentX, contentY, contentW, 16, 0xFF2C5080);
			ctx.drawTextWithShadow(this.textRenderer,
				tr("gui.nextbot_loader.custom.editing_banner", truncateText(nameField.getText(), contentW - 180)),
				contentX + 6, contentY + 4, 0xFFFFFFFF);
			if (editingBuiltin) {
				drawSmallButton(ctx, mouseX, mouseY, contentX + contentW - 134, contentY + 1, 70, 14, tr("gui.nextbot_loader.custom.reset"), 0xFF3D2A24, 0xFF5E3B30, () -> {
					NextbotConfigManager.resetBuiltinObunga();
					cancelEditMode();
					switchTab(Tab.NEXTBOTS);
				});
			}
			drawSmallButton(ctx, mouseX, mouseY, contentX + contentW - 60, contentY + 1, 58, 14, tr("gui.nextbot_loader.custom.cancel"), 0xFF282E40, 0xFF3B4560, () -> {
				cancelEditMode();
				switchTab(Tab.NEXTBOTS);
			});
		}

		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.name_label"), fieldX, contentY + 6 + oy, 0xFFCBD6E6);
		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.sprite_label"), fieldX, contentY + 42 + oy, 0xFFCBD6E6);
		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.sound_label"), fieldX, contentY + 78 + oy, 0xFFCBD6E6);

		String browseLbl = tr("gui.nextbot_loader.custom.browse");
		int medBrowseX = fieldX + (leftColW - 76) + 4;
		drawSmallButton(ctx, mouseX, mouseY, medBrowseX, contentY + 54 + oy, browseW, 18, browseLbl, 0xFF26334D, 0xFF344970,
			this::openMediaFileDialog);

		int sndBrowseX = fieldX + (leftColW - 76 - 36) + 4;
		drawSmallButton(ctx, mouseX, mouseY, sndBrowseX, contentY + 90 + oy, browseW, 18, browseLbl, 0xFF26334D, 0xFF344970,
			this::openSoundFileDialog);

		int playX = sndBrowseX + browseW + 4;
		drawSmallButton(ctx, mouseX, mouseY, playX, contentY + 90 + oy, 32, 18, "▶", 0xFF1F4A38, 0xFF296E50, () -> {
			String sp = soundField.getText().trim();
			if (sp.isEmpty()) {
				setStatus(tr("gui.nextbot_loader.custom.status.no_sound"), 0xFFFFC145);
			} else {
				NextbotAudioManager.playPreview(sp);
				setStatus(tr("gui.nextbot_loader.custom.status.playing_preview"), 0xFF39E58C);
			}
		});

		int slY1 = contentY + 116 + oy;
		int slW = (leftColW - 18) / 2;
		int slX1 = fieldX;
		int slX2 = fieldX + slW + 8;

		drawInlineSlider(ctx, mouseX, mouseY, "custom_speed",
			tr("gui.nextbot_loader.custom.speed", String.format(Locale.ROOT, "%.2f", customSpeed)),
			slX1, slY1, slW, 18, (customSpeed - 0.25f) / 1.0f);

		drawInlineSlider(ctx, mouseX, mouseY, "custom_jump",
			tr("gui.nextbot_loader.custom.jump", String.format(Locale.ROOT, "%.2f", customJump)),
			slX2, slY1, slW, 18, (customJump - 0.40f) / 0.80f);

		int slY2 = slY1 + 22;
		drawInlineSlider(ctx, mouseX, mouseY, "custom_scale",
			tr("gui.nextbot_loader.custom.scale", String.format(Locale.ROOT, "%.1f", customScale)),
			slX1, slY2, slW, 18, (customScale - 1.2f) / 3.3f);

		drawInlineSlider(ctx, mouseX, mouseY, "custom_vol",
			tr("gui.nextbot_loader.custom.volume", Math.round(customVolume * 100f)),
			slX2, slY2, slW, 18, customVolume / 1.5f);

		int slY3 = slY2 + 22;
		drawInlineSlider(ctx, mouseX, mouseY, "custom_range",
			tr("gui.nextbot_loader.custom.range", String.format(Locale.ROOT, "%.0f", customRange)),
			slX1, slY3, slW, 18, (customRange - 12f) / 84f);

		String ikLabel = tr("gui.nextbot_loader.custom.instant_kill",
			customInstantKill ? tr("gui.nextbot_loader.custom.on") : tr("gui.nextbot_loader.custom.off"));
		drawSmallButton(ctx, mouseX, mouseY, slX2, slY3, slW, 18, ikLabel,
			customInstantKill ? 0xFF20382E : 0xFF382026,
			customInstantKill ? 0xFF2B4F3F : 0xFF522A33,
			() -> customInstantKill = !customInstantKill);

		int prevX = contentX + leftColW + 6;
		int prevY = contentY + 6 + oy;
		int prevW = 142;
		int prevH = 180 - oy;
		ctx.fill(prevX, prevY, prevX + prevW, prevY + prevH, 0xFF0E121B);
		drawBorder(ctx, prevX, prevY, prevW, prevH, 0xFF2D374E);
		ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_title"), prevX + prevW / 2, prevY + 6, 0xFF9DB0CA);

		String rawMedia = mediaField.getText().trim();
		if (!rawMedia.isEmpty()) {
			NextbotMediaManager.MediaHandle handle = NextbotMediaManager.resolveForRender(rawMedia);
			if (handle != null && handle.error != null) {
				ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_error"), prevX + prevW / 2, prevY + prevH / 2 - 10, 0xFFFF6677);
				ctx.drawCenteredTextWithShadow(this.textRenderer, truncateText(handle.error, prevW - 10), prevX + prevW / 2, prevY + prevH / 2 + 4, 0xFFFF99A2);
			} else if (handle != null && handle.loading) {
				ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_decoding"), prevX + prevW / 2, prevY + prevH / 2 - 4, 0xFFFFD060);
			} else if (handle != null && handle.textureId != null) {
				drawContainedTexture(ctx, handle.textureId, prevX + 8, prevY + 22, prevW - 16, prevH - 30, handle.aspectRatio);
			}
		} else {
			ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_hint1"), prevX + prevW / 2, prevY + prevH / 2 - 14, 0xFF607088);
			ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_hint2"), prevX + prevW / 2, prevY + prevH / 2 - 2, 0xFF607088);
			ctx.drawCenteredTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.custom.preview_hint3"), prevX + prevW / 2, prevY + prevH / 2 + 10, 0xFF607088);
		}

		int stY = contentY + contentH - 50;
		ctx.fill(contentX, stY, contentX + contentW, stY + 20, 0xFF141824);
		drawBorder(ctx, contentX, stY, contentW, 20, 0xFF242C3E);
		String shownStatus = statusMessage != null ? statusMessage : tr("gui.nextbot_loader.custom.status.default");
		ctx.drawTextWithShadow(this.textRenderer, truncateText(shownStatus, contentW - 12), contentX + 6, stY + 6, statusColor);

		int actY = stY + 24;
		int btnH = 24;
		String saveLbl = isEditing ? tr("gui.nextbot_loader.custom.save_changes") : tr("gui.nextbot_loader.custom.save");
		drawSmallButton(ctx, mouseX, mouseY, contentX, actY, 156, btnH, saveLbl, 0xFF253752, 0xFF334D73,
			() -> saveCustomOrEditedNextbot(false));
		drawSmallButton(ctx, mouseX, mouseY, contentX + 164, actY, 194, btnH, tr("gui.nextbot_loader.custom.save_and_spawn"), 0xFFD92B4B, 0xFFFF4666,
			() -> saveCustomOrEditedNextbot(true));
		drawSmallButton(ctx, mouseX, mouseY, contentX + contentW - 120, actY, 120, btnH, tr("gui.nextbot_loader.custom.media_folder"), 0xFF1F2536, 0xFF2E3850,
			() -> Util.getOperatingSystem().open(NextbotConfigManager.getMediaDir()));
	}

	private void renderSettingsTab(DrawContext ctx, int mouseX, int mouseY) {
		ModSettings s = NextbotConfigManager.getSettings();
		int colW = (contentW - 10) / 2;
		int rowH = 24;
		int pitch = 27;
		int r0 = contentY + 2;

		drawSettingToggle(ctx, mouseX, mouseY, contentX, r0, colW, rowH,
			tr("gui.nextbot_loader.settings.ragdoll.title"), tr("gui.nextbot_loader.settings.ragdoll.desc"), s.ragdollEnabled, () -> {
				s.ragdollEnabled = !s.ragdollEnabled;
				NextbotConfigManager.save();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX + colW + 10, r0, colW, rowH,
			tr("gui.nextbot_loader.settings.deathcam.title"), tr("gui.nextbot_loader.settings.deathcam.desc"), s.sourceDeathCamera, () -> {
				s.sourceDeathCamera = !s.sourceDeathCamera;
				NextbotConfigManager.save();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX, r0 + pitch, colW, rowH,
			tr("gui.nextbot_loader.settings.flatline.title"), tr("gui.nextbot_loader.settings.flatline.desc"), s.flatlineSoundEnabled, () -> {
				s.flatlineSoundEnabled = !s.flatlineSoundEnabled;
				NextbotConfigManager.save();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX + colW + 10, r0 + pitch, colW, rowH,
			tr("gui.nextbot_loader.settings.ecg_beeps.title"), tr("gui.nextbot_loader.settings.ecg_beeps.desc"), s.cardiogramBeepsEnabled, () -> {
				s.cardiogramBeepsEnabled = !s.cardiogramBeepsEnabled;
				NextbotConfigManager.save();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX, r0 + pitch * 2, colW, rowH,
			tr("gui.nextbot_loader.settings.ecg_hud.title"), tr("gui.nextbot_loader.settings.ecg_hud.desc"), s.ecgHudEnabled, () -> {
				s.ecgHudEnabled = !s.ecgHudEnabled;
				NextbotConfigManager.save();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX + colW + 10, r0 + pitch * 2, colW, rowH,
			tr("gui.nextbot_loader.settings.bhop.title"), tr("gui.nextbot_loader.settings.bhop.desc"), s.sourceBhopPhysics, () -> {
				s.sourceBhopPhysics = !s.sourceBhopPhysics;
				NextbotConfigManager.save();
				syncSettingsToServer();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX, r0 + pitch * 3, colW, rowH,
			tr("gui.nextbot_loader.settings.kill_creative.title"), tr("gui.nextbot_loader.settings.kill_creative.desc"), s.killCreativePlayers, () -> {
				s.killCreativePlayers = !s.killCreativePlayers;
				NextbotConfigManager.save();
				syncSettingsToServer();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX + colW + 10, r0 + pitch * 3, colW, rowH,
			tr("gui.nextbot_loader.settings.ragdoll_any.title"), tr("gui.nextbot_loader.settings.ragdoll_any.desc"), s.ragdollOnAnyDeath, () -> {
				s.ragdollOnAnyDeath = !s.ragdollOnAnyDeath;
				NextbotConfigManager.save();
				syncSettingsToServer();
			});

		drawSettingToggle(ctx, mouseX, mouseY, contentX, r0 + pitch * 4, contentW, rowH,
			tr("gui.nextbot_loader.settings.proximity_fear.title"), tr("gui.nextbot_loader.settings.proximity_fear.desc"), s.proximityFearEffect, () -> {
				s.proximityFearEffect = !s.proximityFearEffect;
				NextbotConfigManager.save();
			});

		int slY = r0 + pitch * 5 + 4;
		drawInlineSlider(ctx, mouseX, mouseY, "global_vol",
			tr("gui.nextbot_loader.settings.global_vol", Math.round(s.globalVolume * 100f)),
			contentX, slY, colW, 20, s.globalVolume / 1.5f);

		drawInlineSlider(ctx, mouseX, mouseY, "ragdoll_force",
			tr("gui.nextbot_loader.settings.ragdoll_force", String.format(Locale.ROOT, "%.2f", s.ragdollForceMultiplier)),
			contentX + colW + 10, slY, colW, 20, (s.ragdollForceMultiplier - 0.5f) / 2.0f);

		int testY = slY + 26;
		drawSmallButton(ctx, mouseX, mouseY, contentX, testY, 220, 24,
			tr("gui.nextbot_loader.settings.test_btn"), 0xFFD92B4B, 0xFFFF4666,
			() -> SourceDeathManager.triggerPreviewTest(this.client));

		drawSmallButton(ctx, mouseX, mouseY, contentX + 230, testY, 150, 24,
			tr("gui.nextbot_loader.settings.clear_ragdolls"), 0xFF232A3C, 0xFF333F59,
			SourceDeathManager::clearAll);

		ctx.drawTextWithShadow(this.textRenderer, tr("gui.nextbot_loader.settings.clear_cmd"),
			contentX, testY + 30, 0xFF7D8DA6);
	}

	private void drawSettingToggle(
		DrawContext ctx, int mouseX, int mouseY,
		int x, int y, int w, int h,
		String title, String subtitle, boolean value, Runnable onToggle
	) {
		boolean hover = isHover(mouseX, mouseY, x, y, w, h);
		ctx.fill(x, y, x + w, y + h, hover ? 0xFF1D2333 : 0xFF161B27);
		drawBorder(ctx, x, y, w, h, hover ? 0xFF42506E : 0xFF252D3F);

		ctx.drawTextWithShadow(this.textRenderer, truncateText(title, w - 50), x + 8, y + 3, 0xFFFFFFFF);
		ctx.drawTextWithShadow(this.textRenderer, truncateText(subtitle, w - 52), x + 8, y + 13, 0xFF7B8CA6);

		int swW = 32;
		int swH = 12;
		int swX = x + w - swW - 8;
		int swY = y + (h - swH) / 2;
		ctx.fill(swX, swY, swX + swW, swY + swH, value ? 0xFF28C973 : 0xFF363E52);
		int knobX = value ? (swX + swW - 10) : (swX + 2);
		ctx.fill(knobX, swY + 2, knobX + 8, swY + swH - 2, 0xFFFFFFFF);

		hitboxes.add(new ButtonHitbox(x, y, w, h, onToggle));
	}

	private void drawInlineSlider(
		DrawContext ctx, int mouseX, int mouseY,
		String sliderId, String label,
		int x, int y, int w, int h, float normalized
	) {
		float clamped = Math.max(0f, Math.min(1f, normalized));
		boolean hover = isHover(mouseX, mouseY, x, y, w, h) || sliderId.equals(activeSlider);
		ctx.fill(x, y, x + w, y + h, 0xFF121622);
		int fillW = Math.round(clamped * (w - 2));
		ctx.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, hover ? 0xCCFF4566 : 0xAA9E253D);
		drawBorder(ctx, x, y, w, h, hover ? 0xFFFF4566 : 0xFF2B3449);
		ctx.drawCenteredTextWithShadow(this.textRenderer, label, x + w / 2, y + (h - 8) / 2, 0xFFFFFFFF);

		hitboxes.add(new ButtonHitbox(x, y, w, h, () -> {
			activeSlider = sliderId;
			activeSliderX = x;
			activeSliderW = Math.max(1, w);
			applySliderValue(sliderId, (float) ((mouseX - x) / (double) w));
		}));
	}

	private void applySliderValue(String id, float t) {
		t = Math.max(0f, Math.min(1f, t));
		ModSettings s = NextbotConfigManager.getSettings();
		switch (id) {
			case "spawn_dist" -> spawnDistance = 4f + t * 28f;
			case "custom_speed" -> customSpeed = 0.25f + t * 1.0f;
			case "custom_jump" -> customJump = 0.40f + t * 0.80f;
			case "custom_scale" -> customScale = 1.2f + t * 3.3f;
			case "custom_vol" -> customVolume = t * 1.5f;
			case "custom_range" -> customRange = 12f + t * 84f;
			case "global_vol" -> s.globalVolume = t * 1.5f;
			case "ragdoll_force" -> {
				s.ragdollForceMultiplier = 0.5f + t * 2.0f;
				syncSettingsToServer();
			}
		}
	}

	private void drawSmallButton(
		DrawContext ctx, int mouseX, int mouseY,
		int x, int y, int w, int h,
		String label, int bg, int bgHover, Runnable onClick
	) {
		boolean hover = isHover(mouseX, mouseY, x, y, w, h);
		ctx.fill(x, y, x + w, y + h, hover ? bgHover : bg);
		drawBorder(ctx, x, y, w, h, hover ? 0x66FFFFFF : 0x33FFFFFF);
		ctx.drawCenteredTextWithShadow(this.textRenderer, label, x + w / 2, y + (h - 8) / 2, 0xFFFFFFFF);
		hitboxes.add(new ButtonHitbox(x, y, w, h, onClick));
	}

	private void drawContainedTexture(DrawContext ctx, Identifier tex, int x, int y, int boxW, int boxH, float aspect) {
		float safeAspect = (aspect > 0.15f && aspect < 4.0f) ? aspect : 1.0f;
		int drawW = boxW;
		int drawH = Math.round(drawW / safeAspect);
		if (drawH > boxH) {
			drawH = boxH;
			drawW = Math.round(drawH * safeAspect);
		}
		int dx = x + (boxW - drawW) / 2;
		int dy = y + (boxH - drawH) / 2;
		ctx.drawTexture(RenderPipelines.GUI_TEXTURED, tex, dx, dy, 0f, 0f, drawW, drawH, drawW, drawH);
	}

	private void drawBorder(DrawContext ctx, int x, int y, int w, int h, int color) {
		ctx.fill(x, y, x + w, y + 1, color);
		ctx.fill(x, y + h - 1, x + w, y + h, color);
		ctx.fill(x, y, x + 1, y + h, color);
		ctx.fill(x + w - 1, y, x + w, y + h, color);
	}

	private boolean isHover(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx <= x + w && my >= y && my <= y + h;
	}

	private String truncateText(String s, int maxWidth) {
		if (s == null) return "";
		if (this.textRenderer.getWidth(s) <= maxWidth) return s;
		String out = s;
		while (out.length() > 1 && this.textRenderer.getWidth(out + "...") > maxWidth) {
			out = out.substring(0, out.length() - 1);
		}
		return out + "...";
	}

	private String buildFormatBadge(NextbotProfile p) {
		if (p.builtin && "builtin:obunga".equals(p.mediaPath)) return "§eBUILTIN §7• PNG + MP3";
		String mExt = extBadge(p.mediaPath, "IMG");
		String sExt = p.soundPath == null || p.soundPath.isBlank() ? "NONE" : extBadge(p.soundPath, "SND");
		if (p.builtin) return "§eBUILTIN §7• " + mExt + " + " + sExt;
		if (p.id != null && p.id.startsWith("gmod_")) {
			return "§bGMOD §7• " + mExt + " + " + sExt;
		}
		return "§aCUSTOM §7• " + mExt + " + " + sExt;
	}

	private String extBadge(String path, String def) {
		if (path == null) return def;
		if (path.startsWith("builtin:")) return "BUILTIN";
		int dot = path.lastIndexOf('.');
		if (dot < 0 || dot >= path.length() - 1) return def;
		return path.substring(dot + 1).toUpperCase(Locale.ROOT);
	}

	private int countActiveNextbots() {
		if (this.client == null || this.client.world == null) return 0;
		int c = 0;
		for (Entity e : this.client.world.getEntities()) {
			if (e instanceof NextbotEntity && e.isAlive()) c++;
		}
		return c;
	}

	private void spawnNextbot(NextbotProfile profile, int count) {
		syncSettingsToServer();
		if (ClientPlayNetworking.canSend(NextbotNetworking.SpawnNextbotPayload.ID)) {
			ClientPlayNetworking.send(NextbotNetworking.SpawnNextbotPayload.fromProfile(profile, spawnDistance, Math.max(1, Math.min(50, count))));
		}
	}

	private void spawnRandomNextbots() {
		List<NextbotProfile> pool = NextbotConfigManager.getAllProfiles();
		if (pool.isEmpty()) return;
		int count = getEffectiveSpawnCount();
		if (pool.size() == 1) {
			spawnNextbot(pool.get(0), count);
			return;
		}
		syncSettingsToServer();
		if (!ClientPlayNetworking.canSend(NextbotNetworking.SpawnNextbotPayload.ID)) return;

		if (count == 1) {
			NextbotProfile picked = pool.get(RANDOM.nextInt(pool.size()));
			ClientPlayNetworking.send(NextbotNetworking.SpawnNextbotPayload.fromProfile(picked, spawnDistance, 1, 0f, 0f, true));
			if (this.client != null && this.client.player != null) {
				this.client.player.sendMessage(Text.translatable("chat.nextbot_loader.spawned_random_one", picked.displayName), true);
			}
			return;
		}

		// Pick varied random Nextbots (shuffle without repeats until exhausted) and spread them in a clean formation
		List<NextbotProfile> bag = new ArrayList<>(pool);
		Collections.shuffle(bag, RANDOM);
		int bagIdx = 0;
		int perRow = Math.min(count, 5);
		for (int i = 0; i < count; i++) {
			if (bagIdx >= bag.size()) {
				Collections.shuffle(bag, RANDOM);
				bagIdx = 0;
			}
			NextbotProfile picked = bag.get(bagIdx++);
			int row = i / perRow;
			int col = i % perRow;
			int botsInThisRow = Math.min(perRow, count - row * perRow);
			float lat = (float) ((col - (botsInThisRow - 1) * 0.5) * 1.85 + ((row & 1) == 1 ? 0.55 : 0.0));
			float fwd = (float) (row * 1.9);
			ClientPlayNetworking.send(NextbotNetworking.SpawnNextbotPayload.fromProfile(picked, spawnDistance, 1, lat, fwd, true));
		}
		if (this.client != null && this.client.player != null) {
			this.client.player.sendMessage(Text.translatable("chat.nextbot_loader.spawned_random_many", count), true);
		}
	}

	private void clearAllNextbots() {
		if (ClientPlayNetworking.canSend(NextbotNetworking.ClearNextbotsPayload.ID)) {
			ClientPlayNetworking.send(new NextbotNetworking.ClearNextbotsPayload(true));
		}
	}

	private void syncSettingsToServer() {
		ModSettings s = NextbotConfigManager.getSettings();
		if (ClientPlayNetworking.canSend(NextbotNetworking.SyncServerSettingsPayload.ID)) {
			ClientPlayNetworking.send(new NextbotNetworking.SyncServerSettingsPayload(
				s.sourceBhopPhysics,
				s.killCreativePlayers,
				s.ragdollOnAnyDeath,
				s.ragdollForceMultiplier
			));
		}
	}

	private void openMediaFileDialog() {
		if (!dialogOpen.compareAndSet(false, true)) return;
		setStatus(tr("gui.nextbot_loader.custom.status.pick_sprite"), 0xFFFFD060);
		String dialogTitle = tr("gui.nextbot_loader.custom.dialog.sprite_title");
		String filterDesc = tr("gui.nextbot_loader.custom.dialog.sprite_filter");
		Thread t = new Thread(() -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				PointerBuffer filters = stack.mallocPointer(10);
				filters.put(stack.UTF8("*.png"));
				filters.put(stack.UTF8("*.jpg"));
				filters.put(stack.UTF8("*.jpeg"));
				filters.put(stack.UTF8("*.gif"));
				filters.put(stack.UTF8("*.mp4"));
				filters.put(stack.UTF8("*.vtf"));
				filters.put(stack.UTF8("*.bmp"));
				filters.put(stack.UTF8("*.webp"));
				filters.put(stack.UTF8("*.mov"));
				filters.put(stack.UTF8("*.webm"));
				filters.flip();

				String selected = TinyFileDialogs.tinyfd_openFileDialog(
					dialogTitle,
					NextbotConfigManager.getMediaDir().toAbsolutePath() + "\\",
					filters,
					filterDesc,
					false
				);
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null && selected != null && !selected.isBlank()) {
					mc.execute(() -> {
						mediaField.setText(selected);
						if (nameField.getText().isBlank()) {
							nameField.setText(stripExtension(Path.of(selected).getFileName().toString()));
						}
						setStatus(tr("gui.nextbot_loader.custom.status.sprite_selected", Path.of(selected).getFileName()), 0xFF39E58C);
					});
				}
			} catch (Throwable err) {
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null) {
					mc.execute(() -> setStatus(tr("gui.nextbot_loader.custom.status.dialog_unavailable"), 0xFFFFC145));
				}
			} finally {
				dialogOpen.set(false);
			}
		}, "nextbotloader-sprite-picker");
		t.setDaemon(true);
		t.start();
	}

	private void openSoundFileDialog() {
		if (!dialogOpen.compareAndSet(false, true)) return;
		setStatus(tr("gui.nextbot_loader.custom.status.pick_sound"), 0xFFFFD060);
		String dialogTitle = tr("gui.nextbot_loader.custom.dialog.sound_title");
		String filterDesc = tr("gui.nextbot_loader.custom.dialog.sound_filter");
		Thread t = new Thread(() -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				PointerBuffer filters = stack.mallocPointer(9);
				filters.put(stack.UTF8("*.mp3"));
				filters.put(stack.UTF8("*.ogg"));
				filters.put(stack.UTF8("*.wav"));
				filters.put(stack.UTF8("*.mp4"));
				filters.put(stack.UTF8("*.m4a"));
				filters.put(stack.UTF8("*.flac"));
				filters.put(stack.UTF8("*.aac"));
				filters.put(stack.UTF8("*.opus"));
				filters.put(stack.UTF8("*.aiff"));
				filters.flip();

				String selected = TinyFileDialogs.tinyfd_openFileDialog(
					dialogTitle,
					NextbotConfigManager.getMediaDir().toAbsolutePath() + "\\",
					filters,
					filterDesc,
					false
				);
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null && selected != null && !selected.isBlank()) {
					mc.execute(() -> {
						soundField.setText(selected);
						setStatus(tr("gui.nextbot_loader.custom.status.sound_selected", Path.of(selected).getFileName()), 0xFF39E58C);
					});
				}
			} catch (Throwable err) {
				MinecraftClient mc = MinecraftClient.getInstance();
				if (mc != null) {
					mc.execute(() -> setStatus(tr("gui.nextbot_loader.custom.status.dialog_unavailable"), 0xFFFFC145));
				}
			} finally {
				dialogOpen.set(false);
			}
		}, "nextbotloader-sound-picker");
		t.setDaemon(true);
		t.start();
	}

	private void saveCustomOrEditedNextbot(boolean spawnImmediately) {
		String rawName = nameField.getText().trim();
		String rawMedia = mediaField.getText().trim();
		String rawSound = soundField.getText().trim();

		if (rawMedia.isEmpty()) {
			setStatus(tr("gui.nextbot_loader.custom.status.need_sprite"), 0xFFFF5E6C);
			return;
		}

		try {
			String storedMedia;
			if (rawMedia.startsWith("builtin:")) {
				storedMedia = rawMedia;
			} else {
				Path mediaFile = NextbotConfigManager.resolveMediaPath(rawMedia);
				if (mediaFile == null || !Files.isRegularFile(mediaFile)) {
					setStatus(tr("gui.nextbot_loader.custom.status.sprite_missing", rawMedia), 0xFFFF5E6C);
					return;
				}
				if (rawName.isEmpty()) {
					rawName = stripExtension(mediaFile.getFileName().toString());
				}
				storedMedia = NextbotConfigManager.importMediaFile(mediaFile, "img_" + rawName);
			}

			if (rawName.isEmpty()) {
				rawName = "Nextbot";
			}

			String storedSound = "";
			if (!rawSound.isEmpty()) {
				if (rawSound.startsWith("builtin:")) {
					storedSound = rawSound;
				} else {
					Path sndFile = NextbotConfigManager.resolveMediaPath(rawSound);
					if (sndFile == null || !Files.isRegularFile(sndFile)) {
						setStatus(tr("gui.nextbot_loader.custom.status.sound_missing", rawSound), 0xFFFF5E6C);
						return;
					}
					storedSound = NextbotConfigManager.importMediaFile(sndFile, "snd_" + rawName);
				}
			}

			boolean wasEditing = editingProfileId != null;
			NextbotProfile p = new NextbotProfile();
			p.id = wasEditing ? editingProfileId : NextbotProfile.makeCustomId(rawName);
			p.displayName = rawName;
			p.subtitle = wasEditing ? editingSubtitle : "Custom Nextbot";
			p.builtin = wasEditing && editingBuiltin;
			p.mediaPath = storedMedia;
			p.soundPath = storedSound;
			p.speed = customSpeed;
			p.jumpStrength = customJump;
			p.height = customScale;
			p.width = customScale * 0.78f;
			p.soundVolume = customVolume;
			p.soundRange = customRange;
			p.instantKill = customInstantKill;
			p.killRadius = Math.max(1.45f, customScale * 0.62f);
			p.accentColor = wasEditing ? editingAccentColor : 0xFF39D9FF;
			p.favorite = wasEditing && editingFavorite;

			NextbotConfigManager.addCustomProfile(p);
			NextbotMediaManager.invalidate(p.mediaPath);
			NextbotAudioManager.invalidate(p.soundPath);

			cancelEditMode();
			setStatus(wasEditing
				? tr("gui.nextbot_loader.custom.status.updated", p.displayName)
				: tr("gui.nextbot_loader.custom.status.created", p.displayName), 0xFF39E58C);

			if (spawnImmediately) {
				spawnNextbot(p, 1);
				this.close();
			} else {
				switchTab(Tab.NEXTBOTS);
			}
		} catch (Exception e) {
			setStatus(tr("gui.nextbot_loader.custom.status.save_error", e.getMessage()), 0xFFFF5E6C);
		}
	}

	@Override
	public boolean mouseClicked(Click click, boolean doubled) {
		if (click.button() == 0) {
			for (int i = hitboxes.size() - 1; i >= 0; i--) {
				ButtonHitbox hb = hitboxes.get(i);
				if (hb.contains(click.x(), click.y())) {
					hb.action().run();
					return true;
				}
			}
		} else if (NextbotLoaderClient.OPEN_MENU_KEY != null && NextbotLoaderClient.OPEN_MENU_KEY.matchesMouse(click)) {
			this.close();
			return true;
		}
		return super.mouseClicked(click, doubled);
	}

	@Override
	public boolean mouseDragged(Click click, double deltaX, double deltaY) {
		if (activeSlider != null && click.button() == 0) {
			applySliderValue(activeSlider, (float) ((click.x() - activeSliderX) / (double) activeSliderW));
			return true;
		}
		return super.mouseDragged(click, deltaX, deltaY);
	}

	@Override
	public boolean mouseReleased(Click click) {
		if (activeSlider != null) {
			activeSlider = null;
			NextbotConfigManager.save();
			return true;
		}
		return super.mouseReleased(click);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
		if (currentTab == Tab.NEXTBOTS && maxListScroll > 0f) {
			listScroll = Math.max(0f, Math.min(maxListScroll, listScroll - (float) verticalAmount * 22f));
			return true;
		}
		if (currentTab == Tab.GMOD_IMPORT && maxGmodScroll > 0f) {
			gmodScroll = Math.max(0f, Math.min(maxGmodScroll, gmodScroll - (float) verticalAmount * 22f));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
	}

	@Override
	public boolean keyPressed(KeyInput input) {
		if (NextbotLoaderClient.OPEN_MENU_KEY != null
			&& NextbotLoaderClient.OPEN_MENU_KEY.matchesKey(input)
			&& !(this.getFocused() instanceof TextFieldWidget)) {
			this.close();
			return true;
		}
		return super.keyPressed(input);
	}
}
