package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Draws a numbered box on each waypoint, the route between them, and a line to the next one. */
class WaypointRenderer {
	private static final int RED = 0xFFFF3040;
	private static final int RED_FILL = 0x50FF3040;
	private static final int ROUTE = 0x90FFFFFF;

	static void draw() {
		Minecraft client = Minecraft.getInstance();
		if (!AutoFarmer.config.showWaypoints || client.player == null || client.level == null) return;
		List<double[]> points = AutoFarmer.config.points(Farmer.worldKey(client));
		if (points.isEmpty()) return;

		int next = AutoFarmer.farmer.nextPoint(client, points);
		float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);

		for (int i = 0; i < points.size(); i++) {
			double[] p = points.get(i);
			Vec3 pos = new Vec3(p[0], p[1], p[2]);
			Gizmos.cuboid(new AABB(p[0] - 0.3, p[1], p[2] - 0.3, p[0] + 0.3, p[1] + 0.6, p[2] + 0.3),
					GizmoStyle.strokeAndFill(RED, 2.0f, RED_FILL)).setAlwaysOnTop();
			int metres = (int) Math.round(pos.distanceTo(client.player.position()));
			Gizmos.billboardText("#" + (i + 1) + "  " + metres + "m", pos.add(0, 1.1, 0),
					TextGizmo.Style.whiteAndCentered()).setAlwaysOnTop();
			if (points.size() > 1) {
				double[] q = points.get((i + 1) % points.size());
				Gizmos.line(pos.add(0, 0.3, 0), new Vec3(q[0], q[1] + 0.3, q[2]), ROUTE, 1.5f).setAlwaysOnTop();
			}
		}

		// from just in front of the crosshair to the waypoint you are heading for
		double[] p = points.get(next);
		Vec3 start = client.player.getEyePosition(partial).add(client.player.getViewVector(partial));
		Gizmos.line(start, new Vec3(p[0], p[1] + 0.3, p[2]), RED, 2.5f).setAlwaysOnTop();
	}
}
