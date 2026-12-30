package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Draws the current route in the world: a number at each waypoint and arrows between them. */
class Markers {
	static void draw(Minecraft client) {
		Config config = AutoFarmer.config;
		if (!config.markers || client.level == null || client.player == null) return;
		List<double[]> points = config.points(Farmer.worldKey(client));
		int white = ARGB.color(255, 255, 255, 255);
		int yellow = ARGB.color(255, 255, 220, 0);
		int teal = ARGB.color(255, 40, 200, 170);

		for (int i = 0; i < points.size(); i++) {
			Vec3 here = vec(points.get(i));
			if (here.distanceTo(client.player.position()) > 128) continue;
			boolean next = AutoFarmer.farmer.running && AutoFarmer.farmer.next() % points.size() == i;
			Gizmos.billboardText(String.valueOf(i + 1), here.add(0, 1.5, 0),
					TextGizmo.Style.forColorAndCentered(next ? yellow : white));
			Gizmos.arrow(here.add(0, 1.2, 0), here, next ? yellow : teal);
			if (points.size() > 1) {
				Vec3 to = vec(points.get((i + 1) % points.size()));
				Gizmos.arrow(here.add(0, 0.2, 0), to.add(0, 0.2, 0), teal);
			}
		}
	}

	private static Vec3 vec(double[] p) {
		return new Vec3(p[0], p[1], p[2]);
	}
}
