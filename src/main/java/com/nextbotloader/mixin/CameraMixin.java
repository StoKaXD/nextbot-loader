package com.nextbotloader.mixin;

import com.nextbotloader.client.ragdoll.PlayerRagdoll;
import com.nextbotloader.client.ragdoll.SourceDeathManager;
import com.nextbotloader.config.NextbotConfigManager;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {
	@Shadow protected abstract void setPos(double x, double y, double z);
	@Shadow protected abstract void setRotation(float yaw, float pitch);
	@Shadow public abstract float getYaw();
	@Shadow public abstract float getPitch();

	@Inject(method = "update", at = @At("TAIL"))
	private void nextbotloader$sourceDeathCamera(World area, Entity focusedEntity, boolean thirdPerson, boolean inverseView, float tickProgress, CallbackInfo ci) {
		if (!SourceDeathManager.isLocalDeathActive()) return;
		if (!NextbotConfigManager.getSettings().sourceDeathCamera) return;

		PlayerRagdoll ragdoll = SourceDeathManager.getLocalDeathRagdoll();
		if (ragdoll == null) return;

		float elapsed = SourceDeathManager.getLocalDeathElapsedSeconds();
		double desiredDist = Math.min(4.2, 0.85 + elapsed * 2.3);
		Vec3d anchor = ragdoll.getChestPos().add(0.0, 0.55, 0.0);

		double camYawRad = Math.toRadians(this.getYaw() + elapsed * 14.0);
		double backX = Math.sin(camYawRad);
		double backZ = -Math.cos(camYawRad);
		Vec3d desiredCamPos = anchor.add(backX * desiredDist, 1.05 + Math.min(0.6, elapsed * 0.35), backZ * desiredDist);

		Vec3d finalPos = desiredCamPos;
		if (area != null && focusedEntity != null) {
			HitResult hit = area.raycast(new RaycastContext(
				anchor,
				desiredCamPos,
				RaycastContext.ShapeType.VISUAL,
				RaycastContext.FluidHandling.NONE,
				focusedEntity
			));
			if (hit.getType() != HitResult.Type.MISS) {
				Vec3d dir = desiredCamPos.subtract(anchor);
				double dist = hit.getPos().distanceTo(anchor);
				if (dir.lengthSquared() > 1e-4 && dist > 0.35) {
					finalPos = anchor.add(dir.normalize().multiply(dist - 0.25));
				}
			}
		}

		Vec3d look = anchor.subtract(finalPos);
		double horiz = Math.sqrt(look.x * look.x + look.z * look.z);
		float lookYaw = (float) (Math.atan2(look.z, look.x) * (180.0 / Math.PI)) - 90.0f;
		float lookPitch = (float) -(Math.atan2(look.y, Math.max(1e-4, horiz)) * (180.0 / Math.PI));

		this.setPos(finalPos.x, finalPos.y, finalPos.z);
		this.setRotation(lookYaw, lookPitch);
	}
}
