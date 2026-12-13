package com.nextbotloader.sound;

import com.nextbotloader.NextbotLoaderMod;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

public final class ModSounds {
	public static final Identifier OBUNGA_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "obunga");
	public static final Identifier SOURCE_HEARTBEAT_BEEP_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "source_heartbeat_beep");
	public static final Identifier SOURCE_FLATLINE_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "source_flatline");
	public static final Identifier SOURCE_IMPACT_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "source_impact");
	public static final Identifier RAGDOLL_THUD_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "ragdoll_thud");

	public static final SoundEvent OBUNGA = register(OBUNGA_ID);
	public static final SoundEvent SOURCE_HEARTBEAT_BEEP = register(SOURCE_HEARTBEAT_BEEP_ID);
	public static final SoundEvent SOURCE_FLATLINE = register(SOURCE_FLATLINE_ID);
	public static final SoundEvent SOURCE_IMPACT = register(SOURCE_IMPACT_ID);
	public static final SoundEvent RAGDOLL_THUD = register(RAGDOLL_THUD_ID);

	private ModSounds() {}

	private static SoundEvent register(Identifier id) {
		return Registry.register(Registries.SOUND_EVENT, id, SoundEvent.of(id));
	}

	public static void init() {
		// Triggers static initialization
	}
}
