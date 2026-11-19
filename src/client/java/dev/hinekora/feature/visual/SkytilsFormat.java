package dev.hinekora.feature.visual;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.brotli.dec.BrotliInputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Skytils' waypoint share string: a header naming the compression, then the
 * base64 of the compressed category JSON. Reading every version means a string
 * from any Skytils build pastes in; writing V1 (gzip) means what we hand out
 * reads back into any Skytils build, old or new.
 */
final class SkytilsFormat {
	private static final String HEADER = "<Skytils-Waypoint-Data>(V";

	private SkytilsFormat() {
	}

	static JsonObject decode(String text) throws IOException {
		String trimmed = text.strip();
		int version = 0; // no header: Skytils' original plain-base64 JSON
		String payload = trimmed;
		if (trimmed.startsWith(HEADER)) {
			int close = trimmed.indexOf("):");
			if (close < 0) {
				throw new IOException("malformed Skytils header");
			}
			version = Integer.parseInt(trimmed.substring(HEADER.length(), close));
			payload = trimmed.substring(close + 2);
		}
		// MIME decoding skips line breaks a chat or Discord paste may have added
		InputStream raw = new ByteArrayInputStream(Base64.getMimeDecoder().decode(payload));
		InputStream decoded = switch (version) {
			case 0 -> raw;
			case 1 -> new GZIPInputStream(raw);
			case 2 -> new BrotliInputStream(raw);
			default -> throw new IOException("unknown Skytils waypoint version V" + version);
		};
		try (decoded) {
			return JsonParser.parseString(new String(decoded.readAllBytes(), StandardCharsets.UTF_8))
					.getAsJsonObject();
		}
	}

	static String encode(JsonObject root) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
			gzip.write(root.toString().getBytes(StandardCharsets.UTF_8));
		}
		return HEADER + "1):" + Base64.getEncoder().encodeToString(bytes.toByteArray());
	}

	/** Self-check; needs only gson and brotli-dec on the classpath. */
	public static void main(String[] args) throws IOException {
		JsonObject sample = JsonParser.parseString("{\"categories\":[{\"name\":\"a\",\"island\":\"rift\","
				+ "\"waypoints\":[{\"name\":\"p\",\"x\":1,\"y\":2,\"z\":3,\"enabled\":true}]}]}").getAsJsonObject();
		if (!decode(encode(sample)).equals(sample)) {
			throw new AssertionError("gzip round trip changed the JSON");
		}
		String plain = Base64.getEncoder().encodeToString(sample.toString().getBytes(StandardCharsets.UTF_8));
		if (!decode(plain).equals(sample)) {
			throw new AssertionError("headerless base64 did not decode");
		}
		if (args.length > 0) {
			System.out.println(decode(args[0]));
		}
		System.out.println("ok");
	}
}
