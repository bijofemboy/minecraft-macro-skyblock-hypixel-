package autofarmer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Everything the menu can change, saved to config/autofarmer.json. */
public class Config {
	public String mob = "zombie";
	public boolean attack = true;
	public boolean patrol = true;
	public boolean chase = true;
	public boolean sprint = true;
	public boolean leaps = true;
	public boolean fallDamage = false;
	public boolean jumpBoost = false;
	public int jumpHeight = 4;
	public boolean healthStop = true;
	public boolean playerTargets = false;
	public boolean showWaypoints = true;
	public boolean markers = true;
	public String route = "default";
	public double reach = 3.0;
	public double chaseRange = 8.0;
	public double attackDelay = 0.65;
	public double minHealth = 8.0;
	public double huntRange = 48.0;
	public boolean humanLike = true;
	public boolean testLog = false;
	public double fishTimeout = 30.0;
	public double castDelay = 1.0;
	// after a catch
	public boolean useAfter = false; // only read from older settings, see When
	public When useWhen;
	public int useSlot = 2;
	public boolean downAfter = false;
	public When downWhen;
	public int downSlot = 3;
	public double lookTime = 1.5;
	public int afterEvery = 1;
	public String catchText = "reel in, !!!";
	public Map<String, List<double[]>> waypoints = new HashMap<>();

	/** When fishing uses a hotbar slot. */
	public enum When {
		OFF("OFF"), CATCH("EVERY CATCH"), MOB("MOB ONLY");

		final String text;

		When(String text) {
			this.text = text;
		}

		When next() {
			return values()[(ordinal() + 1) % values().length];
		}
	}

	When useWhen() {
		return useWhen != null ? useWhen : useAfter ? When.CATCH : When.OFF;
	}

	When downWhen() {
		return downWhen != null ? downWhen : downAfter ? When.CATCH : When.OFF;
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("autofarmer.json");
	}

	static Config load() {
		try {
			Config config = GSON.fromJson(Files.readString(file()), Config.class);
			if (config != null) return config;
		} catch (IOException | RuntimeException e) {
			// no file yet, or a damaged one: use the defaults
		}
		return new Config();
	}

	void save() {
		try {
			Files.writeString(file(), GSON.toJson(this));
		} catch (IOException e) {
			System.err.println("AutoFarmer could not save its settings: " + e);
		}
	}

	List<double[]> points(String world) {
		return waypoints.computeIfAbsent(key(world), k -> new ArrayList<>());
	}

	private String key(String world) {
		return route.equals("default") ? world : world + "#" + route;
	}

	/** Names of the saved routes in this world. */
	List<String> routes(String world) {
		TreeSet<String> names = new TreeSet<>();
		names.add("default");
		for (String key : waypoints.keySet()) {
			if (key.startsWith(world + "#") && !waypoints.get(key).isEmpty()) {
				names.add(key.substring(world.length() + 1));
			}
		}
		return new ArrayList<>(names);
	}
}
