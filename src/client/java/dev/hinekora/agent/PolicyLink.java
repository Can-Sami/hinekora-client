package dev.hinekora.agent;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * The line-for-line conversation with `hka serve` on this machine: one tick
 * line out, one action line back. Blocking, because the answer is the next
 * tick's input and a late one is useless.
 */
final class PolicyLink implements Closeable {
	private final Socket socket;
	private final OutputStream out;
	private final BufferedReader in;

	private PolicyLink(Socket socket) throws IOException {
		this.socket = socket;
		this.out = socket.getOutputStream();
		this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
	}

	/** Loopback only: tick lines hold chat and other players' names and must not leave the machine. */
	static PolicyLink connect(int port, int connectMillis, int replyMillis) throws IOException {
		Socket socket = new Socket();
		try {
			socket.setTcpNoDelay(true);
			socket.setSoTimeout(replyMillis);
			socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), connectMillis);
			return new PolicyLink(socket);
		} catch (IOException e) {
			socket.close();
			throw e;
		}
	}

	void send(String line) throws IOException {
		out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	/** Sends a line and waits for the answer; a timeout or a closed socket throws. */
	String ask(String line) throws IOException {
		send(line);
		String reply = in.readLine();
		if (reply == null) {
			throw new IOException("the policy closed the connection");
		}
		return reply;
	}

	@Override
	public void close() {
		try {
			socket.close();
		} catch (IOException ignored) {
			// closing is the end either way
		}
	}
}
