package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Runs once per game tick (20 times a second). */
class Farmer {
	boolean running;

	private int tick;
	private int index;
	private int lastHit;
	private int targetId = -1;
	private int targetSince;
	private int aimSince;
	private int aimTry;
	private int failedInRow;
	private int pauseUntil;
	private final Walker walker = new Walker();
	private final Map<Integer, Integer> ignored = new HashMap<>();

	/** The waypoint being walked to, or the closest one while stopped. */
	int nextPoint(Minecraft client, List<double[]> points) {
		if (running) return index % points.size();
		int closest = 0;
		for (int i = 1; i < points.size(); i++) {
			if (flat(client.player, points.get(i)) < flat(client.player, points.get(closest))) closest = i;
		}
		return closest;
	}

	static String worldKey(Minecraft client) {
		String world = "unknown";
		if (client.getSingleplayerServer() != null) {
			world = client.getSingleplayerServer().getWorldData().getLevelName();
		} else if (client.getCurrentServer() != null) {
			world = client.getCurrentServer().ip;
		}
		return world + "|" + client.level.dimension().identifier();
	}

	/** Makes waypoint i (counted from 0) the next one to walk to. */
	void goTo(int i) {
		index = Math.max(0, i);
		walker.newGoal(false);
	}

	void skip(Minecraft client) {
		if (!running) return;
		goTo(index + 1);
		say(client, "skipped to the next waypoint");
	}

	int next() {
		return index;
	}

	static String entityId(Entity entity) {
		return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
	}

	/** Runs in any loaded world, including LAN and multiplayer servers. */
	static boolean allowed(Minecraft client) {
		return client.player != null && client.level != null;
	}

	/** What you type in the Mob box to pick this entity. */
	static String targetName(Entity entity) {
		if (entity instanceof Player || entity.hasCustomName()) return entity.getPlainTextName().toLowerCase();
		return entityId(entity).replace("minecraft:", "");
	}

	static boolean canTarget(Entity entity) {
		if (!(entity instanceof LivingEntity living) || !living.isAlive()) return false;
		if (entity == Minecraft.getInstance().player) return false;
		return !entityId(entity).equals("minecraft:armor_stand");
	}

	void start(Minecraft client) {
		if (client.player == null) return;
		if (!allowed(client)) {
			say(client, "cannot run: no world is currently loaded");
			return;
		}
		AutoFarmer.hunter.stop(client, "hunt mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		List<double[]> points = AutoFarmer.config.points(worldKey(client));
		if (points.isEmpty() && AutoFarmer.config.mob.isBlank()) {
			say(client, "add a waypoint or choose a mob first");
			return;
		}
		index = 0;
		for (int i = 1; i < points.size(); i++) {
			if (flat(client.player, points.get(i)) < flat(client.player, points.get(index))) index = i;
		}
		ignored.clear();
		targetId = -1;
		failedInRow = 0;
		pauseUntil = 0;
		walker.reset();
		running = true;
		say(client, "waypoint mode started");
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		running = false;
		release(client);
		say(client, reason);
	}

	void tick(Minecraft client) {
		tick++;
		walker.tick();
		if (!running) return;
		LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			running = false;
			release(client);
			return;
		}
		Config config = AutoFarmer.config;
		if (!allowed(client)) {
			stop(client, "stopped: no world is currently loaded");
			return;
		}
		if (!player.isAlive() || (config.healthStop && player.getHealth() < config.minHealth)) {
			stop(client, "stopped: health too low");
			return;
		}
		if (client.gui.screen() != null) { // a menu or chat is open
			release(client);
			walker.newGoal(false);
			return;
		}

		LivingEntity target = findTarget(client, player, config);
		if (target != null) {
			if (target.getId() != targetId) {
				targetId = target.getId();
				targetSince = aimSince = tick;
				aimTry = 0;
				walker.newGoal(false);
			}
			double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));

			if (config.attack && distance <= config.reach) {
				release(client);
				targetSince = tick;
				walker.newGoal(false);
				walker.lookAt(player, target, aimTry, 0, 0);
				boolean aimed = client.hitResult instanceof EntityHitResult hit && hit.getEntity() == target;
				if (aimed) {
					aimSince = tick;
					if (tick - lastHit >= config.attackDelay * 20) {
						// the same as clicking the left mouse button once
						KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyAttack));
						lastHit = tick;
						TestLog.event("hit", targetName(target));
					}
				} else if (tick - aimSince > 10) {
					aimSince = tick;
					if (++aimTry >= 8) ignored.put(target.getId(), tick + 200); // blocked by a wall
				}
				return;
			}

			if (config.chase && distance <= config.chaseRange
					&& Math.abs(target.getY() - player.getY()) < 4) {
				if (tick - targetSince > 160 || walker.go(client, player, Walker.goal(target, config.reach),
						target.position(), null, null) == Walker.Result.FAILED) {
					ignored.put(target.getId(), tick + 300);
					release(client);
					walker.newGoal(false);
				}
				return;
			}
		}

		if (targetId != -1) { // done with that mob: back to the route
			targetId = -1;
			walker.newGoal(false);
		}
		List<double[]> points = config.points(worldKey(client));
		if (!config.patrol || points.isEmpty() || tick < pauseUntil) {
			release(client);
			return;
		}
		index %= points.size();
		double[] point = points.get(index);
		if (flat(player, point) < 1.2 && Math.abs(point[1] - player.getY()) < 2.5) {
			failedInRow = 0;
			if (points.size() == 1) {
				release(client);
				return;
			}
			index = (index + 1) % points.size();
			walker.newGoal(false);
			point = points.get(index);
		}
		double[] next = points.size() > 1 ? points.get((index + 1) % points.size()) : null;
		Walker.Result result = walker.go(client, player, PathFinder.Goal.place(point[0], point[1], point[2], 0.9),
				vec(point), null, next == null ? null : vec(next));
		if (result == Walker.Result.FAILED) {
			if (++failedInRow >= points.size()) { // don't run through the whole route every tick
				say(client, "can't reach any waypoint from here, trying again in 10 seconds");
				failedInRow = 0;
				pauseUntil = tick + 200;
				return;
			}
			say(client, "can't reach waypoint " + (index + 1) + ", skipping it");
			index = (index + 1) % points.size();
			walker.newGoal(false);
		}
	}

	private static Vec3 vec(double[] point) {
		return new Vec3(point[0], point[1], point[2]);
	}

	private LivingEntity findTarget(Minecraft client, LocalPlayer player, Config config) {
		String wanted = config.mob.trim().toLowerCase();
		if (wanted.isEmpty()) return null;
		double range = Math.max(config.chase ? config.chaseRange : 0, config.reach) + 1;
		double best = range * range;
		LivingEntity found = null;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (!Hunter.matches(entity, wanted, config)) continue;
			if (ignored.getOrDefault(entity.getId(), 0) > tick) continue;
			double d = entity.distanceToSqr(player);
			if (d < best) {
				best = d;
				found = (LivingEntity) entity;
			}
		}
		return found;
	}

	private void release(Minecraft client) {
		walker.release(client);
	}

	private static double flat(LocalPlayer player, double[] point) {
		return Math.hypot(point[0] - player.getX(), point[2] - player.getZ());
	}

	static void say(Minecraft client, String text) {
		if (client.player != null) client.player.sendSystemMessage(Component.literal("[AutoFarmer] " + text));
	}
}
