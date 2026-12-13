package com.nextbotloader.client.render;

import com.nextbotloader.client.media.NextbotMediaManager;
import com.nextbotloader.entity.NextbotEntity;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.client.render.state.CameraRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;

/**
 * Renders NextbotEntity as an iconic Garry's Mod / Source Engine 2D billboard sprite.
 * Supports built-in PNGs, custom JPG/PNGs, animated GIFs, and animated MP4 videos!
 */
public class NextbotEntityRenderer extends EntityRenderer<NextbotEntity, NextbotEntityRenderer.NextbotRenderState> {

	public static class NextbotRenderState extends EntityRenderState {
		public String mediaPath = "builtin:obunga";
		public String displayNameText = "";
		public float visualWidth = 1.9f;
		public float visualHeight = 2.6f;
		public boolean chasing = false;
		public float bobPhase = 0f;
	}

	public NextbotEntityRenderer(EntityRendererFactory.Context context) {
		super(context);
		this.shadowRadius = 0.65f;
		this.shadowOpacity = 0.55f;
	}

	@Override
	public NextbotRenderState createRenderState() {
		return new NextbotRenderState();
	}

	@Override
	public void updateRenderState(NextbotEntity entity, NextbotRenderState state, float tickProgress) {
		super.updateRenderState(entity, state, tickProgress);
		state.mediaPath = entity.getMediaPath();
		state.displayNameText = entity.getBotDisplayName();
		state.visualWidth = entity.getVisualWidth();
		state.visualHeight = entity.getVisualHeight();
		state.chasing = entity.isChasing();
		state.bobPhase = (entity.age + tickProgress) * 0.45f;
	}

	@Override
	public void render(
		NextbotRenderState state,
		MatrixStack matrices,
		OrderedRenderCommandQueue queue,
		CameraRenderState cameraState
	) {
		NextbotMediaManager.MediaHandle media = NextbotMediaManager.resolveForRender(state.mediaPath);
		if (media == null || media.textureId == null) return;

		float height = state.visualHeight;
		// Preserve natural aspect ratio gracefully while respecting user's width/height preference
		float width = state.visualWidth;
		if (media.aspectRatio > 0.2f && media.aspectRatio < 3.0f) {
			float naturalW = height * media.aspectRatio;
			width = width * 0.45f + naturalW * 0.55f;
		}
		float halfW = width * 0.5f;
		float halfH = height * 0.5f;

		// Subtle chaotic bounce/wobble when chasing!
		float tiltDeg = state.chasing ? (float) Math.sin(state.bobPhase * 1.6f) * 3.8f : 0f;
		float hoverOffset = state.chasing ? Math.abs((float) Math.sin(state.bobPhase * 1.4f)) * 0.14f : 0.04f;

		matrices.push();
		// Pivot around the sprite's vertical center so it faces the player cleanly from ANY angle (above, below, sides, F5)
		matrices.translate(0.0, halfH + hoverOffset, 0.0);
		matrices.multiply(cameraState.orientation);
		matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(tiltDeg));

		// Single camera-facing quad only! entityTranslucent is already double-sided (no backface culling),
		// so drawing a second reversed quad previously produced 2 overlapping mirrored sprites.
		RenderLayer layer = RenderLayers.entityTranslucent(media.textureId);
		int fullBright = LightmapTextureManager.MAX_LIGHT_COORDINATE;

		final float fHalfW = halfW;
		final float fHalfH = halfH;

		queue.submitCustom(matrices, layer, (entry, vc) -> {
			Matrix4f mat = entry.getPositionMatrix();
			vc.vertex(mat, -fHalfW, -fHalfH, 0f).color(255, 255, 255, 255).texture(0f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(fullBright).normal(entry, 0f, 1f, 0f);
			vc.vertex(mat, fHalfW, -fHalfH, 0f).color(255, 255, 255, 255).texture(1f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(fullBright).normal(entry, 0f, 1f, 0f);
			vc.vertex(mat, fHalfW, fHalfH, 0f).color(255, 255, 255, 255).texture(1f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(fullBright).normal(entry, 0f, 1f, 0f);
			vc.vertex(mat, -fHalfW, fHalfH, 0f).color(255, 255, 255, 255).texture(0f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(fullBright).normal(entry, 0f, 1f, 0f);
		});

		matrices.pop();
	}
}
