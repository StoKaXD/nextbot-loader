package com.nextbotloader.mixin;

import com.nextbotloader.client.ragdoll.SourceDeathManager;
import com.nextbotloader.config.NextbotConfigManager;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
	@Inject(method = "renderHand", at = @At("HEAD"), cancellable = true)
	private void nextbotloader$hideHandOnRagdollDeath(float tickProgress, boolean sleeping, Matrix4f positionMatrix, CallbackInfo ci) {
		if (SourceDeathManager.isLocalDeathActive() && SourceDeathManager.getLocalDeathRagdoll() != null) {
			ci.cancel();
		}
	}

	@Inject(method = "tiltViewWhenHurt", at = @At("TAIL"))
	private void nextbotloader$applySourceDeathRoll(MatrixStack matrices, float tickProgress, CallbackInfo ci) {
		if (SourceDeathManager.isLocalDeathActive() && NextbotConfigManager.getSettings().sourceDeathCamera) {
			float t = SourceDeathManager.getLocalDeathElapsedSeconds();
			float p = Math.min(1.0f, t / 0.55f);
			float ease = 1.0f - (1.0f - p) * (1.0f - p) * (1.0f - p);
			float rollDeg = ease * 34.0f;
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(rollDeg));
		}

		// Impact camera shake on kill
		float shake = SourceDeathManager.getScreenShake();
		if (shake > 0.01f) {
			double time = System.nanoTime() * 1e-7;
			float sx = (float) Math.sin(time * 2.7) * shake * 4.5f;
			float sy = (float) Math.cos(time * 3.3) * shake * 3.5f;
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(sx));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(sy));
		}

		// Escalating close-proximity camera tremor when a Nextbot closes within 3-4 blocks (especially behind your back!)
		float panic = SourceDeathManager.getProximityPanic();
		if (panic > 0.01f && !SourceDeathManager.isLocalDeathActive() && NextbotConfigManager.getSettings().proximityFearEffect) {
			double t = System.nanoTime() * 1e-9;
			float amp = panic * panic; // smooth dread -> intense adrenaline tremble up close
			float rollJitter = (float) (Math.sin(t * 47.0) * 0.65 + Math.cos(t * 83.0) * 0.35) * amp * 2.6f;
			float pitchJitter = (float) (Math.cos(t * 53.0) * 0.6 + Math.sin(t * 97.0) * 0.4) * amp * 1.45f;
			float yawJitter = (float) (Math.sin(t * 61.0 + 1.3) * 0.7 + Math.cos(t * 109.0) * 0.3) * amp * 1.15f;
			matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(rollJitter));
			matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pitchJitter));
			matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yawJitter));
		}
	}
}
