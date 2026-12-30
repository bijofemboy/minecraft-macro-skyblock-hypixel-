package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/** A panel with a tab for each mode, and one for the settings they share. */
class FarmerScreen extends Screen {
	private static final int W = 320;
	private static final int H = 226;
	private static final int ROWS = 4;
	private static final String[] TABS = {"Home", "Hunt", "Waypoints", "Fishing", "Settings"};
	private static int tab;
	private static int page;
	private static boolean catchOptions;
	private static boolean waypointOptions;

	private int left;
	private int top;

	FarmerScreen() {
		super(Component.literal("AutoFarmer"));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractBackground(graphics, mouseX, mouseY, delta);
		int x = (width - W) / 2;
		int y = Math.max(2, (height - H) / 2);
		graphics.fill(x - 1, y - 1, x + W + 1, y + H + 1, 0xFF3FBF7F); // border
		graphics.fill(x, y, x + W, y + H, 0xF0101418);                 // panel
		graphics.fill(x, y, x + W, y + 20, 0xFF1D2A24);                // title bar
	}

	@Override
	protected void init() {
		left = (width - W) / 2 + 8;
		top = Math.max(2, (height - H) / 2);
		Minecraft client = Minecraft.getInstance();

		label("AutoFarmer", left, top + 6);
		String status = AutoFarmer.farmer.running ? "Waypoints running" : AutoFarmer.hunter.running ? "Hunting"
				: AutoFarmer.fisher.running ? "Fishing" : "Stopped";
		label(status, left + 304 - font.width(status), top + 6);
		for (int i = 0; i < TABS.length; i++) {
			int n = i;
			Button b = button(TABS[i], left + i * 61, top + 24, 60, () -> {
				tab = n;
				rebuildWidgets();
			});
			b.active = tab != i; // the open tab is greyed out
		}

		if (tab == 0) homeTab(client);
		else if (tab == 1) huntTab(client);
		else if (tab == 2) waypointTab(client);
		else if (tab == 3) fishingTab(client);
		else settingsTab();

		button("Done", left + 102, top + H - 24, 100, this::onClose);
	}

	private void homeTab(Minecraft client) {
		Config config = AutoFarmer.config;
		huntButton(client, 50, 150);
		label("Target: " + shorten(config.mob.isBlank() ? "none" : config.mob, 22), left + 160, top + 56);
		waypointButton(client, 78, 150);
		int points = client.level == null ? 0 : config.points(Farmer.worldKey(client)).size();
		label(points + (points == 1 ? " waypoint" : " waypoints") + ", route: " + shorten(config.route, 12),
				left + 160, top + 84);
		fishingButton(client, 106, 150);
		label("Catches: " + AutoFarmer.fisher.catches, left + 160, top + 112);
		button("Stop everything", left, top + 142, 304, () -> {
			AutoFarmer.stopAll(client);
			rebuildWidgets();
		});
		label("Only one mode runs at a time.", left, top + 170);
		label("Change the menu key in Options > Controls.", left, top + 184);
	}

	private void huntButton(Minecraft client, int y, int w) {
		startButton("hunting", AutoFarmer.hunter.running, y, w,
				() -> AutoFarmer.hunter.stop(client, "stopped"), () -> AutoFarmer.hunter.start(client));
	}

	private void waypointButton(Minecraft client, int y, int w) {
		startButton("waypoints", AutoFarmer.farmer.running, y, w,
				() -> AutoFarmer.farmer.stop(client, "stopped"), () -> AutoFarmer.farmer.start(client));
	}

	private void fishingButton(Minecraft client, int y, int w) {
		startButton("fishing", AutoFarmer.fisher.running, y, w,
				() -> AutoFarmer.fisher.stop(client, "stopped"), () -> AutoFarmer.fisher.start(client));
	}

	private void startButton(String mode, boolean running, int y, int w, Runnable stop, Runnable start) {
		button((running ? "STOP " : "START ") + mode, left, top + y, w, () -> {
			if (running) {
				stop.run();
				rebuildWidgets();
			} else {
				onClose();
				start.run();
			}
		});
	}

	private static String shorten(String text, int length) {
		return text.length() > length ? text.substring(0, length) + "..." : text;
	}

	private void settingsTab() {
		Config config = AutoFarmer.config;
		label("Combat", left, top + 49);
		number("Reach", config.reach, left, 59, 1, 3, v -> config.reach = v);
		number("Hit delay (s)", config.attackDelay, left + 154, 59, 0.1, 5, v -> config.attackDelay = v);
		label("Movement (jump boost: how many blocks high)", left, top + 84);
		toggle("Sprint", config.sprint, left, 94, v -> config.sprint = v);
		toggle("Jump over gaps", config.leaps, left + 154, 94, v -> config.leaps = v);
		toggle("Fall damage", config.fallDamage, left, 116, v -> config.fallDamage = v);
		button("Jump boost: " + (config.jumpBoost ? "ON" : "OFF"), left + 154, top + 116, 98, () -> {
			config.jumpBoost = !config.jumpBoost;
			rebuildWidgets();
		});
		wholeBox(config.jumpHeight, left + 256, 116, 48, 2, 10, v -> config.jumpHeight = v);
		label("Safety", left, top + 141);
		toggle("Stop at low health", config.healthStop, left, 151, v -> config.healthStop = v);
		number("Min health", config.minHealth, left + 154, 151, 1, 20, v -> config.minHealth = v);
		toggle("Human-like", config.humanLike, left, 177, v -> config.humanLike = v);
		toggle("Test log", config.testLog, left + 154, 177, v -> config.testLog = v);
	}

	private void huntTab(Minecraft client) {
		Config config = AutoFarmer.config;
		huntButton(client, 50, 304);
		label("Mob type or name", left, top + 80);
		EditBox mob = box(left + 110, top + 74, 194, config.mob);
		mob.setResponder(text -> config.mob = text.trim().toLowerCase());
		number("Search range", config.huntRange, left, 98, 4, 128, v -> config.huntRange = v);
		toggle("Player-type mobs", config.playerTargets, left + 154, 98, v -> config.playerTargets = v);
		label("Nearby (click to choose):", left, top + 128);
		button("Refresh", left + 204, top + 122, 100, this::rebuildWidgets);
		if (client.level == null || client.player == null) return;

		List<Entity> near = new ArrayList<>();
		for (Entity entity : client.level.entitiesForRendering()) {
			if (Farmer.canTarget(entity)
					&& entity.distanceToSqr(client.player) < config.huntRange * config.huntRange) near.add(entity);
		}
		near.sort(Comparator.comparingDouble(e -> e.distanceToSqr(client.player)));
		Map<String, Boolean> names = new LinkedHashMap<>(); // name -> is a player entity
		for (Entity entity : near) names.putIfAbsent(Hunter.huntName(entity), entity instanceof Player);

		int i = 0;
		for (Map.Entry<String, Boolean> entry : names.entrySet()) {
			if (i == 6) break; // two rows of three
			String name = entry.getKey();
			boolean isPlayer = entry.getValue();
			button(isPlayer ? name + " (player)" : name,
					left + (i % 3) * 102, top + 148 + (i / 3) * 22, 100, () -> {
						config.mob = name;
						if (isPlayer) config.playerTargets = true;
						rebuildWidgets();
					});
			i++;
		}
	}

	private void fishingTab(Minecraft client) {
		Config config = AutoFarmer.config;
		Fisher fisher = AutoFarmer.fisher;
		fishingButton(client, 50, 304);
		if (catchOptions) {
			catchOptions(config);
			return;
		}
		number("Recast after (s)", config.fishTimeout, left, 74, 3, 600, v -> config.fishTimeout = v);
		number("Cast delay (s)", config.castDelay, left + 154, 74, 0.2, 10, v -> config.castDelay = v);
		label("Catch text", left, top + 104);
		EditBox text = box(left + 90, top + 98, 214, config.catchText);
		text.setResponder(value -> config.catchText = value);
		label("Separate several texts with commas", left + 90, top + 121);
		boolean use = config.useWhen() != Config.When.OFF, down = config.downWhen() != Config.When.OFF;
		String after = !use && !down ? "nothing"
				: (use ? "slot " + config.useSlot + when(config.useWhen()) : "") + (use && down ? ", " : "")
				+ (down ? "look down + slot " + config.downSlot + when(config.downWhen()) : "");
		button("After a catch: " + after, left, top + 134, 304, () -> {
			catchOptions = true;
			rebuildWidgets();
		});
		label("Catches: " + fisher.catches + "   Mobs: " + fisher.mobs
				+ (fisher.lastMob.isEmpty() ? "" : " (" + shorten(fisher.lastMob, 14) + ")"), left, top + 166);
		button("Refresh", left + 204, top + 160, 100, this::rebuildWidgets);
		label("Last text seen: " + (fisher.lastText.isEmpty() ? "none yet" : shorten(fisher.lastText, 36)),
				left, top + 186);
	}

	private static String when(Config.When when) {
		return when == Config.When.MOB ? " (mob)" : "";
	}

	private void catchOptions(Config config) {
		button("Use slot: " + config.useWhen().text, left, top + 74, 150, () -> {
			config.useWhen = config.useWhen().next();
			rebuildWidgets();
		});
		whole("Slot (1-9)", config.useSlot, left + 154, 74, 1, 9, v -> config.useSlot = v);
		button("Look down: " + config.downWhen().text, left, top + 98, 150, () -> {
			config.downWhen = config.downWhen().next();
			rebuildWidgets();
		});
		whole("Slot (1-9)", config.downSlot, left + 154, 98, 1, 9, v -> config.downSlot = v);
		number("Look time (s)", config.lookTime, left, 122, 0.2, 10, v -> config.lookTime = v);
		whole("Every x catches", config.afterEvery, left + 154, 122, 1, 1000, v -> config.afterEvery = v);
		label("If both run, the top one goes first. Mobs skip \"every x\".", left, top + 149);
		button("Back", left, top + 166, 304, () -> {
			catchOptions = false;
			rebuildWidgets();
		});
	}

	private void whole(String name, int value, int x, int y, int min, int max, IntConsumer set) {
		label(name, x, top + y + 6);
		wholeBox(value, x + 90, y, 60, min, max, set);
	}

	private void wholeBox(int value, int x, int y, int w, int min, int max, IntConsumer set) {
		EditBox box = box(x, top + y, w, String.valueOf(value));
		box.setResponder(text -> {
			try {
				int parsed = Integer.parseInt(text.trim());
				if (parsed >= min && parsed <= max) set.accept(parsed);
			} catch (NumberFormatException e) {
				// half-typed number: keep the old value
			}
		});
	}

	private void waypointTab(Minecraft client) {
		waypointButton(client, 50, 200);
		button(waypointOptions ? "Back to route" : "Options...", left + 204, top + 50, 100, () -> {
			waypointOptions = !waypointOptions;
			rebuildWidgets();
		});
		if (waypointOptions) {
			waypointOptions();
			return;
		}
		if (client.level == null || client.player == null) return;
		List<double[]> points = AutoFarmer.config.points(Farmer.worldKey(client));
		int pages = Math.max(1, (points.size() + ROWS - 1) / ROWS);
		page = Math.max(0, Math.min(page, pages - 1));

		button("Add here", left, top + 74, 100, () -> {
			points.add(new double[] {client.player.getX(), client.player.getY(), client.player.getZ()});
			page = (points.size() - 1) / ROWS;
			rebuildWidgets();
		});
		button("Routes, copy...", left + 102, top + 74, 100, () -> client.gui.setScreen(new RouteScreen(this)));
		button("Clear all", left + 204, top + 74, 100, () -> {
			points.clear();
			rebuildWidgets();
		});

		for (int i = page * ROWS; i < Math.min(points.size(), (page + 1) * ROWS); i++) {
			int n = i;
			int y = top + 98 + (i % ROWS) * 22;
			double[] p = points.get(i);
			label((i + 1) + ":  " + (int) Math.floor(p[0]) + " " + (int) Math.floor(p[1]) + " "
					+ (int) Math.floor(p[2]), left, y + 6);
			button("Up", left + 160, y, 34, () -> move(points, n, n - 1));
			button("Down", left + 196, y, 40, () -> move(points, n, n + 1));
			button("Delete", left + 238, y, 66, () -> {
				points.remove(n);
				rebuildWidgets();
			});
		}

		button("<", left, top + H - 24, 24, () -> {
			page--;
			rebuildWidgets();
		});
		label((page + 1) + " / " + pages, left + 30, top + H - 18);
		button(">", left + 280, top + H - 24, 24, () -> {
			page++;
			rebuildWidgets();
		});
	}

	private void waypointOptions() {
		Config config = AutoFarmer.config;
		toggle("Follow waypoints", config.patrol, left, 78, v -> config.patrol = v);
		toggle("Show waypoints", config.showWaypoints, left + 154, 78, v -> {
			config.showWaypoints = v;
			config.markers = v;
		});
		toggle("Attack on the way", config.attack, left, 102, v -> config.attack = v);
		toggle("Chase mobs", config.chase, left + 154, 102, v -> config.chase = v);
		number("Chase range", config.chaseRange, left, 126, 0, 32, v -> config.chaseRange = v);
		label("Attacks: " + shorten(config.mob.isBlank() ? "nothing" : config.mob, 40), left, top + 158);
		label("Choose the mob in the Hunt tab.", left, top + 172);
	}

	private void move(List<double[]> points, int from, int to) {
		if (to < 0 || to >= points.size()) return;
		Collections.swap(points, from, to);
		page = to / ROWS;
		rebuildWidgets();
	}

	private void label(String text, int x, int y) {
		addRenderableWidget(new StringWidget(x, y, font.width(text), 9, Component.literal(text), font));
	}

	private Button button(String text, int x, int y, int w, Runnable action) {
		return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run())
				.bounds(x, y, w, 20).build());
	}

	private void toggle(String name, boolean value, int x, int y, Consumer<Boolean> set) {
		button(name + ": " + (value ? "ON" : "OFF"), x, top + y, 150, () -> {
			set.accept(!value);
			rebuildWidgets();
		});
	}

	private EditBox box(int x, int y, int w, String value) {
		EditBox box = new EditBox(font, x, y, w, 20, Component.literal("value"));
		box.setMaxLength(64);
		box.setValue(value);
		return addRenderableWidget(box);
	}

	private void number(String name, double value, int x, int y, double min, double max, DoubleConsumer set) {
		label(name, x, top + y + 6);
		EditBox box = box(x + 90, top + y, 60, String.valueOf(value));
		box.setResponder(text -> {
			try {
				double parsed = Double.parseDouble(text);
				if (parsed >= min && parsed <= max) set.accept(parsed);
			} catch (NumberFormatException e) {
				// half-typed number: keep the old value
			}
		});
	}

	@Override
	public void removed() {
		AutoFarmer.config.save();
	}
}
