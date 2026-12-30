package autofarmer;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Writes what the mod does to logs/autofarmer-test-(time).csv, to compare with an anti-cheat's flags. */
class TestLog {
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
	private static final DateTimeFormatter FILE = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss");

	private static PrintWriter out;
	private static String mode = "";
	private static float yaw;
	private static float pitch;
	private static boolean jumping;
	private static int ticks;

	/** Call once per tick, after the modes have run. */
	static void tick(Minecraft client) {
		String now = !AutoFarmer.config.testLog || client.player == null ? ""
				: AutoFarmer.farmer.running ? "waypoints"
				: AutoFarmer.hunter.running ? "hunt"
				: AutoFarmer.fisher.running ? "fishing" : "";
		if (!now.isEmpty() && AutoFarmer.config.humanLike && !now.equals("waypoints")) now += " human-like";
		if (!now.equals(mode)) {
			close();
			mode = now;
			if (!now.isEmpty()) open(client);
		}
		if (out == null || client.player == null) return;

		float newYaw = client.player.getYRot(), newPitch = client.player.getXRot();
		if (newYaw != yaw || newPitch != pitch) {
			event("turn", String.format(Locale.ROOT, "%.3f %.3f", newYaw - yaw, newPitch - pitch));
		}
		yaw = newYaw;
		pitch = newPitch;
		boolean jump = client.options.keyJump.isDown();
		if (jump && !jumping) event("jump", "");
		jumping = jump;
		if (++ticks % 100 == 0) out.flush();
	}

	static void event(String name, String detail) {
		Minecraft client = Minecraft.getInstance();
		if (out == null || client.player == null) return;
		out.println(String.format(Locale.ROOT, "%s,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%s",
				LocalDateTime.now().format(TIME), mode, name,
				client.player.getX(), client.player.getY(), client.player.getZ(),
				client.player.getYRot(), client.player.getXRot(), detail.replace(',', ' ')));
	}

	private static void open(Minecraft client) {
		Path file = FabricLoader.getInstance().getGameDir().resolve("logs")
				.resolve("autofarmer-test-" + LocalDateTime.now().format(FILE) + ".csv");
		try {
			Files.createDirectories(file.getParent());
			out = new PrintWriter(Files.newBufferedWriter(file));
			out.println("time,mode,event,x,y,z,yaw,pitch,detail");
			yaw = client.player.getYRot();
			pitch = client.player.getXRot();
			jumping = false;
			Farmer.say(client, "test log: logs/" + file.getFileName());
		} catch (IOException e) {
			Farmer.say(client, "could not create the test log: " + e.getMessage());
		}
	}

	private static void close() {
		if (out != null) out.close();
		out = null;
	}
}
