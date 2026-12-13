package com.nextbotloader.entity;

import com.nextbotloader.NextbotLoaderMod;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;

public final class ModEntities {
	public static final Identifier NEXTBOT_ID = Identifier.of(NextbotLoaderMod.MOD_ID, "nextbot");
	public static final RegistryKey<EntityType<?>> NEXTBOT_KEY = RegistryKey.of(RegistryKeys.ENTITY_TYPE, NEXTBOT_ID);

	public static final EntityType<NextbotEntity> NEXTBOT = Registry.register(
		Registries.ENTITY_TYPE,
		NEXTBOT_ID,
		EntityType.Builder.create(NextbotEntity::new, SpawnGroup.MONSTER)
			.dimensions(0.58f, 1.78f)
			.maxTrackingRange(128)
			.trackingTickInterval(1)
			.makeFireImmune()
			.dropsNothing()
			.build(NEXTBOT_KEY)
	);

	private ModEntities() {}

	public static void init() {
		FabricDefaultAttributeRegistry.register(NEXTBOT, NextbotEntity.createNextbotAttributes());
	}
}
