package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Walks to a mob or a place: plans the route, follows it, and moves the view. Used by hunt and waypoint mode. */
class Walker {
	enum Result { WALKING, ARRIVED, FAILED }

	private static final Set<String> HARMFUL = Set.of("minecraft:cactus", "minecraft:magma_block",
			"minecraft:fire", "minecraft:soul_fire", "minecraft:campfire", "minecraft:soul_campfire",
			"minecraft:sweet_berry_bush", "minecraft:wither_rose", "minecraft:powder_snow",
			"minecraft:cobweb", "minecraft:nether_portal", "minecraft:end_portal");
	private static final double[] AIM_HEIGHTS = {0.6, 0.85, 0.75};

	private final Random random = new Random();
	private int tick;

	// route
	private PathFinder finder;
	private List<PathFinder.Node> path;
	private int step;
	private int planned;
	private Vec3 plannedFor;
	private int stuck;
	private int stuckCheck;
	private Vec3 lastPos;
	private boolean recentre;
	private int lastStep;
	private final Deque<Escape.Move> escape = new ArrayDeque<>();
	private int escapeTicks;
	private int turnUntil; // a new goal: turn towards it before walking, instead of stepping backwards
	private PathFinder.Move leaping;
	private int progressAt; // when the player last got closer to the next step
	private int progressStep;
	private double progressLeft;
	private int bans;
	private final Set<PathFinder.Node> badSpots = new HashSet<>();
	private final Set<PathFinder.Move> badMoves = new HashSet<>();
	private int badMovesSince;
	private boolean sprinting;

	// view
	boolean smooth; // speeds up and slows down like a hand on a mouse
	double turnSkill = 1;
	private float yawSpeed;
	private float pitchSpeed;

	/** Call once per tick, before anything else. */
	void tick() {
		tick++;
	}

	/** Forgets the route and everything learned about the last goal. */
	void newGoal(boolean turnFirst) {
		badSpots.clear();
		bans = 0;
		dropPath();
		turnUntil = turnFirst ? tick + 40 : 0;
	}

	void reset() {
		badMoves.clear();
		yawSpeed = pitchSpeed = 0;
		newGoal(false);
	}

	/**
	 * Walks one tick towards the goal. at: where the goal is now. watch: a mob to look at once it is near,
	 * or null. after: where it goes next, to look at near the end of the route, or null.
	 */
	Result go(Minecraft client, LocalPlayer player, PathFinder.Goal goal, Vec3 at, Runnable watch, Vec3 after) {
		Config config = AutoFarmer.config;
		boolean stable = player.onGround() || player.isInWater();
		PathFinder.Skills skills = skills(player);
		if (tick - badMovesSince > 1200) { // blocks may have changed: give them another chance
			badMoves.clear();
			badMovesSince = tick;
		}
		if (leaping != null && stable) { // landed: remember jumps that don't work out
			PathFinder.Node to = leaping.to();
			boolean left = flat(player, leaping.from()) > 0.9;
			if (left || tick - planned > 100) {
				if (to.h() - player.getY() > 0.7) badMoves.add(leaping);
				leaping = null;
			}
		}
		// a far away goal has to move further before the route is worth changing
		double enough = Math.max(1.5, at.distanceTo(player.position()) * 0.2);
		boolean moved = plannedFor != null && plannedFor.distanceTo(at) > enough;
		if ((path == null || (moved && tick - planned >= 15)) && stable) {
			if (moved) badSpots.clear();
			if (!plan(client, player, goal, at)) return fail(client);
		}
		if (path == null) return Result.WALKING; // in the air: plan after landing
		if (followEscape(client)) return Result.WALKING;

		// move on to the furthest nearby step already reached
		for (int i = Math.min(path.size() - 1, step + 7); i >= step; i--) {
			PathFinder.Node node = path.get(i);
			double close = i == path.size() - 1 ? 0.3 : 0.5;
			boolean passed = i < path.size() - 1 && player.onGround() && within(player, node)
					&& passed(player, node, path.get(i + 1));
			if ((flat(player, node) < close || passed) && Math.abs(node.h() - player.getY()) < 0.8) {
				step = i + 1;
				break;
			}
		}
		if (step >= path.size()) { // the end of the route: plan again if this isn't the goal yet
			badSpots.add(path.get(path.size() - 1));
			dropPath();
			release(client);
			return Result.ARRIVED;
		}
		// no closer to the next step for a while: never take that step again, and find another way
		double left = flat(player, path.get(step)) + Math.abs(path.get(step).h() - player.getY()) * 0.5;
		if (step != progressStep || left < progressLeft - 0.25 || tick < turnUntil) {
			progressAt = tick;
			progressStep = step;
			progressLeft = left;
		} else if (tick - progressAt > (skills.boosted() ? 70 : 50) && stable) {
			if (step > 0) badMoves.add(new PathFinder.Move(path.get(step - 1), path.get(step)));
			if (++bans > 5) return fail(client);
			replan();
			resetStuck();
			return Result.WALKING;
		}
		// cut corners where the ground is open, instead of following the block grid
		PathFinder.Node to = path.get(step);
		for (int i = Math.min(path.size() - 1, step + 8); i > step; i--) {
			if (finder.straight(player.getX(), player.getY(), player.getZ(), path.get(i))) {
				to = path.get(i);
				step = i; // the steps before it are no longer needed
				break;
			}
		}
		PathFinder.Node before = step > 0 ? path.get(step - 1) : null;
		boolean leap = before != null && Math.hypot(to.x() - before.x(), to.z() - before.z()) > 1.5
				&& !finder.straight(player.getX(), player.getY(), player.getZ(), to);

		// fallen or knocked off the route: plan again from here
		boolean tooHigh = to.h() - player.getY() > Math.max(1.3, skills.jump() + 0.3);
		boolean onLowHalf = tooHigh && before != null && flat(player, before) < 1.2
				&& before.h() - player.getY() > 0.3 && before.h() - player.getY() < 0.7;
		if (onLowHalf) recentre = true; // low part of a stair: get onto its top before jumping
		boolean offLeap = leap && (flat(player, before) > 1.2 || Math.abs(before.h() - player.getY()) > 0.7);
		if (player.onGround() && ((tooHigh && !onLowHalf) || (leap ? offLeap && flat(player, to) > 1.5
				: flat(player, to) > 2.5
						&& !finder.straight(player.getX(), player.getY(), player.getZ(), to)))) {
			replan();
			return Result.WALKING;
		}
		if (recentre && step > 0) {
			if (flat(player, before) < 0.15 || flat(player, before) > 1.2
					|| (!onLowHalf && tick - stuckCheck > 10)) recentre = false;
			else to = before;
		}

		if (tick - stuckCheck >= 10) {
			// hopping on the spot is not getting anywhere either, so height doesn't count
			boolean still = lastPos != null && step == lastStep
					&& Math.hypot(lastPos.x - player.getX(), lastPos.z - player.getZ()) < 0.3;
			stuck = still ? stuck + 1 : 0;
			lastPos = player.position();
			lastStep = step;
			stuckCheck = tick;
			if (stuck > 0 && !player.isInWater() && startEscape(client, player, path.get(step))) return Result.WALKING;
		}

		double dx = to.cx() - player.getX(), dz = to.cz() - player.getZ();
		double distance = Math.hypot(dx, dz);
		if (leap && !recentre) look(player, yaw(to.x() - before.x(), to.z() - before.z()), 0);
		else lookAhead(player, to, at, watch, after);
		if (tick < turnUntil) {
			if (Math.abs(turn(yaw(dx, dz) - player.getYRot())) > 60) {
				release(client);
				resetStuck();
				return Result.WALKING;
			}
			turnUntil = 0;
		}

		double rise = to.h() - player.getY();
		if (!stable && (rise < 0 || leaping != null)) {
			steerInAir(client, player, leaping != null);
			return Result.WALKING;
		}
		if (leap && !recentre) {
			leap(client, player, before, to);
			return Result.WALKING;
		}
		boolean moving = move(client, player, dx, dz, config.sprint && distance > 3);

		boolean jump = player.isInWater() || (stuck >= 2 && moving);
		if (moving && rise > 0.6 && player.onGround()) {
			// jump just before the ledge, once lined up with it; walk up stairs, unless they face the wrong way
			boolean alongX = Math.abs(dx) > Math.abs(dz);
			double ahead = alongX ? Math.abs(dx) : Math.abs(dz);
			double aside = alongX ? Math.abs(dz) : Math.abs(dx);
			boolean diagonal = before != null && before.x() != to.x() && before.z() != to.z();
			jump |= player.horizontalCollision || (!isStairs(client, to.x(), to.y() - 1, to.z())
					&& (diagonal ? distance < 1.35 : ahead < 1.2 && aside < 0.25));
		}
		client.options.keyJump.setDown(jump);
		return Result.WALKING;
	}

	/** How fast a jump starts, to reach the height that is set for jump boost mode. */
	private static double jumpSpeed() {
		Config config = AutoFarmer.config;
		for (double speed = 0.42; ; speed += 0.1) { // each level of the effect adds 0.1
			double height = 0;
			for (double up = speed; up > 0; up = (up - 0.08) * 0.98) height += up;
			if (!config.jumpBoost || height >= config.jumpHeight || speed > 3) return speed;
		}
	}

	private boolean startEscape(Minecraft client, LocalPlayer player, PathFinder.Node to) {
		Vec3 speed = player.getDeltaMovement();
		PathFinder ground = finder(client, player, Set.of());
		escape.clear();
		escape.addAll(new Escape((x, y, z) -> boxes(client, x, y, z), ground::safe).find(
				player.getX(), player.getY(), player.getZ(), speed.x, speed.y, speed.z, player.onGround(),
				jumpSpeed(), player.getYRot(), to.cx(), to.h(), to.cz()));
		escapeTicks = 0;
		recentre = false;
		return followEscape(client);
	}

	/** Presses the keys of the way out that was found. Returns false if there is none (any more). */
	private boolean followEscape(Minecraft client) {
		if (escape.isEmpty()) return false;
		Escape.Move move = escape.peek();
		press(client, move.eighth(), true);
		sprint(client, false);
		client.options.keyJump.setDown(move.jump());
		if (++escapeTicks >= Escape.TICKS) {
			escape.poll();
			escapeTicks = 0;
		}
		return true;
	}

	private static List<double[]> boxes(Minecraft client, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		BlockState state = client.level.getBlockState(pos);
		if (state.isAir()) return List.of();
		List<double[]> boxes = new ArrayList<>();
		for (AABB box : state.getCollisionShape(client.level, pos).toAabbs()) {
			boxes.add(new double[] {x + box.minX, y + box.minY, z + box.minZ, x + box.maxX, y + box.maxY, z + box.maxZ});
		}
		return boxes;
	}

	private Result fail(Minecraft client) {
		dropPath();
		release(client);
		return Result.FAILED;
	}

	/** Runs up to the edge in the middle of the block, then jumps. */
	private void leap(Minecraft client, LocalPlayer player, PathFinder.Node from, PathFinder.Node to) {
		int sx = Integer.signum(to.x() - from.x()), sz = Integer.signum(to.z() - from.z());
		double px = player.getX() - from.cx(), pz = player.getZ() - from.cz();
		double ahead = px * sx + pz * sz;
		double aside = Math.abs(px * sz) + Math.abs(pz * sx);
		client.options.keyJump.setDown(false);
		if (aside > 0.3 && ahead > 0.1) { // line up first, by going sideways only
			move(client, player, -px * Math.abs(sz), -pz * Math.abs(sx), false);
			return;
		}
		// sprinting needs the view to face that way
		if (ahead > 0.2 && Math.abs(turn(yaw(sx, sz) - player.getYRot())) > 22) {
			release(client);
			return;
		}
		boolean moving = move(client, player, to.cx() - player.getX(), to.cz() - player.getZ(), true);
		if (moving && ahead > 0.25) {
			client.options.keyJump.setDown(true);
			leaping = new PathFinder.Move(from, to);
		}
	}

	/** Speeds up or brakes in the air, to land on whichever step of the route it is flying towards. */
	private void steerInAir(Minecraft client, LocalPlayer player, boolean sprint) {
		client.options.keyJump.setDown(false);
		Vec3 speed = player.getDeltaMovement();
		double bestX = 0, bestZ = 0, best = Double.MAX_VALUE;
		PathFinder.Node to = path.get(step);
		for (int n = step; n < Math.min(path.size(), step + 6); n++) {
			PathFinder.Node node = path.get(n);
			if (n > step && node.h() > player.getY()) break;
			double y = player.getY(), fall = speed.y;
			double drift = 0, part = 1;
			for (int i = 0; i < 100 && (fall > 0 || y > node.h()); i++) { // how far it would still drift
				drift += part;
				part *= 0.91;
				y += fall;
				fall = (fall - 0.08) * 0.98;
			}
			double x = node.cx() - player.getX() - speed.x * drift;
			double z = node.cz() - player.getZ() - speed.z * drift;
			if (Math.hypot(x, z) < best - 0.1) {
				best = Math.hypot(x, z);
				bestX = x;
				bestZ = z;
				to = node;
			}
		}
		boolean past = bestX * speed.x + bestZ * speed.z < 0;
		boolean fine = best < (skills(player).boosted() ? 1 : 2.5)
				&& finder.safe(to.cx() - bestX, to.h(), to.cz() - bestZ);
		if (best < 0.15 || (past && fine)) release(client); // landing a little further on does no harm
		else if (past || sprint) move(client, player, bestX, bestZ, sprint);
		else move(client, player, to.cx() - player.getX(), to.cz() - player.getZ(), false);
	}

	/**
	 * Where to look while walking: at the mob once it is near and in sight, otherwise well ahead along
	 * the route. Never at the next block, because then every small step would swing the view around.
	 */
	private void lookAhead(LocalPlayer player, PathFinder.Node to, Vec3 at, Runnable watch, Vec3 after) {
		if (watch != null) {
			watch.run();
			return;
		}
		double x = to.cx(), z = to.cz(), h = to.h();
		for (int i = step; i < path.size() && Math.hypot(x - player.getX(), z - player.getZ()) < 4; i++) {
			x = path.get(i).cx();
			z = path.get(i).cz();
			h = path.get(i).h();
		}
		if (Math.hypot(x - player.getX(), z - player.getZ()) < 2.5) { // the route ends here
			Vec3 next = after != null ? after : at;
			x = next.x;
			z = next.z;
			h = next.y;
		}
		double dx = x - player.getX(), dz = z - player.getZ();
		double flat = Math.hypot(dx, dz);
		if (flat < 1) { // on top of it: turning now would only swing the view, so just level it
			look(player, player.getYRot(), 0);
			return;
		}
		// eye height above the route: level on flat ground, slightly up or down on slopes
		float pitch = (float) -Math.toDegrees(Math.atan2(h + 1.62 - player.getEyeY(), Math.max(6, flat)));
		look(player, yaw(dx, dz), Math.max(-8f, Math.min(8f, pitch)));
	}

	/**
	 * Looks at the part of the mob closest to eye level, so the view stays level whenever it can.
	 * attempt: above 0 if the last tries were blocked. side and up: how far off the exact middle to aim.
	 */
	void lookAt(LocalPlayer player, LivingEntity mob, int attempt, double side, double up) {
		AABB box = mob.getBoundingBox();
		double height = box.maxY - box.minY;
		double y = Math.max(box.minY + height * 0.3, Math.min(box.maxY - height * 0.15, player.getEyeY() - 0.1));
		if (attempt > 0) y = box.minY + height * AIM_HEIGHTS[attempt % AIM_HEIGHTS.length];
		y += height * up;
		double dx = mob.getX() - player.getX(), dz = mob.getZ() - player.getZ();
		double flat = Math.max(0.5, Math.hypot(dx, dz));
		double shift = side * (box.maxX - box.minX) / flat;
		look(player, yaw(dx - dz * shift, dz + dx * shift),
				(float) -Math.toDegrees(Math.atan2(y - player.getEyeY(), flat)));
	}

	static PathFinder.Goal goal(LivingEntity mob, double reach) {
		AABB box = mob.getBoundingBox();
		return new PathFinder.Goal(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
				mob.getEyeY(), Math.max(2.2, reach) - 0.5, false);
	}

	/** Drops the route but keeps count of how long the player has been stuck. */
	private void replan() {
		path = null;
		recentre = false;
	}

	private static boolean within(LocalPlayer player, PathFinder.Node node) {
		return Math.floor(player.getX()) == node.x() && Math.floor(player.getZ()) == node.z();
	}

	/** True if the player is already past the middle of this block, on the way to the next one. */
	private static boolean passed(LocalPlayer player, PathFinder.Node node, PathFinder.Node next) {
		return (player.getX() - node.cx()) * (next.x() - node.x())
				+ (player.getZ() - node.cz()) * (next.z() - node.z()) > 0;
	}

	private boolean plan(Minecraft client, LocalPlayer player, PathFinder.Goal goal, Vec3 at) {
		finder = finder(client, player, badSpots);
		for (int attempt = 0; attempt < 6; attempt++) {
			path = finder.find(player.getX(), player.getY(), player.getZ(), goal);
			if (path == null || path.size() > 1 || flat(player, path.get(0)) > 0.3) break;
			badSpots.add(path.get(0)); // already here, but this spot isn't good enough
			path = null;
		}
		step = 0;
		planned = tick;
		plannedFor = at;
		if (path == null) return false;
		// leaning over an edge above the first block: step down to it before going on
		PathFinder.Node first = path.get(0);
		boolean leapNext = path.size() > 1 && Math.hypot(path.get(1).x() - first.x(), path.get(1).z() - first.z()) > 1.5;
		boolean offBlock = player.getY() - first.h() > 0.6 && (leapNext || flat(player, first) > 0.8);
		if (path.size() > 1 && !offBlock) step = 1; // the first one is where you already are
		return true;
	}

	private PathFinder finder(Minecraft client, LocalPlayer player, Set<PathFinder.Node> badSpots) {
		return new PathFinder((x, y, z) -> cell(client, x, y, z), badSpots, badMoves, skills(player));
	}

	private static PathFinder.Skills skills(LocalPlayer player) {
		Config config = AutoFarmer.config;
		int drop = !config.fallDamage ? 40 : player.getHealth() - 2 < config.minHealth + 2 ? 3 : 5;
		return new PathFinder.Skills(drop, config.fallDamage, config.leaps, config.jumpBoost ? config.jumpHeight : 1.2);
	}

	private static double cell(Minecraft client, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		BlockState state = client.level.getBlockState(pos);
		if (state.isAir()) return 0;
		if (HARMFUL.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())
				|| client.level.getFluidState(pos).is(FluidTags.LAVA)) return PathFinder.HAZARD;
		VoxelShape shape = state.getCollisionShape(client.level, pos);
		if (!shape.isEmpty()) return shape.max(Direction.Axis.Y);
		return client.level.getFluidState(pos).is(FluidTags.WATER) ? PathFinder.WATER : 0;
	}

	private static boolean isStairs(Minecraft client, int x, int y, int z) {
		return BuiltInRegistries.BLOCK.getKey(client.level.getBlockState(new BlockPos(x, y, z)).getBlock())
				.toString().contains("stairs");
	}

	private static double flat(LocalPlayer player, PathFinder.Node node) {
		return Math.hypot(node.cx() - player.getX(), node.cz() - player.getZ());
	}

	private void dropPath() {
		path = null;
		recentre = false;
		plannedFor = null;
		leaping = null;
		escape.clear();
		resetStuck();
	}

	void resetStuck() {
		stuck = 0;
		lastPos = null;
		stuckCheck = tick;
		progressAt = tick;
		progressStep = -1;
	}

	// ---- controls ----

	private static float yaw(double dx, double dz) {
		return (float) Math.toDegrees(Math.atan2(-dx, dz));
	}

	/** Turns the head for one tick. */
	private void look(LocalPlayer player, float yaw, float pitch) {
		float yawLeft = turn(yaw - player.getYRot());
		float pitchLeft = pitch - player.getXRot();
		if (smooth) {
			// speeds up, slows down and slightly overshoots, with a little hand shake
			yawSpeed = swing(yawSpeed, yawLeft);
			pitchSpeed = swing(pitchSpeed, pitchLeft);
		} else {
			yawSpeed = Math.max(-18f, Math.min(18f, yawLeft * 0.5f));
			pitchSpeed = Math.max(-18f, Math.min(18f, pitchLeft * 0.5f));
		}
		player.setYRot(player.getYRot() + yawSpeed);
		player.setXRot(Math.max(-90f, Math.min(90f, player.getXRot() + pitchSpeed)));
	}

	/** The same angle, between -180 and 180. */
	private static float turn(float degrees) {
		return (degrees % 360 + 540) % 360 - 180;
	}

	/**
	 * Walks in a direction with whichever of W, A, S and D fit it best, without turning the view.
	 * Returns false if that would mean walking off a cliff or into something harmful.
	 */
	boolean move(Minecraft client, LocalPlayer player, double dx, double dz, boolean sprint) {
		float side = turn(yaw(dx, dz) - player.getYRot()); // 0 = straight ahead, 90 = to the right
		if (player.onGround() && Math.abs(side) > 100 && Math.hypot(dx, dz) > 2) { // a long way: turn first
			release(client);
			return false;
		}
		int eighth = Math.round(side / 45);
		double angle = Math.toRadians(player.getYRot() + eighth * 45);
		boolean safe = !player.onGround() || finder(client, player, Set.of()).safe(
				player.getX() - Math.sin(angle) * 0.7, player.getY(), player.getZ() + Math.cos(angle) * 0.7);
		press(client, eighth, safe);
		sprint(client, safe && sprint && eighth == 0);
		return safe;
	}

	/** Holds the keys for a direction, in steps of 45 degrees to the right of the view. */
	private static void press(Minecraft client, int eighth, boolean on) {
		client.options.keyUp.setDown(on && Math.abs(eighth) <= 1);
		client.options.keyDown.setDown(on && Math.abs(eighth) >= 3);
		client.options.keyRight.setDown(on && eighth >= 1 && eighth <= 3);
		client.options.keyLeft.setDown(on && eighth <= -1 && eighth >= -3);
	}

	private float swing(float speed, float left) {
		double next = speed * 0.45 + left * 0.3 * turnSkill;
		next += random.nextGaussian() * (0.08 + Math.abs(next) * 0.04);
		return (float) Math.max(-32, Math.min(32, next));
	}

	private void sprint(Minecraft client, boolean on) {
		if (on == sprinting) return;
		client.options.keySprint.setDown(on);
		sprinting = on;
	}

	void release(Minecraft client) {
		client.options.keyUp.setDown(false);
		client.options.keyDown.setDown(false);
		client.options.keyLeft.setDown(false);
		client.options.keyRight.setDown(false);
		client.options.keyJump.setDown(false);
		sprint(client, false);
	}
}
