package dev.hinekora.agent;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PolicyLinkTest {
	@Test
	void asksAndGetsTheAnswerToEachLine() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			Thread echo = Thread.ofVirtual().start(() -> {
				try (Socket game = server.accept();
						BufferedReader in = new BufferedReader(
								new InputStreamReader(game.getInputStream(), StandardCharsets.UTF_8))) {
					for (String line = in.readLine(); line != null; line = in.readLine()) {
						if (!line.equals("silence")) {
							game.getOutputStream().write(("got " + line + "\n").getBytes(StandardCharsets.UTF_8));
						}
					}
				} catch (IOException ignored) {
					// the test closed its side
				}
			});
			try (PolicyLink link = PolicyLink.connect(server.getLocalPort(), 500, 200)) {
				assertEquals("got one", link.ask("one"));
				assertEquals("got two", link.ask("two"));
				assertThrows(IOException.class, () -> link.ask("silence")); // no answer in time
			}
			echo.join(2000);
		}
	}

	@Test
	void sayingNobodyIsThereIsAnError() throws Exception {
		int port;
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			port = taken.getLocalPort();
		}
		assertThrows(IOException.class, () -> PolicyLink.connect(port, 500, 200));
	}
}
