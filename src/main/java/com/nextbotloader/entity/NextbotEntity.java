package com.nextbotloader.entity;

import com.nextbotloader.config.ModSettings;
import com.nextbotloader.config.NextbotConfigManager;
import com.nextbotloader.model.NextbotProfile;
import com.nextbotloader.network.NextbotNetworking;
import net.minecraft.block.BlockState;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ai.pathing.MobNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.storage.ReadView;
import net.minecraft.storage.WriteView;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Source Engine / Garry's Mod style Nextbot entity.
 * Features:
 * - Hybrid 3D A* shortest-path navigation (routes cleanly around walls, corners, doorways, stairs)
 *   + Source Engine acceleration, bunny-hopping, door slamming, water skimming, and high wall-vaulting when no path exists.
 * - Completely unhittable & invulnerable (cannot be attacked, arrows pass through, Jade won't target as a killable mob).
 * - Instant lethal Source-style contact kill with ragdoll launch.
 */
public class NextbotEntity extends PathAwareEntity {
	private static final TrackedData<String> PROFILE_ID = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> DISPLAY_NAME = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> MEDIA_PATH = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> SOUND_PATH = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<Float> MOVE_SPEED = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Float> JUMP_STRENGTH = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Float> VISUAL_WIDTH = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Float> VISUAL_HEIGHT = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Float> SOUND_VOLUME = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Float> SOUND_RANGE = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Boolean> INSTANT_KILL = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.BOOLEAN);
	private static final TrackedData<Float> KILL_RADIUS = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.FLOAT);
	private static final TrackedData<Boolean> CHASING = DataTracker.registerData(NextbotEntity.class, TrackedDataHandlerRegistry.BOOLEAN);

	private final Map<UUID, Long> killCooldowns = new HashMap<>();
	private int jumpCooldownTicks = 0;
	private int bhopTimer = 0;
	private int stuckTicks = 0;
	private Vec3d lastCheckPos = Vec3d.ZERO;
	private double sourceVelX = 0.0;
	private double sourceVelZ = 0.0;

	// Smart shortest-path A* state
	private Path activePath = null;
	private int pathRecalcCooldown = 0;
	private Vec3d lastPathTargetPos = Vec3d.ZERO;

	public NextbotEntity(EntityType<? extends PathAwareEntity> entityType, World world) {
		super(entityType, world);
		this.experiencePoints = 0;
		this.setPersistent();
		this.setInvulnerable(true);
		if (this.getNavigation() instanceof MobNavigation nav) {
			nav.setCanOpenDoors(true);
			nav.setCanSwim(true);
		}
	}

	public static DefaultAttributeContainer.Builder createNextbotAttributes() {
		return PathAwareEntity.createMobAttributes()
			.add(EntityAttributes.MAX_HEALTH, 20.0)
			.add(EntityAttributes.MOVEMENT_SPEED, 0.55)
			.add(EntityAttributes.FOLLOW_RANGE, 128.0)
			.add(EntityAttributes.KNOCKBACK_RESISTANCE, 1.0)
			.add(EntityAttributes.STEP_HEIGHT, 1.25);
	}

	// ===== Completely Unhittable & Untargetable =====

	@Override
	public boolean canHit() {
		return false;
	}

	@Override
	public boolean isAttackable() {
		return false;
	}

	@Override
	public boolean canBeHitByProjectile() {
		return false;
	}

	@Override
	public boolean isInvulnerable() {
		return true;
	}

	@Override
	public boolean isInvulnerableTo(ServerWorld world, DamageSource source) {
		return !source.isIn(DamageTypeTags.BYPASSES_INVULNERABILITY);
	}

	@Override
	public boolean damage(ServerWorld world, DamageSource source, float amount) {
		if (source.isIn(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
			return super.damage(world, source, amount);
		}
		return false;
	}

	@Override
	protected void initDataTracker(DataTracker.Builder builder) {
		super.initDataTracker(builder);
		NextbotProfile def = NextbotConfigManager.getObungaProfile();
		builder.add(PROFILE_ID, def.id);
		builder.add(DISPLAY_NAME, def.displayName);
		builder.add(MEDIA_PATH, def.mediaPath);
		builder.add(SOUND_PATH, def.soundPath);
		builder.add(MOVE_SPEED, def.speed);
		builder.add(JUMP_STRENGTH, def.jumpStrength);
		builder.add(VISUAL_WIDTH, def.width);
		builder.add(VISUAL_HEIGHT, def.height);
		builder.add(SOUND_VOLUME, def.soundVolume);
		builder.add(SOUND_RANGE, def.soundRange);
		builder.add(INSTANT_KILL, def.instantKill);
		builder.add(KILL_RADIUS, def.killRadius);
		builder.add(CHASING, false);
	}

	public void applyProfileData(
		String id,
		String displayName,
		String mediaPath,
		String soundPath,
		float speed,
		float jumpStrength,
		float width,
		float height,
		float soundVolume,
		float soundRange,
		boolean instantKill,
		float killRadius
	) {
		this.dataTracker.set(PROFILE_ID, id);
		this.dataTracker.set(DISPLAY_NAME, displayName);
		this.dataTracker.set(MEDIA_PATH, mediaPath);
		this.dataTracker.set(SOUND_PATH, soundPath);
		this.dataTracker.set(MOVE_SPEED, Math.max(0.15f, Math.min(2.0f, speed)));
		this.dataTracker.set(JUMP_STRENGTH, Math.max(0.35f, Math.min(1.5f, jumpStrength)));
		this.dataTracker.set(VISUAL_WIDTH, Math.max(0.5f, Math.min(6.0f, width)));
		this.dataTracker.set(VISUAL_HEIGHT, Math.max(0.5f, Math.min(8.0f, height)));
		this.dataTracker.set(SOUND_VOLUME, Math.max(0.0f, Math.min(2.0f, soundVolume)));
		this.dataTracker.set(SOUND_RANGE, Math.max(8.0f, Math.min(128.0f, soundRange)));
		this.dataTracker.set(INSTANT_KILL, instantKill);
		this.dataTracker.set(KILL_RADIUS, Math.max(0.8f, Math.min(5.0f, killRadius)));
		this.setCustomName(Text.literal(displayName));
		this.setCustomNameVisible(false);
	}

	public void applyProfile(NextbotProfile p) {
		applyProfileData(
			p.id, p.displayName, p.mediaPath, p.soundPath,
			p.speed, p.jumpStrength, p.width, p.height,
			p.soundVolume, p.soundRange, p.instantKill, p.killRadius
		);
	}

	public String getProfileId() { return this.dataTracker.get(PROFILE_ID); }
	public String getBotDisplayName() { return this.dataTracker.get(DISPLAY_NAME); }
	public String getMediaPath() { return this.dataTracker.get(MEDIA_PATH); }
	public String getSoundPath() { return this.dataTracker.get(SOUND_PATH); }
	public float getMoveSpeedStat() { return this.dataTracker.get(MOVE_SPEED); }
	public float getJumpStrengthStat() { return this.dataTracker.get(JUMP_STRENGTH); }
	public float getVisualWidth() { return this.dataTracker.get(VISUAL_WIDTH); }
	public float getVisualHeight() { return this.dataTracker.get(VISUAL_HEIGHT); }
	public float getSoundVolumeStat() { return this.dataTracker.get(SOUND_VOLUME); }
	public float getSoundRangeStat() { return this.dataTracker.get(SOUND_RANGE); }
	public boolean isInstantKill() { return this.dataTracker.get(INSTANT_KILL); }
	public float getKillRadius() { return this.dataTracker.get(KILL_RADIUS); }
	public boolean isChasing() { return this.dataTracker.get(CHASING); }

	@Override
	protected void initGoals() {
		// Driven directly by hybrid A* + Source physics movement in mobTick()
	}

	@Override
	public boolean handleFallDamage(double fallDistance, float damagePerDistance, DamageSource damageSource) {
		return false;
	}

	@Override
	public boolean cannotDespawn() {
		return true;
	}

	@Override
	protected void mobTick(ServerWorld world) {
		super.mobTick(world);

		if (jumpCooldownTicks > 0) jumpCooldownTicks--;
		if (pathRecalcCooldown > 0) pathRecalcCooldown--;
		bhopTimer++;

		ServerPlayerEntity target = findNearestTarget(world);
		if (target == null) {
			this.dataTracker.set(CHASING, false);
			activePath = null;
			sourceVelX *= 0.80;
			sourceVelZ *= 0.80;
			return;
		}

		this.dataTracker.set(CHASING, true);
		ModSettings settings = NextbotConfigManager.getSettings();

		Vec3d myPos = this.getEntityPos();
		Vec3d targetPos = target.getEntityPos();
		double directHorizDist = Math.hypot(targetPos.x - myPos.x, targetPos.z - myPos.z);
		double directDy = targetPos.y - myPos.y;

		// Check if there is an unobstructed straight line on walkable level directly to the player
		boolean clearDirectLine = directHorizDist < 28.0 && Math.abs(directDy) < 1.35 && hasClearHorizontalPath(world, myPos, targetPos);

		// Compute / refresh 3D A* shortest path whenever direct line is blocked or target moved
		Vec3d steerPos = targetPos;
		boolean followingAStar = false;

		if (!clearDirectLine) {
			boolean targetMoved = targetPos.squaredDistanceTo(lastPathTargetPos) > 1.5 * 1.5;
			if (activePath == null || activePath.isFinished() || (pathRecalcCooldown == 0 && (targetMoved || stuckTicks >= 6))) {
				if (this.getNavigation() instanceof MobNavigation nav) {
					nav.setCanOpenDoors(true);
					nav.setCanSwim(true);
				}
				Path computed = this.getNavigation().findPathTo(target, 0);
				if (computed == null || !computed.reachesTarget()) {
					// If player is hovering in mid-air (e.g. Creative flight behind a wall), path to ground below player!
					BlockPos groundPos = findGroundBelow(world, target.getBlockPos());
					if (groundPos != null) {
						Path groundPath = this.getNavigation().findPathTo(groundPos, 1);
						if (groundPath != null && groundPath.getLength() > 0 && (computed == null || groundPath.reachesTarget())) {
							computed = groundPath;
						}
					}
				}
				if (computed != null && computed.getLength() > 0) {
					activePath = computed;
					// Skip node 0 if we are already standing on it
					if (activePath.getLength() > 1) {
						Vec3d n0 = activePath.getNodePosition(this, 0);
						if (Math.hypot(n0.x - myPos.x, n0.z - myPos.z) < 0.85) {
							activePath.next();
						}
					}
				} else {
					activePath = null;
				}
				lastPathTargetPos = targetPos;
				pathRecalcCooldown = 5;
			}

			if (activePath != null && !activePath.isFinished()) {
				// Advance through reached waypoints
				while (!activePath.isFinished()) {
					Vec3d wp = activePath.getNodePosition(this);
					double wpHoriz = Math.hypot(wp.x - myPos.x, wp.z - myPos.z);
					double wpDy = Math.abs(wp.y - myPos.y);
					if (wpHoriz < 1.15 && wpDy < 1.8) {
						activePath.next();
					} else {
						break;
					}
				}

				if (!activePath.isFinished()) {
					// Lookahead corner smoothing: if we have clear line to node+1 or node+2, cut the corner smoothly!
					int idx = activePath.getCurrentNodeIndex();
					int bestIdx = idx;
					int maxLook = Math.min(activePath.getLength() - 1, idx + 3);
					for (int probe = maxLook; probe > idx; probe--) {
						Vec3d probePos = activePath.getNodePosition(this, probe);
						if (Math.abs(probePos.y - myPos.y) <= 0.75 && hasClearHorizontalPath(world, myPos, probePos)) {
							bestIdx = probe;
							break;
						}
					}
					steerPos = activePath.getNodePosition(this, bestIdx);
					followingAStar = true;
				}
			}
		} else {
			activePath = null;
		}

		double dx = steerPos.x - myPos.x;
		double dy = steerPos.y - myPos.y;
		double dz = steerPos.z - myPos.z;
		double horizDist = Math.sqrt(dx * dx + dz * dz);

		if (horizDist > 1e-4) {
			float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
			this.setYaw(targetYaw);
			this.bodyYaw = targetYaw;
			this.headYaw = targetYaw;
		}

		double dirX = horizDist > 1e-4 ? dx / horizDist : 0.0;
		double dirZ = horizDist > 1e-4 ? dz / horizDist : 0.0;

		// Source Engine style acceleration + crisp cornering when following shortest A* path
		float baseSpeed = getMoveSpeedStat();
		double wishSpeed = baseSpeed * (settings.sourceBhopPhysics ? 1.06 : 0.85);
		if (this.isTouchingWater()) {
			wishSpeed *= 1.05;
		}

		// Snappier steering around A* corners so we don't overshoot doorways/walls
		double accel = followingAStar
			? (this.isOnGround() ? 0.36 : 0.20)
			: (this.isOnGround() ? 0.25 : 0.14);
		if (!settings.sourceBhopPhysics) accel = 0.38;

		double desiredVx = dirX * wishSpeed;
		double desiredVz = dirZ * wishSpeed;
		sourceVelX += (desiredVx - sourceVelX) * accel;
		sourceVelZ += (desiredVz - sourceVelZ) * accel;

		double curSpeed = Math.hypot(sourceVelX, sourceVelZ);
		double maxSpeed = wishSpeed * (settings.sourceBhopPhysics ? 1.24 : 1.02);
		if (curSpeed > maxSpeed && curSpeed > 1e-5) {
			double scale = maxSpeed / curSpeed;
			sourceVelX *= scale;
			sourceVelZ *= scale;
		}

		// Slam open doors / fence gates / trapdoors WELL ahead so Nextbot walks straight through smoothly!
		slamDoorsAhead(world, dirX, dirZ);
		boolean nearDoorOrLowCeiling = isNearDoorway(world, dirX, dirZ) || hasLowCeiling(world, dirX, dirZ);

		// Track if stuck horizontally
		if (this.age % 6 == 0) {
			double moved = myPos.distanceTo(lastCheckPos);
			if (moved < 0.22 && directHorizDist > 1.8) {
				stuckTicks += 6;
			} else {
				stuckTicks = Math.max(0, stuckTicks - 4);
			}
			lastCheckPos = myPos;
		}

		// Smart jumping:
		// - NEVER jump/bhop near doorways or under 2-block-tall ceilings so Nextbots walk cleanly through doors!
		// - Follow A* height steps smoothly without blindly bouncing on high walls we can walk around
		// - High-vault only if NO walkable A* path exists (e.g. player on pillar/roof) or genuinely stuck
		Vec3d currentVel = this.getVelocity();
		double velY = currentVel.y;
		float jumpPower = getJumpStrengthStat();

		boolean wallAhead = hasSolidObstacleAhead(world, dirX, dirZ);
		boolean highWallAhead = hasHighObstacleAhead(world, dirX, dirZ);
		boolean needClimbStep = dy > 0.35;
		boolean needVaultUp = !followingAStar && directDy > 0.85 && directHorizDist < 10.0;

		if (this.isTouchingWater()) {
			velY = Math.max(velY, 0.36);
		} else if (!nearDoorOrLowCeiling && (this.isOnGround() || stuckTicks >= 12) && jumpCooldownTicks == 0) {
			if (needClimbStep && (wallAhead || horizDist < 2.2)) {
				velY = Math.min(1.05, Math.max(0.50, jumpPower * 0.88));
				jumpCooldownTicks = 6;
			} else if (this.horizontalCollision || (wallAhead && !followingAStar) || stuckTicks >= 12) {
				double boost = (!followingAStar && (highWallAhead || directDy > 1.6 || stuckTicks >= 18)) ? 1.35 : 0.96;
				velY = Math.min(1.22, jumpPower * boost);
				sourceVelX += dirX * 0.12;
				sourceVelZ += dirZ * 0.12;
				jumpCooldownTicks = 6;
				if (stuckTicks >= 18) {
					stuckTicks = 0;
					activePath = null;
				}
			} else if (needVaultUp) {
				velY = Math.min(1.18, jumpPower * 1.15);
				jumpCooldownTicks = 8;
			} else if (settings.sourceBhopPhysics && clearDirectLine && directHorizDist > 2.4 && bhopTimer >= 10) {
				velY = jumpPower * 0.72;
				sourceVelX += dirX * 0.08;
				sourceVelZ += dirZ * 0.08;
				bhopTimer = 0;
				jumpCooldownTicks = 6;
			}
		} else if (nearDoorOrLowCeiling && this.isOnGround() && needClimbStep && wallAhead && jumpCooldownTicks == 0) {
			// Gentle step-up only if there's an actual 1-block stair right at a door threshold
			velY = 0.44;
			jumpCooldownTicks = 8;
		}

		this.setVelocity(sourceVelX, velY, sourceVelZ);
		this.velocityDirty = true;

		checkContactKills(world, settings);
	}

	/**
	 * Checks whether a straight horizontal corridor from `from` to `to` is free of blocking walls
	 * (checks both feet+0.4 and chest+1.4 heights with a slight side margin for entity width).
	 */
	private boolean hasClearHorizontalPath(ServerWorld world, Vec3d from, Vec3d to) {
		double dx = to.x - from.x;
		double dz = to.z - from.z;
		double len = Math.hypot(dx, dz);
		if (len < 0.5) return true;

		double perpX = (-dz / len) * 0.42;
		double perpZ = (dx / len) * 0.42;

		double[] heights = {0.45, 1.45};
		double[] sides = {-1.0, 0.0, 1.0};

		for (double h : heights) {
			for (double s : sides) {
				Vec3d a = new Vec3d(from.x + perpX * s, from.y + h, from.z + perpZ * s);
				Vec3d b = new Vec3d(to.x + perpX * s, to.y + h, to.z + perpZ * s);
				HitResult hit = world.raycast(new RaycastContext(
					a, b,
					RaycastContext.ShapeType.COLLIDER,
					RaycastContext.FluidHandling.NONE,
					this
				));
				if (hit.getType() != HitResult.Type.MISS) {
					return false;
				}
			}
		}
		return true;
	}

	private BlockPos findGroundBelow(ServerWorld world, BlockPos start) {
		for (int dy = 0; dy <= 16; dy++) {
			BlockPos check = start.down(dy);
			if (!world.getBlockState(check.down()).getCollisionShape(world, check.down()).isEmpty()
				&& world.getBlockState(check).getCollisionShape(world, check).isEmpty()) {
				return check;
			}
		}
		return null;
	}

	private ServerPlayerEntity findNearestTarget(ServerWorld world) {
		List<ServerPlayerEntity> players = world.getPlayers();
		ServerPlayerEntity best = null;
		double bestDistSq = 128.0 * 128.0;

		for (ServerPlayerEntity p : players) {
			if (!p.isAlive() || p.isSpectator()) continue;
			double dSq = this.squaredDistanceTo(p);
			if (dSq < bestDistSq) {
				bestDistSq = dSq;
				best = p;
			}
		}
		return best;
	}

	private boolean isDoorLike(BlockState state) {
		return state.getBlock() instanceof DoorBlock
			|| state.getBlock() instanceof FenceGateBlock
			|| state.getBlock() instanceof TrapdoorBlock;
	}

	private boolean isNearDoorway(ServerWorld world, double dirX, double dirZ) {
		BlockPos base = this.getBlockPos();
		for (int ox = -1; ox <= 1; ox++) {
			for (int oz = -1; oz <= 1; oz++) {
				for (int oy = 0; oy <= 1; oy++) {
					if (isDoorLike(world.getBlockState(base.add(ox, oy, oz)))) {
						return true;
					}
				}
			}
		}
		// Also check 2 blocks ahead along movement direction so we stop hopping BEFORE reaching the door frame
		for (double dist = 1.0; dist <= 2.6; dist += 0.8) {
			BlockPos ahead = BlockPos.ofFloored(this.getX() + dirX * dist, this.getY(), this.getZ() + dirZ * dist);
			if (isDoorLike(world.getBlockState(ahead)) || isDoorLike(world.getBlockState(ahead.up()))) {
				return true;
			}
		}
		return false;
	}

	private boolean hasLowCeiling(ServerWorld world, double dirX, double dirZ) {
		// Check directly above head (Y+2) and 1-2 blocks ahead (Y+2): if there's a lintel/ceiling, don't jump!
		BlockPos aboveSelf = BlockPos.ofFloored(this.getX(), this.getY() + 2.1, this.getZ());
		if (!world.getBlockState(aboveSelf).getCollisionShape(world, aboveSelf).isEmpty()) {
			return true;
		}
		for (double dist = 0.9; dist <= 2.0; dist += 0.9) {
			BlockPos aboveAhead = BlockPos.ofFloored(this.getX() + dirX * dist, this.getY() + 2.1, this.getZ() + dirZ * dist);
			if (!world.getBlockState(aboveAhead).getCollisionShape(world, aboveAhead).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	private boolean hasSolidObstacleAhead(ServerWorld world, double dirX, double dirZ) {
		double checkX = this.getX() + dirX * 1.0;
		double checkZ = this.getZ() + dirZ * 1.0;
		BlockPos feet = BlockPos.ofFloored(checkX, this.getY() + 0.25, checkZ);
		BlockPos torso = feet.up();
		BlockState sFeet = world.getBlockState(feet);
		BlockState sTorso = world.getBlockState(torso);
		boolean feetBlocked = !isDoorLike(sFeet) && !sFeet.getCollisionShape(world, feet).isEmpty();
		boolean torsoBlocked = !isDoorLike(sTorso) && !sTorso.getCollisionShape(world, torso).isEmpty();
		return feetBlocked || torsoBlocked;
	}

	private boolean hasHighObstacleAhead(ServerWorld world, double dirX, double dirZ) {
		double checkX = this.getX() + dirX * 1.0;
		double checkZ = this.getZ() + dirZ * 1.0;
		BlockPos twoHigh = BlockPos.ofFloored(checkX, this.getY() + 1.5, checkZ);
		BlockState state = world.getBlockState(twoHigh);
		return !isDoorLike(state) && !state.getCollisionShape(world, twoHigh).isEmpty();
	}

	private void slamDoorsAhead(ServerWorld world, double dirX, double dirZ) {
		// Open any closed doors/gates within 1..3 blocks ahead AND around current position so Nextbots walk straight through!
		for (double dist = 0.0; dist <= 3.0; dist += 0.75) {
			double cx = this.getX() + dirX * dist;
			double cz = this.getZ() + dirZ * dist;
			for (int ox = -1; ox <= 1; ox++) {
				for (int oz = -1; oz <= 1; oz++) {
					if (dist > 0.1 && (ox != 0 || oz != 0)) continue;
					for (int dy = 0; dy <= 1; dy++) {
						BlockPos pos = BlockPos.ofFloored(cx + ox * 0.65, this.getY() + dy, cz + oz * 0.65);
						BlockState state = world.getBlockState(pos);
						if (state.getBlock() instanceof DoorBlock door && !door.isOpen(state)) {
							door.setOpen(this, world, state, pos, true);
							world.playSound(null, pos, SoundEvents.ENTITY_ZOMBIE_ATTACK_WOODEN_DOOR, this.getSoundCategory(), 0.9f, 0.9f);
						} else if (state.getBlock() instanceof FenceGateBlock && !state.get(FenceGateBlock.OPEN)) {
							world.setBlockState(pos, state.with(FenceGateBlock.OPEN, true), 10);
						} else if (state.getBlock() instanceof TrapdoorBlock && !state.get(TrapdoorBlock.OPEN)) {
							world.setBlockState(pos, state.with(TrapdoorBlock.OPEN, true), 10);
						}
					}
				}
			}
		}
	}

	private void checkContactKills(ServerWorld world, ModSettings settings) {
		float radius = getKillRadius();
		double radiusSq = radius * radius;
		long nowMs = System.currentTimeMillis();

		for (ServerPlayerEntity player : world.getPlayers()) {
			if (!player.isAlive() || player.isSpectator()) continue;

			double dx = player.getX() - this.getX();
			double dy = (player.getY() + 0.9) - (this.getY() + 1.1);
			double dz = player.getZ() - this.getZ();
			double distSq = dx * dx + dy * dy * 0.55 + dz * dz;
			if (distSq > radiusSq) continue;

			Long lastHit = killCooldowns.get(player.getUuid());
			if (lastHit != null && nowMs - lastHit < 750L) continue;
			killCooldowns.put(player.getUuid(), nowMs);

			Vec3d pushDir = new Vec3d(dx, 0.0, dz);
			if (pushDir.lengthSquared() < 1e-4) {
				pushDir = new Vec3d(sourceVelX, 0.0, sourceVelZ);
			}
			if (pushDir.lengthSquared() < 1e-4) {
				pushDir = new Vec3d(1.0, 0.0, 0.0);
			} else {
				pushDir = pushDir.normalize();
			}

			float forceMult = settings.ragdollForceMultiplier;
			Vec3d launchVel = new Vec3d(
				pushDir.x * (1.35 + getMoveSpeedStat() * 1.1) * forceMult,
				(0.62 + 0.25 * this.random.nextDouble()) * forceMult,
				pushDir.z * (1.35 + getMoveSpeedStat() * 1.1) * forceMult
			);

			boolean isCreative = player.isCreative();
			if (isCreative && !settings.killCreativePlayers) {
				player.setVelocity(launchVel.x * 1.2, launchVel.y * 1.1, launchVel.z * 1.2);
				player.velocityDirty = true;
				player.networkHandler.sendPacket(new net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket(player));
				continue;
			}

			if (isInstantKill()) {
				NextbotNetworking.broadcastSourceDeath(
					world,
					player,
					launchVel,
					getBotDisplayName(),
					getProfileId(),
					true
				);

				player.setVelocity(launchVel);
				player.velocityDirty = true;

				if (isCreative) {
					player.damage(world, world.getDamageSources().genericKill(), Float.MAX_VALUE);
				} else {
					boolean damaged = player.damage(world, world.getDamageSources().mobAttack(this), 10000.0f);
					if (player.isAlive() && !damaged) {
						player.damage(world, world.getDamageSources().genericKill(), 10000.0f);
					}
				}
			} else {
				player.setVelocity(launchVel);
				player.velocityDirty = true;
				float damageAmt = 10.0f;
				if (player.getHealth() <= damageAmt) {
					NextbotNetworking.broadcastSourceDeath(
						world,
						player,
						launchVel,
						getBotDisplayName(),
						getProfileId(),
						true
					);
				}
				player.damage(world, world.getDamageSources().mobAttack(this), damageAmt);
			}
		}
	}

	@Override
	protected void writeCustomData(WriteView view) {
		super.writeCustomData(view);
		view.putString("NbProfileId", getProfileId());
		view.putString("NbDisplayName", getBotDisplayName());
		view.putString("NbMediaPath", getMediaPath());
		view.putString("NbSoundPath", getSoundPath());
		view.putFloat("NbSpeed", getMoveSpeedStat());
		view.putFloat("NbJump", getJumpStrengthStat());
		view.putFloat("NbWidth", getVisualWidth());
		view.putFloat("NbHeight", getVisualHeight());
		view.putFloat("NbSoundVolume", getSoundVolumeStat());
		view.putFloat("NbSoundRange", getSoundRangeStat());
		view.putBoolean("NbInstantKill", isInstantKill());
		view.putFloat("NbKillRadius", getKillRadius());
	}

	@Override
	protected void readCustomData(ReadView view) {
		super.readCustomData(view);
		NextbotProfile def = NextbotConfigManager.getObungaProfile();
		applyProfileData(
			view.getString("NbProfileId", def.id),
			view.getString("NbDisplayName", def.displayName),
			view.getString("NbMediaPath", def.mediaPath),
			view.getString("NbSoundPath", def.soundPath),
			view.getFloat("NbSpeed", def.speed),
			view.getFloat("NbJump", def.jumpStrength),
			view.getFloat("NbWidth", def.width),
			view.getFloat("NbHeight", def.height),
			view.getFloat("NbSoundVolume", def.soundVolume),
			view.getFloat("NbSoundRange", def.soundRange),
			view.getBoolean("NbInstantKill", def.instantKill),
			view.getFloat("NbKillRadius", def.killRadius)
		);
	}

	@Override
	public boolean canBeLeashed() {
		return false;
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	@Override
	public void pushAwayFrom(Entity entity) {
		// Nextbots cannot be pushed or knocked away
	}
}
