package com.nextbotloader.client.ragdoll;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;

/**
 * Renders articulated 6-limb Minecraft player ragdolls in 3D world space using the killed player's
 * actual 64x64 Minecraft skin texture and world lighting.
 */
public final class RagdollRenderer {
	private RagdollRenderer() {}

	public static void renderAll(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null || client.world == null) return;
		ClientWorld world = client.world;

		// Advance 60Hz Verlet physics smoothly every frame
		SourceDeathManager.stepPhysicsFrame(world);

		List<PlayerRagdoll> ragdolls = SourceDeathManager.getRagdolls();
		if (ragdolls.isEmpty()) return;

		Vec3d camPos = context.worldState().cameraRenderState.pos;
		MatrixStack matrices = context.matrices();

		for (PlayerRagdoll r : ragdolls) {
			renderSingleRagdoll(r, world, camPos, matrices, context);
		}
	}

	private static void renderSingleRagdoll(
		PlayerRagdoll r,
		ClientWorld world,
		Vec3d camPos,
		MatrixStack matrices,
		WorldRenderContext context
	) {
		Vec3d pelvis = new Vec3d(r.rx[PlayerRagdoll.N_PELVIS], r.ry[PlayerRagdoll.N_PELVIS], r.rz[PlayerRagdoll.N_PELVIS]);
		Vec3d chest = new Vec3d(r.rx[PlayerRagdoll.N_CHEST], r.ry[PlayerRagdoll.N_CHEST], r.rz[PlayerRagdoll.N_CHEST]);
		Vec3d head = new Vec3d(r.rx[PlayerRagdoll.N_HEAD], r.ry[PlayerRagdoll.N_HEAD], r.rz[PlayerRagdoll.N_HEAD]);
		Vec3d lSh = new Vec3d(r.rx[PlayerRagdoll.N_L_SHOULDER], r.ry[PlayerRagdoll.N_L_SHOULDER], r.rz[PlayerRagdoll.N_L_SHOULDER]);
		Vec3d rSh = new Vec3d(r.rx[PlayerRagdoll.N_R_SHOULDER], r.ry[PlayerRagdoll.N_R_SHOULDER], r.rz[PlayerRagdoll.N_R_SHOULDER]);
		Vec3d lHand = new Vec3d(r.rx[PlayerRagdoll.N_L_HAND], r.ry[PlayerRagdoll.N_L_HAND], r.rz[PlayerRagdoll.N_L_HAND]);
		Vec3d rHand = new Vec3d(r.rx[PlayerRagdoll.N_R_HAND], r.ry[PlayerRagdoll.N_R_HAND], r.rz[PlayerRagdoll.N_R_HAND]);
		Vec3d lFoot = new Vec3d(r.rx[PlayerRagdoll.N_L_FOOT], r.ry[PlayerRagdoll.N_L_FOOT], r.rz[PlayerRagdoll.N_L_FOOT]);
		Vec3d rFoot = new Vec3d(r.rx[PlayerRagdoll.N_R_FOOT], r.ry[PlayerRagdoll.N_R_FOOT], r.rz[PlayerRagdoll.N_R_FOOT]);

		// Compute torso orthonormal basis: up = pelvis->chest, right = rSh->lSh, forward = up x right
		Vector3f torsoUp = safeNorm(chest.subtract(pelvis), new Vector3f(0, 1, 0));
		Vector3f torsoRight = safeNorm(lSh.subtract(rSh), new Vector3f(1, 0, 0));
		Vector3f torsoFwd = new Vector3f(torsoUp).cross(torsoRight);
		if (torsoFwd.lengthSquared() < 1e-4f) torsoFwd.set(0, 0, 1);
		torsoFwd.normalize();
		torsoRight = new Vector3f(torsoFwd).cross(torsoUp).normalize();

		int light = WorldRenderer.getLightmapCoordinates(world, BlockPos.ofFloored(chest.x, chest.y + 0.1, chest.z));
		float armW = r.slimArms ? 3.0f / 16.0f : 4.0f / 16.0f;

		// Slight red hurt flash right after death fading cleanly into normal skin color
		float redFlash = Math.max(0f, 1.0f - r.ageSeconds * 2.2f);
		int gCol = (int) (255 - redFlash * 95);
		int bCol = (int) (255 - redFlash * 95);

		RenderLayer layer = RenderLayers.entityCutoutNoCull(r.skinTexture);

		// Build all 6 body parts via submitCustom so everything works cleanly in 1.21.11's render queue
		matrices.push();
		matrices.translate(-camPos.x, -camPos.y, -camPos.z);

		final Vector3f finalTorsoUp = torsoUp;
		final Vector3f finalTorsoRight = torsoRight;
		final Vector3f finalTorsoFwd = torsoFwd;

		context.commandQueue().submitCustom(matrices, layer, (entry, vc) -> {
			Matrix4f mat = entry.getPositionMatrix();

			// 1. Torso (8x12x4 px -> 0.5 x 0.75 x 0.25 blocks), centered between pelvis and chest
			Vec3d torsoCenter = pelvis.add(chest).multiply(0.5);
			drawOrientedSkinBox(mat, vc, torsoCenter, finalTorsoRight, finalTorsoUp, finalTorsoFwd,
				8f / 16f, 12f / 16f, 4f / 16f,
				16, 16, 8, 12, 4, light, 255, gCol, bCol);

			// 2. Head (8x8x8 px -> 0.5 x 0.5 x 0.5 blocks)
			Vector3f headUp = safeNorm(head.subtract(chest), finalTorsoUp);
			Vector3f headRight = orthogonalize(finalTorsoRight, headUp);
			Vector3f headFwd = new Vector3f(headUp).cross(headRight).normalize();
			Vec3d headCenter = chest.add(new Vec3d(headUp.x * 0.26, headUp.y * 0.26, headUp.z * 0.26));
			drawOrientedSkinBox(mat, vc, headCenter, headRight, headUp, headFwd,
				8f / 16f, 8f / 16f, 8f / 16f,
				0, 0, 8, 8, 8, light, 255, gCol, bCol);
			// Hat outer layer slightly larger
			drawOrientedSkinBox(mat, vc, headCenter, headRight, headUp, headFwd,
				8.6f / 16f, 8.6f / 16f, 8.6f / 16f,
				32, 0, 8, 8, 8, light, 255, gCol, bCol);

			// 3. Left Arm (shoulder -> hand)
			Vector3f lArmUp = safeNorm(lSh.subtract(lHand), finalTorsoUp);
			Vector3f lArmFwd = orthogonalize(finalTorsoFwd, lArmUp);
			Vector3f lArmRight = new Vector3f(lArmFwd).cross(lArmUp).normalize();
			Vec3d lArmCenter = lSh.add(lHand).multiply(0.5);
			drawOrientedSkinBox(mat, vc, lArmCenter, lArmRight, lArmUp, lArmFwd,
				armW, 12f / 16f, 4f / 16f,
				32, 48, r.slimArms ? 3 : 4, 12, 4, light, 255, gCol, bCol);

			// 4. Right Arm (shoulder -> hand)
			Vector3f rArmUp = safeNorm(rSh.subtract(rHand), finalTorsoUp);
			Vector3f rArmFwd = orthogonalize(finalTorsoFwd, rArmUp);
			Vector3f rArmRight = new Vector3f(rArmFwd).cross(rArmUp).normalize();
			Vec3d rArmCenter = rSh.add(rHand).multiply(0.5);
			drawOrientedSkinBox(mat, vc, rArmCenter, rArmRight, rArmUp, rArmFwd,
				armW, 12f / 16f, 4f / 16f,
				40, 16, r.slimArms ? 3 : 4, 12, 4, light, 255, gCol, bCol);

			// 5. Left Leg (pelvis offset -> left foot)
			Vec3d lHip = pelvis.add(new Vec3d(finalTorsoRight.x * 0.125, finalTorsoRight.y * 0.125, finalTorsoRight.z * 0.125));
			Vector3f lLegUp = safeNorm(lHip.subtract(lFoot), finalTorsoUp);
			Vector3f lLegFwd = orthogonalize(finalTorsoFwd, lLegUp);
			Vector3f lLegRight = new Vector3f(lLegFwd).cross(lLegUp).normalize();
			Vec3d lLegCenter = lHip.add(lFoot).multiply(0.5);
			drawOrientedSkinBox(mat, vc, lLegCenter, lLegRight, lLegUp, lLegFwd,
				4f / 16f, 12f / 16f, 4f / 16f,
				16, 48, 4, 12, 4, light, 255, gCol, bCol);

			// 6. Right Leg (pelvis offset -> right foot)
			Vec3d rHip = pelvis.add(new Vec3d(-finalTorsoRight.x * 0.125, -finalTorsoRight.y * 0.125, -finalTorsoRight.z * 0.125));
			Vector3f rLegUp = safeNorm(rHip.subtract(rFoot), finalTorsoUp);
			Vector3f rLegFwd = orthogonalize(finalTorsoFwd, rLegUp);
			Vector3f rLegRight = new Vector3f(rLegFwd).cross(rLegUp).normalize();
			Vec3d rLegCenter = rHip.add(rFoot).multiply(0.5);
			drawOrientedSkinBox(mat, vc, rLegCenter, rLegRight, rLegUp, rLegFwd,
				4f / 16f, 12f / 16f, 4f / 16f,
				0, 16, 4, 12, 4, light, 255, gCol, bCol);
		});

		matrices.pop();
	}

	/**
	 * Draws a standard Minecraft 64x64 UV-mapped cuboid centered at `center` with orthonormal axes (right, up, fwd).
	 * Standard MC box UV layout (u, v = top-left of UV block, tw/th/td in pixels on 64x64 texture):
	 *   Top:    (u + td, v) -> (tw, td)
	 *   Bottom: (u + td + tw, v) -> (tw, td)
	 *   Right:  (u, v + td) -> (td, th)
	 *   Front:  (u + td, v + td) -> (tw, th)
	 *   Left:   (u + td + tw, v + td) -> (td, th)
	 *   Back:   (u + td + tw + td, v + td) -> (tw, th)
	 */
	private static void drawOrientedSkinBox(
		Matrix4f mat, VertexConsumer vc,
		Vec3d center, Vector3f right, Vector3f up, Vector3f fwd,
		float w, float h, float d,
		int u, int v, int tw, int th, int td,
		int light, int cr, int cg, int cb
	) {
		float hw = w * 0.5f;
		float hh = h * 0.5f;
		float hd = d * 0.5f;

		// 8 corners: L/R (±right), B/T (±up), Back/Front (±fwd)
		Vector3f rtf = corner(center, right, up, fwd, +hw, +hh, +hd);
		Vector3f ltf = corner(center, right, up, fwd, -hw, +hh, +hd);
		Vector3f lbf = corner(center, right, up, fwd, -hw, -hh, +hd);
		Vector3f rbf = corner(center, right, up, fwd, +hw, -hh, +hd);

		Vector3f rtb = corner(center, right, up, fwd, +hw, +hh, -hd);
		Vector3f ltb = corner(center, right, up, fwd, -hw, +hh, -hd);
		Vector3f lbb = corner(center, right, up, fwd, -hw, -hh, -hd);
		Vector3f rbb = corner(center, right, up, fwd, +hw, -hh, -hd);

		final float inv = 1.0f / 64.0f;

		// Front (+fwd)
		quad(mat, vc, ltf, rtf, rbf, lbf,
			(u + td) * inv, (v + td) * inv, (u + td + tw) * inv, (v + td + th) * inv,
			fwd.x, fwd.y, fwd.z, light, cr, cg, cb);

		// Back (-fwd)
		quad(mat, vc, rtb, ltb, lbb, rbb,
			(u + td + tw + td) * inv, (v + td) * inv, (u + td + tw + td + tw) * inv, (v + td + th) * inv,
			-fwd.x, -fwd.y, -fwd.z, light, cr, cg, cb);

		// Top (+up)
		quad(mat, vc, ltb, rtb, rtf, ltf,
			(u + td) * inv, v * inv, (u + td + tw) * inv, (v + td) * inv,
			up.x, up.y, up.z, light, cr, cg, cb);

		// Bottom (-up)
		quad(mat, vc, lbf, rbf, rbb, lbb,
			(u + td + tw) * inv, (v + td) * inv, (u + td + tw + tw) * inv, v * inv,
			-up.x, -up.y, -up.z, light, cr, cg, cb);

		// Left side (+right in our basis)
		quad(mat, vc, rtf, rtb, rbb, rbf,
			(u + td + tw) * inv, (v + td) * inv, (u + td + tw + td) * inv, (v + td + th) * inv,
			right.x, right.y, right.z, light, cr, cg, cb);

		// Right side (-right in our basis)
		quad(mat, vc, ltb, ltf, lbf, lbb,
			u * inv, (v + td) * inv, (u + td) * inv, (v + td + th) * inv,
			-right.x, -right.y, -right.z, light, cr, cg, cb);
	}

	private static Vector3f corner(Vec3d c, Vector3f right, Vector3f up, Vector3f fwd, float sx, float sy, float sz) {
		return new Vector3f(
			(float) c.x + right.x * sx + up.x * sy + fwd.x * sz,
			(float) c.y + right.y * sx + up.y * sy + fwd.y * sz,
			(float) c.z + right.z * sx + up.z * sy + fwd.z * sz
		);
	}

	private static void quad(
		Matrix4f mat, VertexConsumer vc,
		Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3,
		float u0, float v0, float u1, float v1,
		float nx, float ny, float nz,
		int light, int r, int g, int b
	) {
		vc.vertex(mat, p0.x, p0.y, p0.z).color(r, g, b, 255).texture(u0, v0).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(nx, ny, nz);
		vc.vertex(mat, p1.x, p1.y, p1.z).color(r, g, b, 255).texture(u1, v0).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(nx, ny, nz);
		vc.vertex(mat, p2.x, p2.y, p2.z).color(r, g, b, 255).texture(u1, v1).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(nx, ny, nz);
		vc.vertex(mat, p3.x, p3.y, p3.z).color(r, g, b, 255).texture(u0, v1).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(nx, ny, nz);
	}

	private static Vector3f safeNorm(Vec3d v, Vector3f fallback) {
		double len = v.length();
		if (len < 1e-5) return new Vector3f(fallback);
		return new Vector3f((float) (v.x / len), (float) (v.y / len), (float) (v.z / len));
	}

	private static Vector3f orthogonalize(Vector3f hint, Vector3f axis) {
		float dot = hint.dot(axis);
		Vector3f proj = new Vector3f(hint.x - axis.x * dot, hint.y - axis.y * dot, hint.z - axis.z * dot);
		if (proj.lengthSquared() < 1e-4f) {
			proj.set(Math.abs(axis.y) < 0.9f ? 0f : 1f, Math.abs(axis.y) < 0.9f ? 1f : 0f, 0f);
			dot = proj.dot(axis);
			proj.sub(axis.x * dot, axis.y * dot, axis.z * dot);
		}
		return proj.normalize();
	}
}
