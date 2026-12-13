package com.nextbotloader.model;

import java.util.Locale;
import java.util.UUID;

/**
 * Definition of a built-in, GMod Workshop, or user-created Nextbot.
 */
public class NextbotProfile {
	public static final String BUILTIN_OBUNGA_ID = "obunga";

	public String id;
	public String displayName;
	public String subtitle;
	public boolean builtin;
	/**
	 * Either "builtin:obunga",
	 * a filename relative to config/nextbot_loader/media/,
	 * or an absolute filesystem path.
	 * Supports .png, .jpg, .jpeg, .bmp, .gif, .mp4, .vtf, .webp, .mov, .webm
	 */
	public String mediaPath;
	/**
	 * Either "builtin:obunga",
	 * a filename relative to config/nextbot_loader/media/,
	 * an absolute path, or "" (silent / extract from mp4).
	 * Supports .mp3, .ogg, .wav, .aiff, .au, .mp4, .m4a, .flac, .opus
	 */
	public String soundPath;
	public float speed;
	public float jumpStrength;
	public float width;
	public float height;
	public float soundVolume;
	public float soundRange;
	public boolean instantKill;
	public float killRadius;
	public int accentColor;
	public boolean favorite;

	public NextbotProfile() {
		this.id = "custom_" + UUID.randomUUID().toString().substring(0, 8);
		this.displayName = "Custom Nextbot";
		this.subtitle = "Custom";
		this.builtin = false;
		this.mediaPath = "";
		this.soundPath = "";
		this.speed = 0.62f;
		this.jumpStrength = 0.68f;
		this.width = 1.9f;
		this.height = 2.6f;
		this.soundVolume = 1.0f;
		this.soundRange = 46.0f;
		this.instantKill = true;
		this.killRadius = 1.65f;
		this.accentColor = 0xFFFF3B5C;
	}

	public static NextbotProfile createObunga() {
		NextbotProfile p = new NextbotProfile();
		p.id = BUILTIN_OBUNGA_ID;
		p.displayName = "Obunga";
		p.subtitle = "Classic Garry's Mod Nextbot";
		p.builtin = true;
		p.mediaPath = "builtin:obunga";
		p.soundPath = "builtin:obunga";
		p.speed = 0.66f;
		p.jumpStrength = 0.74f;
		p.width = 2.1f;
		p.height = 2.65f;
		p.soundVolume = 1.0f;
		p.soundRange = 50.0f;
		p.instantKill = true;
		p.killRadius = 1.70f;
		p.accentColor = 0xFFFF3355;
		return p;
	}

	public NextbotProfile copy() {
		NextbotProfile p = new NextbotProfile();
		p.id = this.id;
		p.displayName = this.displayName;
		p.subtitle = this.subtitle;
		p.builtin = this.builtin;
		p.mediaPath = this.mediaPath;
		p.soundPath = this.soundPath;
		p.speed = this.speed;
		p.jumpStrength = this.jumpStrength;
		p.width = this.width;
		p.height = this.height;
		p.soundVolume = this.soundVolume;
		p.soundRange = this.soundRange;
		p.instantKill = this.instantKill;
		p.killRadius = this.killRadius;
		p.accentColor = this.accentColor;
		p.favorite = this.favorite;
		return p;
	}

	public static String makeCustomId(String name) {
		String base = (name == null ? "" : name.toLowerCase(Locale.ROOT))
			.replaceAll("[^a-z0-9]+", "_")
			.replaceAll("^_+|_+$", "");
		if (base.isEmpty()) base = "bot";
		if (base.length() > 18) base = base.substring(0, 18);
		return "custom_" + base + "_" + UUID.randomUUID().toString().substring(0, 6);
	}
}
