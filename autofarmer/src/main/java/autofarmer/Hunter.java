package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/** Hunt mode: finds the nearest chosen mob, works out a route to it, walks there and kills it. */
class Hunter {
	private final Walker walker = new Walker();
	boolean running;

	private final Random random = new Random();
	private final Map<Integer, Integer> ignored = new HashMap<>();
	private final Map<Integer, Vec3> ignoredAt = new HashMap<>();
	private int tick;
	private LivingEntity target;
	private boolean waiting;
	private int pauseUntil;
	private Vec3 noBetterSpot; // where the mob was when a spot above or below it was the best one
	private final Map<Integer, Integer> failures = new HashMap<>();

	// aim and hits
	private double aimSide;
	private double aimUp;
	private int nextHit;
	private int aimSince;
	private int aimTry;

	void start(Minecraft client) {
		if (!Farmer.allowed(client)) return;
		if (AutoFarmer.config.mob.isBlank()) {
			Farmer.say(client, "choose a mob first");
			return;
		}
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		ignored.clear();
		ignoredAt.clear();
		failures.clear();
		target = null;
		waiting = false;
		pauseUntil = 0;
		walker.reset();
		running = true;
		Farmer.say(client, "hunting the nearest " + AutoFarmer.config.mob);
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		running = false;
		release(client);
		Farmer.say(client, reason);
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
		if (!player.isAlive() || (config.healthStop && player.getHealth() < config.minHealth)) {
			stop(client, "stopped: health too low");
			return;
		}
		if (client.gui.screen() != null) { // a menu or chat is open
			release(client);
			walker.newGoal(false);
			return;
		}

		LivingEntity found = findTarget(client, player, config);
		if (found != target) {
			boolean killed = target != null && !target.isAlive();
			target = found;
			noBetterSpot = null;
			walker.newGoal(true);
			aimTry = 0;
			aimSince = tick;
			newAim();
			if (config.humanLike) {
				walker.turnSkill = 0.75 + random.nextDouble() * 0.4;
				pauseUntil = Math.max(pauseUntil, tick + (killed ? 5 + random.nextInt(14) : 2 + random.nextInt(5)));
				nextHit = Math.max(nextHit, pauseUntil + 2 + random.nextInt(5));
			}
		}
		walker.smooth = config.humanLike;
		if (target == null) {
			release(client);
			if (!waiting) Farmer.say(client, "no reachable " + config.mob + " in range, waiting");
			waiting = true;
			return;
		}
		if (tick < pauseUntil) {
			release(client);
			return;
		}

		double reach = Math.max(2.2, config.reach);
		double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
		// from a ledge above or below the mob, first go to its level, unless there is no way there
		boolean steep = PathFinder.steep(player.getX(), player.getY(), player.getZ(), Walker.goal(target, reach));
		if (noBetterSpot != null && noBetterSpot.distanceTo(target.position()) > 1.5) noBetterSpot = null;
		if (distance <= reach && player.hasLineOfSight(target) && (!steep || noBetterSpot != null)) {
			fight(client, player, config, distance, reach);
		}
		else travel(client, player, config);
	}

	// ---- choosing a mob ----

	/** The name shown in the Hunt tab. Levels and health ("[Lv5] Ghoul 20/20") are left out, as they change. */
	static String huntName(Entity entity) {
		if (!(entity instanceof Player) && entity.hasCustomName()) return clean(entity.getPlainTextName());
		return Farmer.targetName(entity);
	}

	private static String clean(String name) {
		String text = name.toLowerCase()
				.replaceAll("\\S*\\d\\S*", " ")
				.replaceAll("[^\\p{L}'_: -]", " ")
				.replaceAll("\\s+", " ").trim();
		return text.isEmpty() ? name.toLowerCase().trim() : text;
	}

	static boolean matches(Entity entity, String wanted, Config config) {
		if (!Farmer.canTarget(entity)) return false;
		if (entity instanceof Player) {
			return config.playerTargets && entity.getPlainTextName().toLowerCase().contains(wanted);
		}
		String id = Farmer.entityId(entity);
		if (id.equals(wanted) || id.endsWith(":" + wanted)) return true;
		return entity.hasCustomName() && clean(entity.getPlainTextName()).contains(clean(wanted));
	}

	/** The nearest match. Keeps the current mob unless another one is clearly closer. */
	private LivingEntity findTarget(Minecraft client, LocalPlayer player, Config config) {
		String wanted = config.mob.trim().toLowerCase();
		if (wanted.isEmpty()) return null;
		double best = config.huntRange;
		double current = Double.MAX_VALUE;
		LivingEntity found = null;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (!matches(entity, wanted, config)) continue;
			double distance = Math.sqrt(entity.distanceToSqr(player));
			if (ignored.getOrDefault(entity.getId(), 0) > tick) {
				// unless it has walked right up to the player since
				Vec3 then = ignoredAt.get(entity.getId());
				if (distance > 3.5 || then == null || then.distanceTo(entity.position()) < 1) continue;
				ignored.remove(entity.getId());
			}
			if (entity == target && distance <= config.huntRange) current = distance;
			if (distance <= best) {
				best = distance;
				found = (LivingEntity) entity;
			}
		}
		return current < Double.MAX_VALUE && best > current * 0.6 ? target : found;
	}

	/** Can't get there: try again in 2 seconds, then every 5 if it keeps failing. */
	private void giveUp(Minecraft client) {
		ignoreTarget(client, failures.merge(target.getId(), 1, Integer::sum) > 2 ? 100 : 40);
	}

	private void ignoreTarget(Minecraft client, int ticks) {
		ignored.put(target.getId(), tick + ticks);
		ignoredAt.put(target.getId(), target.position());
		pauseUntil = tick + 8; // spreads out the route searches when many mobs are out of reach
		walker.newGoal(false);
		release(client);
	}

	// ---- fighting ----

	private void fight(Minecraft client, LocalPlayer player, Config config, double distance, double reach) {
		waiting = false;
		failures.remove(target.getId());
		walker.resetStuck();
		if (config.humanLike && random.nextInt(25) == 0) newAim();
		lookAtTarget(player, config);

		double dx = target.getX() - player.getX(), dz = target.getZ() - player.getZ();
		if (distance > reach - 0.5 || (aimTry > 0 && distance > 1.4)) {
			// follow it if it backs off, or if something like tall grass is in the way
			walker.move(client, player, dx, dz, false);
			client.options.keyJump.setDown(player.isInWater() || (aimTry > 0 && player.horizontalCollision));
		} else {
			release(client);
			client.options.keyJump.setDown(player.isInWater());
		}

		if (onTarget(client, config)) {
			aimSince = tick;
			if (tick < nextHit) return;
			// the same as clicking the left mouse button once
			KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyAttack));
			double delay = config.attackDelay * 20;
			if (config.humanLike) delay *= 1 + Math.min(0.6, Math.abs(random.nextGaussian()) * 0.18);
			nextHit = tick + (int) Math.ceil(delay);
			TestLog.event("hit", huntName(target));
		} else if (tick - aimSince > 12) {
			aimSince = tick;
			if (++aimTry >= 8) ignoreTarget(client, 200);
		}
	}

	private boolean onTarget(Minecraft client, Config config) {
		return client.hitResult instanceof EntityHitResult hit
				&& matches(hit.getEntity(), config.mob.trim().toLowerCase(), config);
	}

	private void lookAtTarget(LocalPlayer player, Config config) {
		walker.lookAt(player, target, aimTry, config.humanLike ? aimSide : 0, config.humanLike ? aimUp : 0);
	}

	private void newAim() {
		aimSide = (random.nextDouble() - 0.5) * 0.4;
		aimUp = (random.nextDouble() - 0.5) * 0.16;
	}

	private void travel(Minecraft client, LocalPlayer player, Config config) {
		aimSince = tick;
		boolean near = target.distanceToSqr(player) < 6 * 6
				&& Math.abs(target.getY() - player.getY()) < 1.3 && player.hasLineOfSight(target);
		Walker.Result result = walker.go(client, player, Walker.goal(target, config.reach), target.position(),
				near ? () -> lookAtTarget(player, config) : null, null);
		if (result == Walker.Result.FAILED) giveUp(client);
		else if (result == Walker.Result.ARRIVED) noBetterSpot = target.position();
	}

	private void release(Minecraft client) {
		walker.release(client);
	}
}
