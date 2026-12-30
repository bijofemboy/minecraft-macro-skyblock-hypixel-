package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Edit single waypoints, switch routes, and copy or paste a route as text. */
class RouteScreen extends Screen {
	private static final int ROWS = 6;
	private final Screen parent;
	private int page;
	private String message = "";

	RouteScreen(Screen parent) {
		super(Component.literal("Edit route"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		Minecraft client = Minecraft.getInstance();
		if (client.level == null || client.player == null) return;
		Config config = AutoFarmer.config;
		String world = Farmer.worldKey(client);
		List<double[]> points = config.points(world);
		int left = width / 2 - 155;

		EditBox name = new EditBox(font, left, 8, 130, 20, Component.literal("Route name"));
		name.setMaxLength(32);
		name.setValue(config.route);
		addRenderableWidget(name);
		button("Load / new", left + 135, 8, 85, () -> load(name.getValue()));
		button("Next route", left + 225, 8, 85, () -> {
			List<String> routes = config.routes(world);
			load(routes.get((routes.indexOf(config.route) + 1) % routes.size()));
		});

		int pages = Math.max(1, (points.size() + ROWS - 1) / ROWS);
		page = Math.max(0, Math.min(page, pages - 1));
		for (int row = 0; row < ROWS && page * ROWS + row < points.size(); row++) {
			int i = page * ROWS + row;
			int y = 34 + row * 22;
			double[] p = points.get(i);
			label(String.format("%d: %.0f %.0f %.0f", i + 1, p[0], p[1], p[2]), left, y + 6);
			button("Up", left + 110, y, 28, () -> {
				if (i > 0) Collections.swap(points, i, i - 1);
				rebuildWidgets();
			});
			button("Dn", left + 140, y, 28, () -> {
				if (i < points.size() - 1) Collections.swap(points, i, i + 1);
				rebuildWidgets();
			});
			button("Move", left + 170, y, 38, () -> {
				points.set(i, myPosition());
				rebuildWidgets();
			});
			button("+After", left + 210, y, 42, () -> {
				points.add(i + 1, myPosition());
				rebuildWidgets();
			});
			button("Del", left + 254, y, 28, () -> {
				points.remove(i);
				rebuildWidgets();
			});
			button("Go", left + 284, y, 26, () -> {
				AutoFarmer.farmer.goTo(i);
				message = "Next waypoint: " + (i + 1);
				rebuildWidgets();
			});
		}

		button("< Page", left, 170, 70, () -> {
			page--;
			rebuildWidgets();
		});
		label("Page " + (page + 1) + " of " + pages, left + 120, 176);
		button("Page >", left + 240, 170, 70, () -> {
			page++;
			rebuildWidgets();
		});

		button("Add here", left, 194, 100, () -> {
			points.add(myPosition());
			page = (points.size() - 1) / ROWS;
			rebuildWidgets();
		});
		button("Copy route", left + 105, 194, 100, () -> {
			StringBuilder text = new StringBuilder();
			for (double[] p : points) text.append(p[0]).append(' ').append(p[1]).append(' ').append(p[2]).append(';');
			client.keyboardHandler.setClipboard(text.toString());
			message = "Copied " + points.size() + " waypoints";
			rebuildWidgets();
		});
		button("Paste route", left + 210, 194, 100, () -> paste(client, points));

		label(message, left, 224);
		button("Back", left + 210, 218, 100, this::onClose);
	}

	/** Replaces the route with "x y z" entries separated by semicolons or new lines. */
	private void paste(Minecraft client, List<double[]> points) {
		List<double[]> read = new ArrayList<>();
		try {
			for (String entry : client.keyboardHandler.getClipboard().split("[;\\n]")) {
				if (entry.isBlank()) continue;
				String[] n = entry.trim().split("[ ,]+");
				if (n.length != 3) throw new NumberFormatException();
				read.add(new double[] {Double.parseDouble(n[0]), Double.parseDouble(n[1]), Double.parseDouble(n[2])});
			}
		} catch (NumberFormatException e) {
			read.clear();
		}
		if (read.isEmpty()) {
			message = "Clipboard has no route in it";
		} else {
			points.clear();
			points.addAll(read);
			message = "Pasted " + read.size() + " waypoints";
		}
		rebuildWidgets();
	}

	private void load(String route) {
		String clean = route.trim().replace("#", "");
		AutoFarmer.config.route = clean.isEmpty() ? "default" : clean;
		AutoFarmer.farmer.goTo(0);
		page = 0;
		message = "Route: " + AutoFarmer.config.route;
		rebuildWidgets();
	}

	private double[] myPosition() {
		Minecraft client = Minecraft.getInstance();
		return new double[] {client.player.getX(), client.player.getY(), client.player.getZ()};
	}

	private void label(String text, int x, int y) {
		addRenderableWidget(new StringWidget(x, y, font.width(text), 9, Component.literal(text), font));
	}

	private void button(String text, int x, int y, int w, Runnable action) {
		addRenderableWidget(Button.builder(Component.literal(text), b -> action.run())
				.bounds(x, y, w, 20).build());
	}

	@Override
	public void onClose() {
		Minecraft.getInstance().gui.setScreen(parent);
	}

	@Override
	public void removed() {
		AutoFarmer.config.save();
	}
}
