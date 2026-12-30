package autofarmer;

import net.minecraft.network.chat.Component;

import java.text.Normalizer;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Collects the titles, subtitles and action bar messages the server shows. */
public class ScreenText {
	private static final String SMALL = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡʏᴢ";
	private static final String PLAIN = "abcdefghijklmnopqrstuvwyz";
	private static final Queue<String> TEXTS = new ConcurrentLinkedQueue<>();

	public static void seen(Component text) {
		if (AutoFarmer.fisher.running && text != null) TEXTS.add(plain(text.getString()));
	}

	/** The oldest text not looked at yet, or null. */
	static String next() {
		return TEXTS.poll();
	}

	static void clear() {
		TEXTS.clear();
	}

	/** Lower case, without color codes or fancy letters ("ʀᴇᴇʟ ɪɴ" becomes "reel in"). */
	static String plain(String text) {
		String clean = Normalizer.normalize(text.replaceAll("§.", ""), Normalizer.Form.NFKC).toLowerCase();
		StringBuilder out = new StringBuilder();
		for (char c : clean.toCharArray()) {
			int i = SMALL.indexOf(c);
			out.append(i >= 0 ? PLAIN.charAt(i) : c);
		}
		return out.toString().replaceAll("\\s+", " ").trim();
	}
}
