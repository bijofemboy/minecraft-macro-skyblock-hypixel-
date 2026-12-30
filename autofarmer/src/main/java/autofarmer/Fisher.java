package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/** Fishing mode: casts, waits for the catch text, reels in, uses other hotbar slots if asked to, and casts again. */
class Fisher {
	private enum Stage { FISHING, WATCH, SELECT, LOOK_DOWN, USE, LOOK_UP, BACK_TO_ROD, DONE }

	private static final int WATCH_FOR = 30; // ticks to wait for a mob to appear after reeling in
	private static final int GAP = 6; // ticks between switching slot and clicking
	private static final int SETTLE = 10; // text left over from the last catch is ignored this long

	boolean running;
	int catches;
	int mobs;
	String lastMob = "";
	String lastText = "";

	private final Random random = new Random();
	private int tick;
	private int castAt; // when to cast next, or -1 while the line is out
	private int reelAt; // when to reel in, or -1
	private int lineSince;
	private int goneSince;
	private boolean hookSeen;

	// what happens after a catch
	private Stage stage = Stage.FISHING;
	private int nextAt;
	private boolean lookingDown; // the first action just uses a slot, the second one looks down for it
	private boolean mobCaught;
	private int watchUntil;
	private Vec3 hookAt;
	private final Set<Integer> seenBefore = new HashSet<>();
	private int rodSlot;
	private float startPitch;
	private float fromPitch;
	private int lookTicks;

	void start(Minecraft client) {
		if (!Farmer.allowed(client)) return;
		if (!holdsRod(client.player)) {
			Farmer.say(client, "hold a fishing rod first");
			return;
		}
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.hunter.stop(client, "hunt mode stopped");
		ScreenText.clear();
		catches = 0;
		mobs = 0;
		lastMob = "";
		lastText = "";
		stage = Stage.FISHING;
		running = true;
		if (client.player.fishing != null) lineOut(); // already cast by hand
		else {
			castAt = tick + 10;
			reelAt = -1;
		}
		Farmer.say(client, "fishing started");
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		running = false;
		Farmer.say(client, reason);
	}

	void tick(Minecraft client) {
		tick++;
		if (!running) return;
		LocalPlayer player = client.player;
		Config config = AutoFarmer.config;
		if (player == null || client.level == null) {
			running = false;
			return;
		}
		if (!player.isAlive() || (config.healthStop && player.getHealth() < config.minHealth)) {
			stop(client, "stopped: health too low");
			return;
		}
		if (stage == Stage.FISHING && !holdsRod(player)) {
			stop(client, "stopped: no fishing rod in hand");
			return;
		}

		boolean caught = false;
		for (String text = ScreenText.next(); text != null; text = ScreenText.next()) caught |= isCatch(text);
		if (castAt < 0 && reelAt < 0 && tick - lineSince > SETTLE && (caught || hologram(client, player))) {
			catches++;
			reelAt = tick + (config.humanLike ? 4 + random.nextInt(6) : 2);
		}
		if (client.gui.screen() != null) return; // a menu or chat is open: no clicking

		if (stage != Stage.FISHING) {
			if (tick >= nextAt) afterCatch(client, player, config);
			return;
		}
		if (castAt >= 0) {
			if (tick < castAt) return;
			use(client);
			TestLog.event(player.fishing != null ? "reel" : "cast", "");
			if (player.fishing != null) castAt = tick + pause(config); // that click reeled in, so cast after it
			else lineOut();
			return;
		}
		if (reelAt >= 0) {
			if (tick < reelAt) return;
			rememberMobs(client, player);
			use(client);
			TestLog.event("reel", lastText);
			castAt = tick + pause(config);
			reelAt = -1;
			if (config.useWhen() != Config.When.OFF || config.downWhen() != Config.When.OFF) {
				rodSlot = player.getInventory().getSelectedSlot();
				startPitch = player.getXRot();
				mobCaught = false;
				boolean forMob = config.useWhen() == Config.When.MOB || config.downWhen() == Config.When.MOB;
				watchUntil = tick + (forMob ? Math.max(WATCH_FOR, pause(config)) : pause(config));
				go(Stage.WATCH, 1); // gives the catch time to arrive, too
			}
			return;
		}

		if (player.fishing != null) {
			hookSeen = true;
			goneSince = tick;
		} else if (hookSeen && tick - goneSince > 20) { // the line broke or was reeled in by hand
			castAt = tick + pause(config);
			return;
		}
		if (tick - lineSince > config.fishTimeout * 20) castAt = tick; // nothing bit: reel in and cast again
	}

	private void go(Stage next, int ticks) {
		stage = next;
		nextAt = tick + ticks;
	}

	/** One step of: switch slot, look down if asked to, right click, look back up, back to the rod. */
	private void afterCatch(Minecraft client, LocalPlayer player, Config config) {
		int slot = (lookingDown ? config.downSlot : config.useSlot) - 1;
		switch (stage) {
			case WATCH -> {
				if (!mobCaught) mobCaught = mobAppeared(client, player);
				if (!mobCaught && tick < watchUntil) return;
				if (runs(config.useWhen(), config)) {
					lookingDown = false;
					go(Stage.SELECT, GAP);
				} else if (runs(config.downWhen(), config)) {
					lookingDown = true;
					go(Stage.SELECT, GAP);
				} else {
					stage = Stage.FISHING;
					castAt = Math.max(castAt, tick);
				}
			}
			case SELECT -> {
				if (slot == rodSlot) {
					stop(client, "stopped: slot " + (slot + 1) + " is the one your rod is in");
					return;
				}
				select(client, slot);
				startLook(player);
				go(lookingDown ? Stage.LOOK_DOWN : Stage.USE, GAP);
			}
			case LOOK_DOWN -> {
				if (look(player, 90, config)) go(Stage.USE, GAP);
			}
			case USE -> {
				if (player.getInventory().getSelectedSlot() != slot) {
					stop(client, "stopped: could not switch to slot " + (slot + 1));
					return;
				}
				use(client);
				TestLog.event("use", "slot " + (slot + 1));
				startLook(player);
				if (!lookingDown && runs(config.downWhen(), config)) {
					lookingDown = true;
					go(Stage.SELECT, GAP);
				} else {
					go(lookingDown ? Stage.LOOK_UP : Stage.BACK_TO_ROD, GAP);
				}
			}
			case LOOK_UP -> {
				if (look(player, startPitch, config)) go(Stage.BACK_TO_ROD, GAP);
			}
			case BACK_TO_ROD -> {
				select(client, rodSlot);
				go(Stage.DONE, GAP);
			}
			default -> {
				castAt = tick + pause(config);
				stage = Stage.FISHING;
			}
		}
	}

	private boolean runs(Config.When when, Config config) {
		return when == Config.When.MOB ? mobCaught
				: when == Config.When.CATCH && catches % config.afterEvery == 0;
	}

	/** Notes which mobs are already around, just before reeling in. */
	private void rememberMobs(Minecraft client, LocalPlayer player) {
		hookAt = player.fishing != null ? player.fishing.position() : player.position();
		seenBefore.clear();
		for (Entity entity : client.level.entitiesForRendering()) seenBefore.add(entity.getId());
	}

	/** True if a mob that wasn't there before has appeared near the hook or the player. */
	private boolean mobAppeared(Minecraft client, LocalPlayer player) {
		for (Entity entity : client.level.entitiesForRendering()) {
			if (seenBefore.contains(entity.getId()) || !Farmer.canTarget(entity)) continue;
			// real players join or walk up; players without an account-type id are server mobs
			if (entity instanceof Player && entity.getUUID().version() != 2) continue;
			if (entity.position().distanceTo(hookAt) > 6 && entity.distanceToSqr(player) > 5 * 5) continue;
			mobs++;
			lastMob = Hunter.huntName(entity);
			TestLog.event("mob", lastMob);
			return true;
		}
		return false;
	}

	private void startLook(LocalPlayer player) {
		fromPitch = player.getXRot();
		lookTicks = 0;
	}

	/** Moves the view up or down evenly over the set time. Returns true once it is there. */
	private boolean look(LocalPlayer player, float pitch, Config config) {
		double part = Math.min(1, ++lookTicks / Math.max(1, config.lookTime * 20));
		double eased = part * part * (3 - 2 * part); // starts and ends gently
		player.setXRot((float) (fromPitch + (pitch - fromPitch) * eased));
		return part >= 1;
	}

	/** The same as pressing the number key of that hotbar slot. */
	private static void select(Minecraft client, int slot) {
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyHotbarSlots[slot]));
	}

	private void lineOut() {
		castAt = -1;
		reelAt = -1;
		lineSince = tick;
		goneSince = tick;
		hookSeen = false;
	}

	private int pause(Config config) {
		double ticks = config.castDelay * 20;
		if (config.humanLike) ticks *= 1 + random.nextDouble() * 0.5;
		return Math.max(4, (int) Math.round(ticks));
	}

	/** The same as clicking the right mouse button once. */
	private static void use(Minecraft client) {
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyUse));
	}

	private static boolean holdsRod(LocalPlayer player) {
		return isRod(player.getMainHandItem()) || isRod(player.getOffhandItem());
	}

	private static boolean isRod(ItemStack stack) {
		return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals("minecraft:fishing_rod");
	}

	private boolean isCatch(String text) {
		if (text.isEmpty()) return false;
		lastText = text;
		for (String trigger : AutoFarmer.config.catchText.split(",")) {
			String wanted = ScreenText.plain(trigger);
			if (!wanted.isEmpty() && text.contains(wanted)) return true;
		}
		return false;
	}

	/** Looks for floating text next to your own hook, or right above you. */
	private boolean hologram(Minecraft client, LocalPlayer player) {
		for (Entity entity : client.level.entitiesForRendering()) {
			if (entity == player) continue;
			boolean near = entity.distanceToSqr(player) < 3 * 3
					|| (player.fishing != null && entity.distanceToSqr(player.fishing) < 4 * 4);
			if (!near) continue;
			// covers both name tags and text displays
			List<SynchedEntityData.DataValue<?>> values = entity.getEntityData().getNonDefaultValues();
			if (values == null) continue;
			for (SynchedEntityData.DataValue<?> data : values) {
				Object value = data.value();
				if (value instanceof Optional<?> optional) value = optional.orElse(null);
				if (value instanceof Component text && isCatch(ScreenText.plain(text.getString()))) return true;
			}
		}
		return false;
	}
}
