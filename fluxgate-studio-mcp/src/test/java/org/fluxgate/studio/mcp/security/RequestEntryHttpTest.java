package org.fluxgate.studio.mcp.security;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.node.ObjectNode;

/**
 * Nobody can keep the workers of the web server busy by letting them wait. The application of this
 * class waits a minute for the next piece of a request. That is far more than the bound of every
 * wait in these tests, so an answer or an end of a connection that arrives was not waited for. It
 * would also read forms with parts, which the settings file switches off, so the tests show that
 * the filters keep such a form away without the help of that switch.
 */
@StudioMcpHttpTest
@TestPropertySource(
    properties = {"server.tomcat.connection-timeout=60s", "spring.servlet.multipart.enabled=true"})
@ExtendWith(OutputCaptureExtension.class)
class RequestEntryHttpTest {

  private static final String LENGTH = "Content-Length: 1000";
  private static final String CHUNKED = "Transfer-Encoding: chunked";

  @LocalServerPort private int port;

  @Autowired private ApplicationContext application;

  private final StubIssuer issuer = TestEnvironment.issuer();

  static Stream<Arguments> requestsWhoseBodyNeverComes() {
    String unlisted = "Origin: https://evil.example";
    String json = "Content-Type: application/json";
    String parts = "Content-Type: multipart/form-data; boundary=b";
    String post = "POST /mcp";
    String health = "GET /actuator/health";
    return Stream.of(
        arguments("no token", 401, RawConnection.head(post, LENGTH)),
        arguments("no token, in chunks", 401, RawConnection.head(post, CHUNKED)),
        arguments("no token, a part of it", 401, RawConnection.head(post, LENGTH) + "{"),
        arguments("no token, no chunk", 401, RawConnection.head(post, CHUNKED) + "3E8\r\n"),
        arguments("unlisted origin", 403, RawConnection.head(post, unlisted, LENGTH)),
        arguments("too large", 413, RawConnection.head(post, "Content-Length: 300000")),
        arguments("refused path", 400, RawConnection.head("POST /mcp;x=1", LENGTH)),
        arguments("refused path, parts", 400, RawConnection.head("POST /mcp;x=1", parts, LENGTH)),
        arguments("health", 413, RawConnection.head(health, json, LENGTH)),
        arguments("health, in chunks", 413, RawConnection.head(health, json, CHUNKED)),
        arguments("whole server", 200, RawConnection.head("OPTIONS *", LENGTH)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsWhoseBodyNeverComes")
  void aBodyThatNeverComesIsNotWaitedFor(String name, int status, String request) throws Exception {
    try (RawConnection connection = new RawConnection(port)) {
      connection.send(request);
      assertThat(connection.untilClosed()).startsWith("HTTP/1.1 " + status + " ");
    }
  }

  static Stream<Arguments> requestsWhoseLengthCannotBeRead() {
    String post = "POST /mcp";
    String word = "Content-Length: abc";
    return Stream.of(
        arguments("a word", RawConnection.head(post, word)),
        arguments("nothing", RawConnection.head(post, "Content-Length:")),
        arguments("below zero", RawConnection.head(post, "Content-Length: -1")),
        arguments("too large a number", RawConnection.head(post, LENGTH + "0".repeat(20))),
        arguments("two lines", RawConnection.head(post, LENGTH, LENGTH)),
        arguments("a word, in chunks", RawConnection.head(post, CHUNKED, word)),
        arguments("a word, health", RawConnection.head("GET /actuator/health", word)),
        arguments("a word, whole server", RawConnection.head("OPTIONS *", word)));
  }

  /** Nobody needs a token for such a request, so it must not be able to fill the log. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsWhoseLengthCannotBeRead")
  void aLengthThatCannotBeReadIsRefusedWithoutALineInTheLog(
      String name, String request, CapturedOutput output) throws Exception {
    try (RawConnection connection = new RawConnection(port)) {
      connection.send(request);
      assertThat(connection.untilClosed()).startsWith("HTTP/1.1 400 ");
    }
    assertThat(output.getAll()).doesNotContain("Error processing request", "\tat ");
  }

  static Stream<Arguments> requestsWhoseHeadIsTooLong() {
    String filler = "X-Long: " + "a".repeat(17_000);
    return Stream.of(
        arguments("a body, length first", RawConnection.head("POST /mcp", LENGTH, filler)),
        arguments("a body, length last", RawConnection.head("POST /mcp", filler, LENGTH)),
        arguments("health", RawConnection.head("GET /actuator/health", LENGTH, filler)));
  }

  /** The same holds for a head above the limit, which a proxy in front passes on. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsWhoseHeadIsTooLong")
  void aHeadThatIsTooLongIsRefusedWithoutALineInTheLog(
      String name, String request, CapturedOutput output) throws Exception {
    try (RawConnection connection = new RawConnection(port)) {
      connection.send(request);
      assertThat(connection.untilClosed()).startsWith("HTTP/1.1 400 ");
    }
    assertThat(output.getAll()).doesNotContain("Error processing request", "\tat ");
  }

  @Test
  void aClientIsToldThatItsConnectionEnds() throws Exception {
    try (RawConnection connection = new RawConnection(port)) {
      connection.send(RawConnection.head("POST /mcp", LENGTH));
      assertThat(connection.untilClosed()).contains("\r\nConnection: close\r\n");
    }
  }

  @Test
  void aClientThatSendsItsWholeBodyKeepsItsConnection() throws Exception {
    String token = issuer.mint("entry-keeps-connection");
    try (RawConnection connection = new RawConnection(port)) {
      for (String bearer : Arrays.asList(null, token, "this-is-not-a-token", token)) {
        connection.send(listTools(bearer));
        assertThat(connection.answerHead())
            .startsWith(token.equals(bearer) ? "HTTP/1.1 200 " : "HTTP/1.1 401 ")
            .doesNotContain("Connection: close");
      }
      ObjectNode request = McpTestClient.request("tools/list", null);
      String chunk = Integer.toHexString(request.toString().length()) + "\r\n" + request + "\r\n";
      connection.send(head(request, token, CHUNKED) + chunk + "0\r\n\r\n");
      assertThat(connection.answerHead())
          .startsWith("HTTP/1.1 200 ")
          .doesNotContain("Connection: close");
    }
  }

  /** The server reads such a body in many pieces, and all of them have to be taken. */
  @Test
  void aRefusedBodyOfManyPacketsDoesNotCostTheConnection() throws Exception {
    String request = RawConnection.head("POST /mcp", "Content-Length: 60000");
    try (RawConnection connection = new RawConnection(port)) {
      for (int i = 0; i < 5; i++) {
        connection.send(request + " ".repeat(60_000));
        assertThat(connection.answerHead())
            .as("request %d", i)
            .startsWith("HTTP/1.1 401 ")
            .doesNotContain("Connection: close");
      }
    }
  }

  @Test
  void theNextRequestOnAConnectionIsNotTakenForARestOfTheBody() throws Exception {
    String token = issuer.mint("entry-next-request");
    try (RawConnection connection = new RawConnection(port)) {
      connection.send(listTools(null) + listTools(token));
      assertThat(connection.answerHead()).startsWith("HTTP/1.1 401 ");
      assertThat(connection.answerHead()).startsWith("HTTP/1.1 200 ");
    }
  }

  /**
   * More callers than the web server has workers announce a body and keep it back. Those with a
   * place hold it as long as the test wants, and everybody else is answered.
   */
  @Test
  void theServerStillAnswersWhileEveryPlaceIsTaken() throws Exception {
    String token = issuer.mint("entry-places");
    String neverFinished = head(McpTestClient.request("tools/list", null), token, LENGTH);
    McpTestClient client = new McpTestClient(port);
    int withoutPlace = 60;
    List<RawConnection> callers = new ArrayList<>();
    try {
      for (int i = 0; i < RequestEntryConfiguration.PLACES + withoutPlace; i++) {
        RawConnection caller = new RawConnection(port);
        callers.add(caller);
        caller.send(neverFinished);
      }
      await()
          .atMost(20, SECONDS)
          .untilAsserted(() -> assertThat(answered(callers)).hasSize(withoutPlace));

      assertThat(client.get("/actuator/health", Map.of()).status()).isEqualTo(200);
      String metadata = "/.well-known/oauth-protected-resource/mcp";
      assertThat(client.get(metadata, Map.of()).status()).isEqualTo(200);
      assertThat(client.listTools(null).status()).isEqualTo(401);
      Reply busy = client.listTools(token);
      assertThat(busy.status()).isEqualTo(503);
      assertThat(busy.headerValues("Retry-After")).containsExactly("1");
      assertThat(busy.body()).isEmpty();

      List<RawConnection> holders = new ArrayList<>(callers);
      holders.removeAll(answered(callers));
      for (RawConnection holder : holders) {
        holder.finish();
      }
      assertThat(client.listTools(token).status()).isEqualTo(200);
    } finally {
      for (RawConnection caller : callers) {
        caller.close();
      }
    }
  }

  private static List<RawConnection> answered(List<RawConnection> callers) throws IOException {
    List<RawConnection> answered = new ArrayList<>();
    for (RawConnection caller : callers) {
      if (caller.answered()) {
        answered.add(caller);
      }
    }
    return answered;
  }

  /** Checking a token can already wait for the signing keys, so every filter stands before that. */
  @Test
  void theFiltersStandInTheirOrderInFrontOfTheSecurityFilters() {
    List<String> front =
        application.getBeansOfType(FilterRegistrationBean.class).values().stream()
            .filter(filter -> filter.getOrder() < SecurityFilterProperties.DEFAULT_FILTER_ORDER)
            .sorted(Comparator.comparingInt(FilterRegistrationBean::getOrder))
            .map(filter -> filter.getFilter().getClass().getSimpleName())
            .toList();
    assertThat(front)
        .containsSubsequence(
            "OriginHostFilter",
            "RequestSizeFilter",
            "NarrowRequestFilter",
            "WaitingRequestsFilter");
  }

  private static String listTools(String bearer) {
    ObjectNode request = McpTestClient.request("tools/list", null);
    return head(request, bearer, "Content-Length: " + request.toString().length()) + request;
  }

  /** The head of a well formed request. The last line says how its body is sent. */
  private static String head(ObjectNode request, String bearer, String bodyLine) {
    List<String> lines = new ArrayList<>();
    McpTestClient.headers(request, bearer).forEach((name, value) -> lines.add(name + ": " + value));
    lines.add(bodyLine);
    return RawConnection.head("POST /mcp", lines.toArray(String[]::new));
  }
}
