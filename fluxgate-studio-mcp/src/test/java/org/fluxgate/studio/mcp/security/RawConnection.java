package org.fluxgate.studio.mcp.security;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * One connection to the started application that a test drives by hand. It can send a part of a
 * request, read one answer while the connection stays open, and wait for the end of the connection.
 * Every wait ends with the event itself. The bound is there for a server that never answers, and it
 * is far above what a slow machine needs.
 */
final class RawConnection implements AutoCloseable {

  private static final int BOUND_MILLIS = 20_000;

  private final Socket socket;

  RawConnection(int port) throws IOException {
    socket = new Socket("127.0.0.1", port);
    socket.setSoTimeout(BOUND_MILLIS);
  }

  /** The head of a request, with a Host header in front of the given header lines. */
  static String head(String requestLine, String... headers) {
    return requestLine
        + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
        + String.join("", Arrays.stream(headers).map(line -> line + "\r\n").toList())
        + "\r\n";
  }

  void send(String text) throws IOException {
    socket.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
  }

  /** Whether an answer has arrived. Does not wait for one. */
  boolean answered() throws IOException {
    return socket.getInputStream().available() > 0;
  }

  /** The head of the next answer. Its body is read and dropped, and the connection stays open. */
  String answerHead() throws IOException {
    StringBuilder head = new StringBuilder();
    while (head.indexOf("\r\n\r\n") < 0) {
      int next = socket.getInputStream().read();
      if (next < 0) {
        throw new IOException("The server closed the connection after " + head);
      }
      head.append((char) next);
    }
    String length = "Content-Length: ";
    int start = head.indexOf(length) + length.length();
    int bytes = Integer.parseInt(head.substring(start, head.indexOf("\r\n", start)));
    socket.getInputStream().skipNBytes(bytes);
    return head.toString();
  }

  /** Everything that arrives until the server closes the connection. */
  String untilClosed() throws IOException {
    try {
      return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    } catch (SocketTimeoutException stillOpen) {
      throw new AssertionError("The server neither answered nor closed the connection", stillOpen);
    }
  }

  /** Tells the server that nothing more comes, and waits until it has closed its side as well. */
  String finish() throws IOException {
    socket.shutdownOutput();
    return untilClosed();
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }
}
