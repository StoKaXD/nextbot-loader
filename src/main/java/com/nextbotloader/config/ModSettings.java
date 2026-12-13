package com.nextbotloader.config;

/**
 * Global settings for Nextbot Loader physics, ragdolls, and HL2 flatline audio.
 */
public class ModSettings {
	public boolean ragdollEnabled = true;
	public boolean sourceDeathCamera = true;
	public boolean flatlineSoundEnabled = true;
	public boolean cardiogramBeepsEnabled = true;
	public boolean ecgHudEnabled = true;
	public boolean proximityFearEffect = true;
	public boolean sourceBhopPhysics = true;
	public boolean killCreativePlayers = false;
	public boolean ragdollOnAnyDeath = false;
	public float globalVolume = 1.0f;
	public float ragdollForceMultiplier = 1.25f;
	public String lastGmodWorkshopDir = "";
}
