package autofarmer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * A* over blocks: walks, steps up one block, drops down, leaps over gaps and down several steps at
 * once, swims on the surface, and avoids lava and other harmful blocks. Contains no Minecraft code, so it can be tested on its own.
 */
class PathFinder {
	/** What fills a block: 0 = nothing, above 0 = height of its solid part, or HAZARD / WATER. */
	interface Grid {
		double cell(int x, int y, int z);
	}

	/** A place to stand. h is the exact height of the feet. */
	record Node(int x, int y, int z, double h) {
		double cx() { return x + 0.5; }
		double cz() { return z + 0.5; }
	}

	/**
	 * The mob: its hitbox, the point to see, and how close the player's eyes must get.
	 * With place set it is a spot to stand on instead, and reach is how close the feet must get.
	 */
	record Goal(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
			double eyeY, double reach, boolean place) {
		static Goal place(double x, double y, double z, double within) {
			return new Goal(x, y, z, x, y, z, y, within, true);
		}

		double midX() { return (minX + maxX) / 2; }
		double midZ() { return (minZ + maxZ) / 2; }
	}

	/** Going from one node to the next. */
	record Move(Node from, Node to) {}

	/** What the player can do: how far it may fall, whether that hurts, jump over gaps, and jump height. */
	record Skills(int drop, boolean fallHurts, boolean leaps, double jump) {
		/** True if jumps go much higher than normal, which also makes them longer. */
		boolean boosted() {
			return jump > 1.3;
		}
	}

	private record Open(long key, double cost, double total) {}

	static final double HAZARD = -1;
	static final double WATER = -2;
	private static final double EYES = 1.62;
	private static final double LOW = 0.6; // can be walked up without jumping
	private static final int MAX_NODES = 8000;
	private static final int[][] STEPS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

	private final Grid grid;
	// blocks already looked up, as a simple hash table: several times faster than a HashMap here
	private long[] cellKeys = new long[1 << 10];
	private double[] cellValues = new double[1 << 10];
	private int cellCount;
	private final Set<Node> badSpots;
	private final Set<Move> badMoves;
	private final Skills skills;
	private final int maxDrop;

	/** badSpots: places the mob turned out not to be hittable from. badMoves: steps that failed before. */
	PathFinder(Grid grid, Set<Node> badSpots, Set<Move> badMoves, Skills skills) {
		this.grid = grid;
		this.badSpots = badSpots;
		this.badMoves = badMoves;
		this.skills = skills;
		this.maxDrop = skills.drop;
	}

	/** The route to the goal, part of it if the goal is far away, or null if there is none. */
	List<Node> find(double px, double py, double pz, Goal goal) {
		Node start = standing(px, py, pz);
		if (start == null) return null;
		Map<Long, Node> nodes = new HashMap<>();
		Map<Long, Double> costs = new HashMap<>();
		Map<Long, Long> from = new HashMap<>();
		PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.total, b.total));
		long first = key(start.x, start.y, start.z);
		nodes.put(first, start);
		costs.put(first, 0.0);
		open.add(new Open(first, 0, guess(start, goal)));
		long closest = first;
		int seen = 0;
		long steep = -1; // a spot to hit from, but only by looking far up or down
		double steepCost = 0;

		while (!open.isEmpty()) {
			Open next = open.poll();
			if (next.cost > costs.get(next.key)) continue; // a cheaper way here was found since
			Node node = nodes.get(next.key);
			if (steep >= 0 && next.total > steepCost + 8) break; // a level spot would be too far out of the way
			if (!badSpots.contains(node) && arrived(node, goal)) {
				if (goal.place || !steep(node.cx(), node.h, node.cz(), goal)) return trace(next.key, nodes, from);
				if (steep < 0) {
					steep = next.key;
					steepCost = next.total;
				}
			}
			if (guess(node, goal) < guess(nodes.get(closest), goal)) closest = next.key;
			if (++seen >= MAX_NODES) {
				break;
			}
			for (int[] step : STEPS) {
				for (int far = 1; far <= (skills.leaps ? skills.boosted() ? 6 : 5 : 1); far++) {
					Node to = far == 1 ? step(node, step[0], step[1]) : leap(node, step[0], step[1], far);
					if (to != null) consider(node, to, far, next, goal, nodes, costs, from, open);
				}
				for (int up = 2; up <= skills.jump; up++) {
					Node to = climb(node, step[0], step[1], up);
					if (to != null) consider(node, to, 1, next, goal, nodes, costs, from, open);
				}
			}
		}
		if (steep >= 0) return trace(steep, nodes, from);
		// too far to plan in one go, or a place outside the loaded world: head for the closest spot and
		// plan again from there
		if (open.isEmpty() && !goal.place) return null;
		boolean closer = guess(start, goal) - guess(nodes.get(closest), goal) > 3;
		return closer ? trace(closest, nodes, from) : null;
	}

	private void consider(Node node, Node to, int far, Open next, Goal goal, Map<Long, Node> nodes,
			Map<Long, Double> costs, Map<Long, Long> from, PriorityQueue<Open> open) {
		double cost = next.cost + price(node, to, far);
		long key = key(to.x, to.y, to.z);
		if (cost >= costs.getOrDefault(key, Double.MAX_VALUE)) return;
		if (!badMoves.isEmpty() && badMoves.contains(new Move(node, to))) return;
		costs.put(key, cost);
		nodes.put(key, to);
		from.put(key, next.key);
		open.add(new Open(key, cost, cost + guess(to, goal)));
	}

	/** True if hitting the mob from here means looking far up or down. */
	static boolean steep(double x, double h, double z, Goal g) {
		double eye = h + EYES;
		double up = Math.max(0, Math.max(g.minY - eye, eye - g.maxY));
		double flat = Math.hypot(x - g.midX(), z - g.midZ());
		return up > 0.9 && up > flat * 0.45;
	}

	/** With jump boost: straight up onto a block two or more higher. */
	private Node climb(Node a, int dx, int dz, int up) {
		if (dx != 0 && dz != 0 || cell(a.x, a.y, a.z) == WATER) return null;
		int x = a.x + dx, y = a.y + up, z = a.z + dz;
		double h = ground(x, y, z);
		if (Double.isNaN(h) || h - a.h <= 1.2 || h - a.h > skills.jump + 0.05) return null;
		for (int i = a.y + 2; i <= y + (h - y > 0.2 ? 2 : 1); i++) {
			if (cell(a.x, i, a.z) != 0) return null; // no room to jump
		}
		return new Node(x, y, z, h);
	}

	/** A sprinting jump over a gap, or over several steps down at once. */
	private Node leap(Node a, int dx, int dz, int far) {
		if (dx != 0 && dz != 0) return null;
		if (cell(a.x, a.y, a.z) == WATER || cell(a.x, a.y + 2, a.z) != 0) return null;
		boolean raised = a.h - a.y > 0.2;
		int head = (raised ? 3 : 2) + (skills.boosted() ? (int) Math.ceil(skills.jump) : 0);
		for (int i = 3; i <= head; i++) {
			if (cell(a.x, a.y + i, a.z) != 0) return null;
		}
		boolean gap = false;
		for (int i = 1; i <= far; i++) {
			int x = a.x + dx * i, z = a.z + dz * i;
			for (int y = a.y; y <= a.y + head; y++) {
				if (cell(x, y, z) != 0 && !(i == far && y == a.y)) return null; // something in the way
			}
			if (i == far) break;
			double floor = drop(x, a.y, z);
			if (Double.isNaN(floor)) return null; // never over lava or a deep hole
			if (a.h - floor > LOW) gap = true;
		}
		int x = a.x + dx * far, z = a.z + dz * far;
		for (int y = a.y + 1; y > a.y - maxDrop; y--) {
			double h = ground(x, y, z);
			if (Double.isNaN(h)) {
				if (y <= a.y && cell(x, y, z) != 0) return null;
				continue;
			}
			double fall = a.h - h;
			if (fall < -LOW || !(gap || fall > LOW)) return null;
			if (far > (skills.boosted() ? 6 : fall > 2.5 ? 5 : fall > LOW ? 4 : 3) || cell(x, y, z) == WATER) return null;
			return new Node(x, y, z, h);
		}
		return null;
	}

	/** Height of the first thing below this block, or NaN if that is harmful or too far down. */
	private double drop(int x, int y, int z) {
		for (int i = 0; i <= maxDrop + 1; i++) {
			double c = cell(x, y - i, z);
			if (c == HAZARD) return Double.NaN;
			if (c != 0) return y - i + Math.max(0, c);
		}
		return Double.NaN;
	}

	/** True if you can walk straight from (x, z) to the node on level ground, without clipping a corner. */
	boolean straight(double x, double h, double z, Node to) {
		double dx = to.cx() - x, dz = to.cz() - z;
		double lowest = h, highest = h;
		int parts = (int) Math.ceil(Math.hypot(dx, dz) / 0.25);
		for (int i = 0; i <= parts; i++) {
			double t = parts == 0 ? 1 : (double) i / parts;
			for (int corner = 0; corner < 4; corner++) {
				double g = ground(floor(x + dx * t + (corner % 2 == 0 ? 0.31 : -0.31)), to.y,
						floor(z + dz * t + (corner < 2 ? 0.31 : -0.31)));
				if (Double.isNaN(g)) return false;
				lowest = Math.min(lowest, g);
				highest = Math.max(highest, g);
				if (highest - lowest > LOW) return false;
			}
		}
		return true;
	}

	/** False if this spot is above lava, another harmful block, or a drop that is too deep. */
	boolean safe(double x, double y, double z) {
		int top = floor(y + 0.2);
		for (int down = 0; down <= maxDrop + 1; down++) {
			double c = cell(floor(x), top - down, floor(z));
			if (c == HAZARD) return false;
			if (c != 0) return true;
		}
		return false;
	}

	/** The standable block under the player, who may be leaning over the edge of it. */
	private Node standing(double px, double py, double pz) {
		Node node = standing(px, py, pz, 1.0, 1.1);
		return node != null ? node : standing(px, py, pz, 1.6, 3.2); // on an odd edge: step down from it
	}

	private Node standing(double px, double py, double pz, double maxDistance, double maxDrop) {
		int x = floor(px), y = floor(py + 0.2), z = floor(pz);
		Node best = null;
		double bestDistance = maxDistance;
		for (int dy : new int[] {0, 1, -1, -2, -3}) { // 1: halfway up a stair
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					double h = ground(x + dx, y + dy, z + dz);
					double distance = Math.hypot(x + dx + 0.5 - px, z + dz + 0.5 - pz);
					if (dx == 0 && dz == 0) distance = 0;
					if (h - py > 0.6 || py - h > maxDrop) continue; // not what the player is standing on
					if (Double.isNaN(h) || distance >= bestDistance) continue;
					best = new Node(x + dx, y + dy, z + dz, h);
					bestDistance = distance;
				}
			}
		}
		return best;
	}

	private Node step(Node a, int dx, int dz) {
		int x = a.x + dx, z = a.z + dz;
		boolean diagonal = dx != 0 && dz != 0;
		if (diagonal && !(corner(a, x, a.z) && corner(a, a.x, z))) return null;
		for (int y = a.y + 1; y >= a.y - (diagonal ? 2 : maxDrop); y--) {
			double h = ground(x, y, z);
			if (!Double.isNaN(h)) {
				double rise = h - a.h;
				if (rise > Math.max(1.2, skills.jump) || rise < -maxDrop - 0.2) return null;
				if (diagonal && rise > LOW && !(cell(x, a.y + 2, a.z) == 0 && cell(a.x, a.y + 2, z) == 0)) return null;
				if (rise > LOW && (cell(a.x, a.y + 2, a.z) != 0
						|| (a.h - a.y > 0.2 && cell(a.x, a.y + 3, a.z) != 0))) return null; // no room to jump
				if (y < a.y && cell(x, a.y + 1, z) != 0) return null; // head would hit something
				if (y <= a.y && a.h - a.y > 0.2 && cell(x, a.y + 2, z) != 0) return null;
				return new Node(x, y, z, h);
			}
			if (y <= a.y && cell(x, y, z) != 0) return null; // solid or harmful
		}
		return null;
	}

	/** True if the player can brush past this corner on a diagonal, and it is no danger to slip into. */
	private boolean corner(Node a, int x, int z) {
		double feet = cell(x, a.y, z);
		return feet != HAZARD && feet <= a.h - a.y + LOW && cell(x, a.y + 1, z) == 0
				&& (a.h - a.y <= 0.2 || cell(x, a.y + 2, z) == 0) && !Double.isNaN(drop(x, a.y, z));
	}

	private double price(Node a, Node b, int far) {
		double cost = Math.hypot(b.x - a.x, b.z - a.z);
		double fall = a.h - b.h;
		if (far > 1) {
			cost = Math.max(cost * 0.8, (skills.boosted() ? 5.5 : 3.8) + Math.max(0, fall) * 0.25); // a jump takes a while, however short
			fall += 1.25; // jumping up first makes the fall longer
		}
		if (skills.fallHurts && fall > 3) cost += (fall - 3) * 3; // each block past three costs half a heart
		if (cell(b.x, b.y, b.z) == WATER) cost *= 2.5;
		if (b.h - a.h > LOW) cost += skills.boosted() ? 2 + (b.h - a.h) * 0.4 : 1;
		if (a.h - b.h > LOW && far == 1) cost += 0.5;
		for (int i = 0; i < 4; i++) { // keep some distance from lava and the like
			int x = b.x + STEPS[i][0], z = b.z + STEPS[i][1];
			if (cell(x, b.y, z) == HAZARD || cell(x, b.y - 1, z) == HAZARD) cost += 4;
		}
		return cost;
	}

	/** Height of the feet when standing in this block, or NaN if you can't. */
	private double ground(int x, int y, int z) {
		double feet = cell(x, y, z);
		if (feet == HAZARD || feet > 0.5625 || cell(x, y + 1, z) != 0) return Double.NaN;
		if (feet == WATER) return y;
		if (feet > 0) return feet > 0.2 && cell(x, y + 2, z) != 0 ? Double.NaN : y + feet;
		double floor = cell(x, y - 1, z);
		return floor > 0.5625 && floor <= 1 ? y + floor - 1 : Double.NaN;
	}

	private boolean arrived(Node n, Goal g) {
		if (!g.place) return canHit(n, g);
		return Math.hypot(n.cx() - g.minX, n.cz() - g.minZ) <= g.reach && Math.abs(n.h - g.minY) < 2;
	}

	private boolean canHit(Node n, Goal g) {
		double ex = n.cx(), ey = n.h + EYES, ez = n.cz();
		double dx = Math.max(0, Math.max(g.minX - ex, ex - g.maxX));
		double dy = Math.max(0, Math.max(g.minY - ey, ey - g.maxY));
		double dz = Math.max(0, Math.max(g.minZ - ez, ez - g.maxZ));
		if (dx * dx + dy * dy + dz * dz > g.reach * g.reach) return false;
		for (int i = 1; i < 20; i++) { // is anything solid in between?
			double t = i / 20.0;
			double y = ey + (g.eyeY - ey) * t;
			double c = cell(floor(ex + (g.midX() - ex) * t), floor(y), floor(ez + (g.midZ() - ez) * t));
			if (c > 0 && y - Math.floor(y) < c) return false;
		}
		return true;
	}

	private static double guess(Node n, Goal g) {
		double dx = Math.abs(n.cx() - g.midX()), dz = Math.abs(n.cz() - g.midZ());
		return Math.max(dx, dz) + 0.414 * Math.min(dx, dz);
	}

	private static List<Node> trace(long key, Map<Long, Node> nodes, Map<Long, Long> from) {
		List<Node> path = new ArrayList<>();
		for (Long k = key; k != null; k = from.get(k)) path.add(nodes.get(k));
		Collections.reverse(path);
		return path;
	}

	private double cell(int x, int y, int z) {
		long key = key(x, y, z) + 1; // 0 marks an empty slot
		int slot = slot(key);
		if (cellKeys[slot] == key) return cellValues[slot];
		double value = grid.cell(x, y, z);
		if (++cellCount > cellKeys.length / 2) {
			grow();
			slot = slot(key);
		}
		cellKeys[slot] = key;
		cellValues[slot] = value;
		return value;
	}

	private int slot(long key) {
		int mask = cellKeys.length - 1;
		int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 40) & mask;
		while (cellKeys[slot] != 0 && cellKeys[slot] != key) slot = (slot + 1) & mask;
		return slot;
	}

	private void grow() {
		long[] keys = cellKeys;
		double[] values = cellValues;
		cellKeys = new long[keys.length * 4];
		cellValues = new double[keys.length * 4];
		for (int i = 0; i < keys.length; i++) {
			if (keys[i] == 0) continue;
			int slot = slot(keys[i]);
			cellKeys[slot] = keys[i];
			cellValues[slot] = values[i];
		}
	}

	private static long key(int x, int y, int z) {
		return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL);
	}

	private static int floor(double v) {
		return (int) Math.floor(v);
	}
}
