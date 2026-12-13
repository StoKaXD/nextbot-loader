package com.nextbotloader.client.ragdoll;

import com.nextbotloader.client.audio.NextbotAudioManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;

import java.util.Random;
import java.util.UUID;

/**
 * Articulated 6-limb Verlet/constraint physics ragdoll for a killed Minecraft player.
 * Uses the player's actual skin texture, simulates real block collisions, bouncing,
 * friction, tumbling torque, and limb joints just like Source Engine / Garry's Mod!
 *
 * Simulated joint particles (9 anatomical nodes defining all 6 player body parts):
 *  0: PELVIS (hip center)
 *  1: CHEST (neck base / shoulder center)
 *  2: HEAD_TOP
 *  3: LEFT_SHOULDER
 *  4: RIGHT_SHOULDER
 *  5: LEFT_HAND
 *  6: RIGHT_HAND
 *  7: LEFT_FOOT
 *  8: RIGHT_FOOT
 */
public class PlayerRagdoll {
	public static final int N_PELVIS = 0;
	public static final int N_CHEST = 1;
	public static final int N_HEAD = 2;
	public static final int N_L_SHOULDER = 3;
	public static final int N_R_SHOULDER = 4;
	public static final int N_L_HAND = 5;
	public static final int N_R_HAND = 6;
	public static final int N_L_FOOT = 7;
	public static final int N_R_FOOT = 8;
	public static final int NODE_COUNT = 9;

	private static final float GRAVITY = -26.0f; // Crisp Source Engine sv_gravity feel
	private static final float AIR_DRAG = 0.994f;
	private static final float GROUND_FRICTION = 0.78f;
	private static final float BOUNCE = 0.28f;
	private static final float NODE_RADIUS = 0.14f;

	public final UUID playerUuid;
	public final Identifier skinTexture;
	public final boolean slimArms;
	public final long createdAtMs;
	public final String killerName;

	// Current and previous positions (Verlet integration)
	private final double[] x = new double[NODE_COUNT];
	private final double[] y = new double[NODE_COUNT];
	private final double[] z = new double[NODE_COUNT];
	private final double[] px = new double[NODE_COUNT];
	private final double[] py = new double[NODE_COUNT];
	private final double[] pz = new double[NODE_COUNT];

	// Smoothed render positions
	public final double[] rx = new double[NODE_COUNT];
	public final double[] ry = new double[NODE_COUNT];
	public final double[] rz = new double[NODE_COUNT];

	// Distance constraints: {nodeA, nodeB, restLength}
	private static final int[][] BONE_PAIRS = {
		{N_PELVIS, N_CHEST},        // spine
		{N_CHEST, N_HEAD},          // neck -> head center
		{N_CHEST, N_L_SHOULDER},    // left clavicle
		{N_CHEST, N_R_SHOULDER},    // right clavicle
		{N_L_SHOULDER, N_R_SHOULDER}, // shoulder width rigidity
		{N_PELVIS, N_L_SHOULDER},   // torso diagonal left
		{N_PELVIS, N_R_SHOULDER},   // torso diagonal right
		{N_L_SHOULDER, N_L_HAND},   // left arm
		{N_R_SHOULDER, N_R_HAND},   // right arm
		{N_PELVIS, N_L_FOOT},       // left leg
		{N_PELVIS, N_R_FOOT}        // right leg
	};

	private static final double[] BONE_LENGTHS = {
		0.72,  // pelvis -> chest
		0.36,  // chest -> head center
		0.30,  // chest -> left shoulder
		0.30,  // chest -> right shoulder
		0.56,  // left shoulder <-> right shoulder
		0.78,  // pelvis -> left shoulder
		0.78,  // pelvis -> right shoulder
		0.72,  // left shoulder -> left hand
		0.72,  // right shoulder -> right hand
		0.75,  // pelvis -> left foot
		0.75   // pelvis -> right foot
	};

	// Minimum separation constraints (prevent folding flat inside self)
	private static final int[][] MIN_DIST_PAIRS = {
		{N_HEAD, N_PELVIS},
		{N_L_FOOT, N_R_FOOT},
		{N_HEAD, N_L_SHOULDER},
		{N_HEAD, N_R_SHOULDER}
	};
	private static final double[] MIN_DIST_VALS = {
		0.86,
		0.24,
		0.36,
		0.36
	};

	private long lastStepNs;
	private double accumulator = 0.0;
	private int thudCooldown = 0;
	public float ageSeconds = 0f;

	public PlayerRagdoll(
		UUID playerUuid,
		Identifier skinTexture,
		boolean slimArms,
		Vec3d originFeet,
		Vec3d launchVelBlocksPerTick,
		float yawDeg,
		String killerName
	) {
		this.playerUuid = playerUuid;
		this.skinTexture = skinTexture;
		this.slimArms = slimArms;
		this.createdAtMs = System.currentTimeMillis();
		this.killerName = killerName;
		this.lastStepNs = System.nanoTime();

		double yawRad = Math.toRadians(yawDeg);
		double rightX = Math.cos(yawRad);
		double rightZ = Math.sin(yawRad);
		double fwdX = -Math.sin(yawRad);
		double fwdZ = Math.cos(yawRad);

		// Place anatomical nodes at exact Minecraft standing player proportions
		setNode(N_PELVIS, originFeet.x, originFeet.y + 0.78, originFeet.z);
		setNode(N_CHEST, originFeet.x, originFeet.y + 1.50, originFeet.z);
		setNode(N_HEAD, originFeet.x, originFeet.y + 1.82, originFeet.z);
		setNode(N_L_SHOULDER, originFeet.x + rightX * 0.28, originFeet.y + 1.46, originFeet.z + rightZ * 0.28);
		setNode(N_R_SHOULDER, originFeet.x - rightX * 0.28, originFeet.y + 1.46, originFeet.z - rightZ * 0.28);
		setNode(N_L_HAND, originFeet.x + rightX * 0.42 + fwdX * 0.12, originFeet.y + 0.80, originFeet.z + rightZ * 0.42 + fwdZ * 0.12);
		setNode(N_R_HAND, originFeet.x - rightX * 0.42 + fwdX * 0.12, originFeet.y + 0.80, originFeet.z - rightZ * 0.42 + fwdZ * 0.12);
		setNode(N_L_FOOT, originFeet.x + rightX * 0.15, originFeet.y + 0.08, originFeet.z + rightZ * 0.15);
		setNode(N_R_FOOT, originFeet.x - rightX * 0.15, originFeet.y + 0.08, originFeet.z - rightZ * 0.15);

		// Convert blocks/tick -> blocks/sec and impart chaotic Source Engine ragdoll spin & limb flail!
		double dtInit = 1.0 / 60.0;
		Random rng = new Random(playerUuid.getLeastSignificantBits() ^ createdAtMs);
		double baseVx = launchVelBlocksPerTick.x * 16.5;
		double baseVy = Math.max(4.5, launchVelBlocksPerTick.y * 15.0);
		double baseVz = launchVelBlocksPerTick.z * 16.5;

		for (int i = 0; i < NODE_COUNT; i++) {
			double heightFactor = (y[i] - originFeet.y) / 1.8; // Top gets pushed harder -> dramatic backflip!
			double spinScale = 0.72 + heightFactor * 0.65;
			double jitterX = (rng.nextDouble() - 0.5) * 4.5;
			double jitterY = (rng.nextDouble() - 0.3) * 3.2;
			double jitterZ = (rng.nextDouble() - 0.5) * 4.5;

			// Extra outward flail on hands and feet
			if (i == N_L_HAND || i == N_R_HAND || i == N_L_FOOT || i == N_R_FOOT) {
				jitterX *= 1.65;
				jitterY += 2.0;
				jitterZ *= 1.65;
			}

			double nvx = baseVx * spinScale + jitterX;
			double nvy = baseVy * (0.8 + heightFactor * 0.35) + jitterY;
			double nvz = baseVz * spinScale + jitterZ;

			px[i] = x[i] - nvx * dtInit;
			py[i] = y[i] - nvy * dtInit;
			pz[i] = z[i] - nvz * dtInit;
		}
		syncRenderNodes();
	}

	private void setNode(int idx, double nx, double ny, double nz) {
		x[idx] = px[idx] = rx[idx] = nx;
		y[idx] = py[idx] = ry[idx] = ny;
		z[idx] = pz[idx] = rz[idx] = nz;
	}

	private void syncRenderNodes() {
		System.arraycopy(x, 0, rx, 0, NODE_COUNT);
		System.arraycopy(y, 0, ry, 0, NODE_COUNT);
		System.arraycopy(z, 0, rz, 0, NODE_COUNT);
	}

	public boolean isExpired() {
		return ageSeconds > 28.0f;
	}

	public Vec3d getChestPos() {
		return new Vec3d(rx[N_CHEST], ry[N_CHEST], rz[N_CHEST]);
	}

	public Vec3d getHeadPos() {
		return new Vec3d(rx[N_HEAD], ry[N_HEAD], rz[N_HEAD]);
	}

	public Vec3d getPelvisPos() {
		return new Vec3d(rx[N_PELVIS], ry[N_PELVIS], rz[N_PELVIS]);
	}

	public void stepFrame(ClientWorld world) {
		long now = System.nanoTime();
		double frameDt = Math.min(0.05, Math.max(0.0, (now - lastStepNs) / 1_000_000_000.0));
		lastStepNs = now;
		ageSeconds += (float) frameDt;

		if (world == null) return;

		final double fixedDt = 1.0 / 60.0;
		accumulator += frameDt;
		int maxSubSteps = 4;
		int steps = 0;

		while (accumulator >= fixedDt && steps < maxSubSteps) {
			simulateSubStep(world, fixedDt);
			accumulator -= fixedDt;
			steps++;
		}
		syncRenderNodes();
	}

	private void simulateSubStep(ClientWorld world, double dt) {
		if (thudCooldown > 0) thudCooldown--;
		double dtSq = dt * dt;

		// 1. Verlet integration + gravity
		for (int i = 0; i < NODE_COUNT; i++) {
			double vx = (x[i] - px[i]) * AIR_DRAG;
			double vy = (y[i] - py[i]) * AIR_DRAG;
			double vz = (z[i] - pz[i]) * AIR_DRAG;

			// Clamp runaway velocity
			double speedSq = vx * vx + vy * vy + vz * vz;
			if (speedSq > 1.2 * 1.2) {
				double s = 1.2 / Math.sqrt(speedSq);
				vx *= s;
				vy *= s;
				vz *= s;
			}

			px[i] = x[i];
			py[i] = y[i];
			pz[i] = z[i];

			x[i] += vx;
			y[i] += vy + GRAVITY * dtSq;
			z[i] += vz;
		}

		// 2. Iterative bone length & collision solver
		for (int iter = 0; iter < 6; iter++) {
			// Exact bone lengths
			for (int b = 0; b < BONE_PAIRS.length; b++) {
				int a = BONE_PAIRS[b][0];
				int c = BONE_PAIRS[b][1];
				double rest = BONE_LENGTHS[b];
				double dx = x[c] - x[a];
				double dy = y[c] - y[a];
				double dz = z[c] - z[a];
				double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
				if (dist < 1e-6) continue;
				double diff = (dist - rest) / dist;
				double corr = diff * 0.5;
				x[a] += dx * corr;
				y[a] += dy * corr;
				z[a] += dz * corr;
				x[c] -= dx * corr;
				y[c] -= dy * corr;
				z[c] -= dz * corr;
			}

			// Minimum separation constraints (keeps head/legs from collapsing inside torso)
			for (int m = 0; m < MIN_DIST_PAIRS.length; m++) {
				int a = MIN_DIST_PAIRS[m][0];
				int c = MIN_DIST_PAIRS[m][1];
				double minLen = MIN_DIST_VALS[m];
				double dx = x[c] - x[a];
				double dy = y[c] - y[a];
				double dz = z[c] - z[a];
				double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
				if (dist > 1e-6 && dist < minLen) {
					double corr = ((minLen - dist) / dist) * 0.5;
					x[a] -= dx * corr;
					y[a] -= dy * corr;
					z[a] -= dz * corr;
					x[c] += dx * corr;
					y[c] += dy * corr;
					z[c] += dz * corr;
				}
			}

			// World block collisions on final two iterations
			if (iter >= 4) {
				for (int i = 0; i < NODE_COUNT; i++) {
					resolveBlockCollision(world, i, iter == 5);
				}
			}
		}
	}

	private void resolveBlockCollision(ClientWorld world, int i, boolean playAudioAndFriction) {
		double nx = x[i];
		double ny = y[i];
		double nz = z[i];

		// Check floor block directly below node
		BlockPos belowPos = BlockPos.ofFloored(nx, ny - NODE_RADIUS, nz);
		VoxelShape belowShape = world.getBlockState(belowPos).getCollisionShape(world, belowPos);
		if (!belowShape.isEmpty()) {
			double maxY = belowPos.getY() + belowShape.getMax(net.minecraft.util.math.Direction.Axis.Y);
			if (ny - NODE_RADIUS < maxY && py[i] >= maxY - 0.35) {
				double vy = ny - py[i];
				y[i] = maxY + NODE_RADIUS;
				if (playAudioAndFriction) {
					// Apply ground bounce & friction
					if (vy < -0.04) {
						py[i] = y[i] + vy * BOUNCE;
						if (vy < -0.14 && thudCooldown == 0 && (i == N_CHEST || i == N_HEAD || i == N_PELVIS)) {
							float vol = (float) Math.min(0.85, Math.abs(vy) * 2.4);
							NextbotAudioManager.play3D("builtin:ragdoll_thud", nx, ny, nz, vol, 0.85f + (float) (Math.random() * 0.3));
							thudCooldown = 8;
						}
					} else {
						py[i] = y[i];
					}
					px[i] = x[i] - (x[i] - px[i]) * GROUND_FRICTION;
					pz[i] = z[i] - (z[i] - pz[i]) * GROUND_FRICTION;
				}
			}
		}

		// Check wall collisions horizontally
		BlockPos curPos = BlockPos.ofFloored(x[i], y[i], z[i]);
		VoxelShape curShape = world.getBlockState(curPos).getCollisionShape(world, curPos);
		if (!curShape.isEmpty()) {
			// Push out along the axis with previous free coordinate
			double dx = x[i] - px[i];
			double dz = z[i] - pz[i];
			x[i] = px[i] - dx * BOUNCE;
			z[i] = pz[i] - dz * BOUNCE;
			double topY = curPos.getY() + curShape.getMax(net.minecraft.util.math.Direction.Axis.Y);
			if (y[i] > topY - 0.35) {
				y[i] = topY + NODE_RADIUS;
			}
		}
	}
}
