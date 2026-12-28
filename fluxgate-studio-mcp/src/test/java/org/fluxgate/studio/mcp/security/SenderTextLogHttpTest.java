package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.HmacRequestStateCodec;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.catalina.connector.Request;
import org.apache.coyote.http11.Http11Processor;
import org.apache.tomcat.util.http.Parameters;
import org.apache.tomcat.util.http.parser.Cookie;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Text of a sender without a token never reaches the log, whatever place of a request holds it.
 * Every request carries a word behind a character that breaks a line or steers a terminal.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class SenderTextLogHttpTest {

  private static final String WORD = "SENDERWORD";
  private static final String HEALTH = "/actuator/health";
  private static final Map<String, String> PARTS =
      Map.of("Content-Type", "multipart/form-data; boundary=b");
  private static final String HOSTILE_PART =
      "--b\r\nContent-Disposition: form-data; name=\"a\"; filename*=x\n"
          + WORD
          + "''y\r\n\r\n1\r\n--b--\r\n";

  @LocalServerPort private int port;

  static Stream<Arguments> requests() {
    Map<String, String> json = Map.of("Content-Type", "application/json");
    return Stream.of(
        arguments("query name", "GET", HEALTH + "?%0a" + WORD + "=%zz", Map.of(), null, 200),
        arguments("query value", "GET", HEALTH + "?a=%0a" + WORD + "%ff", Map.of(), null, 200),
        arguments("part on the health address", "GET", HEALTH, PARTS, HOSTILE_PART, 413),
        arguments("part on a refused path", "POST", "/mcp;x=1", PARTS, HOSTILE_PART, 400),
        arguments("part on another refused path", "POST", "//mcp", PARTS, HOSTILE_PART, 400),
        arguments("part with a refused method", "TRACE", "/mcp", PARTS, HOSTILE_PART, 405),
        arguments("word of a body", "GET", HEALTH, json, "\u202e" + WORD, 413),
        arguments("type", "GET", HEALTH, Map.of("Content-Type", "x " + WORD), null, 415),
        arguments("host", "GET", HEALTH, Map.of("Host", "a\u0085" + WORD), null, 400),
        arguments("cookie", "GET", HEALTH, Map.of("Cookie", "a \u0085" + WORD), null, 200),
        arguments(
            "bearer value with a stray character",
            "POST",
            "/mcp",
            Map.of("Authorization", "Bearer " + WORD + "\r"),
            "{}",
            400));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void theTextOfTheSenderIsNotWritten(
      String place,
      String method,
      String target,
      Map<String, String> headers,
      String body,
      int status,
      CapturedOutput output) {
    assertThat(new McpTestClient(port).raw(method, target, headers, body).status())
        .isEqualTo(status);
    assertThat(output.getAll()).doesNotContain(WORD);
  }

  /** Without the level of the library one request could fill the log, with a line for each icon. */
  @Test
  void aClientWithManyBrokenIconsWritesNoLine(CapturedOutput output) {
    McpTestClient client = new McpTestClient(port);
    String token = TestEnvironment.issuer().mint("sender-icons");
    assertThat(client.listTools(token).status()).isEqualTo(200);
    String before = output.getAll();

    ObjectNode request = McpTestClient.request("tools/list", null);
    ArrayNode icons =
        ((ObjectNode) request.at("/params/_meta/io.modelcontextprotocol~1clientInfo"))
            .putArray("icons");
    IntStream.range(0, 100).forEach(i -> icons.addObject());
    assertThat(
            client
                .send("POST", "/mcp", McpTestClient.headers(request, token), request.toString())
                .status())
        .isEqualTo(200);
    assertThat(output.getAll()).isEqualTo(before);
  }

  /**
   * Without the level of the web server each request with more than ten languages writes a line.
   */
  @Test
  void aRequestWithManyLanguagesWritesNoLine(CapturedOutput output) {
    Map<String, String> languages =
        Map.of("Accept-Language", "ko,en,ja,zh,de,fr,es,it,pt,ru,nl,pl");
    assertThat(new McpTestClient(port).raw("POST", "/mcp", languages, null).status())
        .isEqualTo(401);
    assertThat(output.getAll()).doesNotContain("number of locales");
  }

  /**
   * The web server writes many of its lines only once, and another test can have used that one up.
   * So the levels are looked at as well. A class that a later library names in another way stops
   * the build of this test. The client of the runtime has a name of its own, not one of a class.
   */
  @Test
  void theLoggersThatSayTooMuchAreTurnedDown() {
    assertLevel(Level.WARN, Http11Processor.class, Cookie.class, Parameters.class, Request.class);
    assertLevel(
        Level.ERROR,
        DefaultHandlerExceptionResolver.class,
        McpSchema.class,
        HmacRequestStateCodec.class);
    assertThat(levelOf("jdk.httpclient.HttpClient")).isEqualTo(Level.OFF);
  }

  private static void assertLevel(Level level, Class<?>... types) {
    for (Class<?> type : types) {
      assertThat(levelOf(type.getName())).as(type.getName()).isEqualTo(level);
    }
  }

  private static Level levelOf(String logger) {
    return ((Logger) LoggerFactory.getLogger(logger)).getLevel();
  }
}
