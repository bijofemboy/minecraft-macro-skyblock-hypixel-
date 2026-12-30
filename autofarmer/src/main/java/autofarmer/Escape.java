package autofarmer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Finds a way out when the player is caught on something. It plays through combinations of keys against
 * the real block shapes, the way the game would move the player, and keeps the ones that get closest to
 * the next step of the route. Contains no Minecraft code, so it can be tested on its own.
 */
class Escape {
	/** The solid boxes in one block, each as min x, y, z and max x, y, z in world coordinates. */
	interface Shapes {
		List<double[]> boxes(int x, int y, int z);
	}

	/** False if standing there would do harm. */
	interface Safe {
		boolean at(double x, double y, double z);
	}

	/** Keys to hold for TICKS ticks. eighth: direction in steps of 45 degrees from the view. */
	record Move(int eighth, boolean jump) {}

	private record State(double x, double y, double z, double vx, double vy, double vz, boolean ground,
			double score, List<Move> moves) {}

	static final int TICKS = 6;
	private static final int DEPTH = 4;
	private static final int KEEP = 14;
	private static final double HALF = 0.3;
	private static final double HEIGHT = 1.8;
	private static final double STEP = 0.6;

	private final Shapes shapes;
	private final Safe safe;
	private double jumpSpeed;

	Escape(Shapes shapes, Safe safe) {
		this.shapes = shapes;
		this.safe = safe;
	}

	/** The moves that lead closest to the goal, or an empty list if none gets noticeably closer. */
	List<Move> find(double x, double y, double z, double vx, double vy, double vz, boolean ground,
			double jumpSpeed, float yaw, double goalX, double goalY, double goalZ) {
		this.jumpSpeed = jumpSpeed;
		State start = new State(x, y, z, vx, vy, vz, ground, score(x, y, z, goalX, goalY, goalZ), List.of());
		State best = start;
		List<State> front = List.of(start);
		for (int depth = 0; depth < DEPTH; depth++) {
			List<State> next = new ArrayList<>();
			for (State state : front) {
				for (int eighth = -3; eighth <= 4; eighth++) {
					for (int jump = 0; jump < 2; jump++) {
						State after = play(state, new Move(eighth, jump == 1), yaw, goalX, goalY, goalZ);
						if (after != null) next.add(after);
					}
				}
			}
			next.sort(Comparator.comparingDouble(State::score));
			front = spread(next);
			for (State state : front) {
				if (state.score < best.score - 0.05) best = state;
			}
			if (best.score < 0.35) break;
		}
		return best.score < start.score - 0.25 ? best.moves : List.of();
	}

	/** Keeps the best ones that ended up in different places, so it doesn't look at one dead end only. */
	private static List<State> spread(List<State> states) {
		List<State> kept = new ArrayList<>();
		for (State state : states) {
			boolean same = false;
			for (State other : kept) {
				same |= Math.abs(state.x - other.x) + Math.abs(state.y - other.y) + Math.abs(state.z - other.z) < 0.2;
			}
			if (!same) kept.add(state);
			if (kept.size() == KEEP) break;
		}
		return kept;
	}

	private static double score(double x, double y, double z, double goalX, double goalY, double goalZ) {
		return Math.hypot(goalX - x, goalZ - z) + Math.abs(goalY - y) * 0.8;
	}

	private State play(State s, Move move, float yaw, double goalX, double goalY, double goalZ) {
		double x = s.x, y = s.y, z = s.z, vx = s.vx, vy = s.vy, vz = s.vz;
		boolean ground = s.ground;
		double angle = Math.toRadians(yaw + move.eighth * 45);
		double dirX = -Math.sin(angle), dirZ = Math.cos(angle);
		for (int i = 0; i < TICKS; i++) {
			if (move.jump && ground) vy = jumpSpeed;
			double push = (ground ? 0.1 : 0.02) * 0.98;
			vx += dirX * push;
			vz += dirZ * push;
			boolean wasGround = ground;
			List<double[]> near = near(x, y, z, vx, vy, vz);

			double dy = clip(near, x, y, z, vy, 1);
			ground = vy < 0 && dy != vy;
			y += dy;
			if (dy != vy) vy = 0;
			boolean xFirst = Math.abs(vx) >= Math.abs(vz);
			double dx = 0, dz = 0;
			if (xFirst) dx = clip(near, x, y, z, vx, 0);
			dz = clip(near, x + dx, y, z, vz, 2);
			if (!xFirst) dx = clip(near, x, y, z + dz, vx, 0);
			if ((dx != vx || dz != vz) && (wasGround || ground)) { // walk up a low step
				double up = clip(near, x, y, z, STEP, 1);
				double ux = 0, uz = 0;
				if (xFirst) ux = clip(near, x, y + up, z, vx, 0);
				uz = clip(near, x + ux, y + up, z, vz, 2);
				if (!xFirst) ux = clip(near, x, y + up, z + uz, vx, 0);
				if (ux * ux + uz * uz > dx * dx + dz * dz + 1e-9) {
					dx = ux;
					dz = uz;
					y += up + clip(near, x + ux, y + up, z + uz, -up, 1);
					ground = true;
				}
			}
			x += dx;
			z += dz;
			if (dx != vx) vx = 0;
			if (dz != vz) vz = 0;
			double friction = wasGround ? 0.546 : 0.91;
			vx *= friction;
			vz *= friction;
			vy = (vy - 0.08) * 0.98;
		}
		if (!safe.at(x, y, z)) return null;
		List<Move> moves = new ArrayList<>(s.moves);
		moves.add(move);
		return new State(x, y, z, vx, vy, vz, ground, score(x, y, z, goalX, goalY, goalZ), moves);
	}

	private List<double[]> near(double x, double y, double z, double vx, double vy, double vz) {
		List<double[]> found = new ArrayList<>();
		for (int bx = floor(x - HALF - Math.abs(vx)); bx <= floor(x + HALF + Math.abs(vx)); bx++) {
			for (int bz = floor(z - HALF - Math.abs(vz)); bz <= floor(z + HALF + Math.abs(vz)); bz++) {
				// one lower, because fences are taller than their block
				for (int by = floor(y - Math.abs(vy)) - 1; by <= floor(y + HEIGHT + STEP + Math.abs(vy)); by++) {
					found.addAll(shapes.boxes(bx, by, bz));
				}
			}
		}
		return found;
	}

	/** How far the player can really move along one axis (0 = x, 1 = y, 2 = z). */
	private static double clip(List<double[]> boxes, double x, double y, double z, double move, int axis) {
		if (move == 0) return 0;
		double[] min = {x - HALF, y, z - HALF};
		double[] max = {x + HALF, y + HEIGHT, z + HALF};
		int a = (axis + 1) % 3, b = (axis + 2) % 3;
		for (double[] box : boxes) {
			if (box[a + 3] <= min[a] + 1e-7 || box[a] >= max[a] - 1e-7) continue;
			if (box[b + 3] <= min[b] + 1e-7 || box[b] >= max[b] - 1e-7) continue;
			if (move > 0 && box[axis] >= max[axis] - 1e-7) move = Math.min(move, Math.max(0, box[axis] - max[axis]));
			if (move < 0 && box[axis + 3] <= min[axis] + 1e-7) move = Math.max(move, Math.min(0, box[axis + 3] - min[axis]));
		}
		return move;
	}

	private static int floor(double v) {
		return (int) Math.floor(v);
	}
}
