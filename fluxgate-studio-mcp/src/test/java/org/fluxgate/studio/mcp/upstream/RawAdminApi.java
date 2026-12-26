package org.fluxgate.studio.mcp.upstream;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An Admin API made of a plain socket. It can break the rules of HTTP and close a connection at any
 * moment, which the stub with a real server cannot. Every connection reads one request after the
 * other and lets the script of the test answer it. The requests are counted.
 */
final class RawAdminApi implements AutoCloseable {

  /** Answers one request. */
  @FunctionalInterface
  interface Script {

    /**
     * Writes whatever the test needs. The number counts the requests of this connection from one.
     * The connection stays open for another request only when the result is true.
     */
    boolean answer(int number, OutputStream out) throws IOException, InterruptedException;
  }

  private final ServerSocket server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final AtomicInteger requests = new AtomicInteger();

  RawAdminApi(Script script) throws IOException {
    this.server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    threads.execute(() -> accept(script));
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getLocalPort();
  }

  int requests() {
    return requests.get();
  }

  static void write(OutputStream out, String text) throws IOException {
    out.write(text.getBytes(StandardCharsets.US_ASCII));
    out.flush();
  }

  private void accept(Script script) {
    try {
      while (true) {
        Socket socket = server.accept();
        threads.execute(() -> serve(socket, script));
      }
    } catch (IOException closed) {
      // The test is over.
    }
  }

  private void serve(Socket socket, Script script) {
    try (socket) {
      int number = 0;
      boolean open = true;
      while (open && readRequest(socket.getInputStream())) {
        requests.incrementAndGet();
        number++;
        open = script.answer(number, socket.getOutputStream());
      }
    } catch (IOException | InterruptedException gone) {
      // The other side left or the test is over.
    }
  }

  // Reads a head and the body that it announces. False when the other side closed the connection.
  private static boolean readRequest(InputStream in) throws IOException {
    StringBuilder head = new StringBuilder();
    while (head.indexOf("\r\n\r\n") < 0) {
      int next = in.read();
      if (next < 0) {
        return false;
      }
      head.append((char) next);
    }
    for (String line : head.toString().toLowerCase(Locale.ROOT).split("\r\n")) {
      if (line.startsWith("content-length:")) {
        in.readNBytes(Integer.parseInt(line.substring("content-length:".length()).trim()));
      }
    }
    return true;
  }

  @Override
  public void close() throws IOException {
    server.close();
    threads.shutdownNow();
  }
}
