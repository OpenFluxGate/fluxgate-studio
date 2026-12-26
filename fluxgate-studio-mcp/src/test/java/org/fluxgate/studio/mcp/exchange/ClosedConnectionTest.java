package org.fluxgate.studio.mcp.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A server may close an idle connection at the moment in which the next request is on its way. */
class ClosedConnectionTest {

  private static final String REQUEST_END = "a=form";

  /** Answers one request on a connection and closes the connection when another one arrives. */
  private static void serve(ServerSocket server, AtomicInteger answered) {
    while (!server.isClosed()) {
      try (Socket connection = server.accept()) {
        InputStream in = connection.getInputStream();
        StringBuilder request = new StringBuilder();
        while (request.indexOf(REQUEST_END) < 0) {
          int next = in.read();
          if (next < 0) {
            throw new EOFException("The request broke off");
          }
          request.append((char) next);
        }
        answered.incrementAndGet();
        connection
            .getOutputStream()
            .write(
                "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".getBytes(StandardCharsets.UTF_8));
        in.read();
      } catch (IOException e) {
        // The connection broke off, or the test is over.
      }
    }
  }

  @Test
  void aFormIsSentOnceMoreWhenItsConnectionWasClosed() throws Exception {
    AuthorizationServerHttp http =
        new AuthorizationServerHttp(Duration.ofSeconds(2), Duration.ofSeconds(3));
    AtomicInteger answered = new AtomicInteger();
    try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
      Thread.ofPlatform().daemon().start(() -> serve(server, answered));
      URI address = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/token");
      for (int i = 1; i <= 4; i++) {
        byte[] form = REQUEST_END.getBytes(StandardCharsets.UTF_8);
        assertThat(http.postForm(address, "Basic x", form).status())
            .as("form %d", i)
            .isEqualTo(200);
        assertThat(answered).hasValue(i);
      }
    } finally {
      http.close();
    }
  }

  @Test
  void theTimeForAnAnswerIsAddedToTheTimeForTheConnection() {
    AuthorizationServerHttp http =
        new AuthorizationServerHttp(Duration.ofSeconds(2), Duration.ofSeconds(3));
    assertThat(http.timeLimit()).isEqualTo(Duration.ofSeconds(5));
    http.close();
  }

  @Test
  void onlyAClosedConnectionIsWorthASecondTry() {
    for (IOException closed :
        List.of(new IOException("no bytes"), new EOFException(), new SocketException("reset"))) {
      assertThat(AuthorizationServerHttp.worthASecondTry(closed)).as("%s", closed).isTrue();
    }
    for (IOException other :
        List.of(
            new HttpTimeoutException("no answer in time"),
            new HttpConnectTimeoutException("no connection in time"),
            new ConnectException("refused"),
            new InterruptedIOException("interrupted"),
            new AuthorizationServerHttp.AnswerTooLargeException())) {
      assertThat(AuthorizationServerHttp.worthASecondTry(other)).as("%s", other).isFalse();
    }
  }
}
