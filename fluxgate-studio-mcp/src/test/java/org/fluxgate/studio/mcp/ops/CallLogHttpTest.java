package org.fluxgate.studio.mcp.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.TestToolsConfiguration;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.node.ObjectNode;

/**
 * The call log as an operator reads it, at the default log levels. Every tool call writes one line
 * of pairs, and no line holds a token, the client secret, a whole long argument value or anything
 * of an answer of the Admin API.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class CallLogHttpTest {

  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
  private static final String NUMBERS = " durationMs=\\d+ resultBytes=\\d+ ";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  // The lines of the call log for one subject, each one cut down to the pairs.
  private static List<String> callLines(CapturedOutput output, String subject) {
    List<String> lines = new ArrayList<>();
    output
        .getAll()
        .lines()
        .filter(line -> line.contains(" subject=\"" + subject + "\" "))
        .forEach(
            line -> {
              assertThat(line)
                  .as("level and logger of a call log line")
                  .contains(" INFO ", "ToolCallLog");
              lines.add(line.substring(line.indexOf("tool=")));
            });
    return lines;
  }

  @Test
  void everyToolCallWritesOneLineOfPairs(CapturedOutput output) {
    String subject = "calllog-ok";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    Reply probe = client.callTool(token, PROBE, Map.of("marker", "short"));
    Reply access = client.callTool(token, ToolNames.GET_ACCESS, Map.of());
    assertThat(client.listTools(token).status()).isEqualTo(200);
    assertThat(client.discover(token).status()).isEqualTo(200);

    List<String> lines = callLines(output, subject);
    assertThat(lines).as("one line per tool call, none for listing or discovery").hasSize(2);
    assertThat(lines.get(0))
        .matches(
            "tool=platform_probe subject=\"calllog-ok\" client=\"test-client\" generation=modern"
                + " outcome=ok"
                + NUMBERS
                + "arguments=\\{marker=\"short\"\\}");
    assertThat(lines.get(0))
        .contains(" resultBytes=" + probe.text().getBytes(StandardCharsets.UTF_8).length + " ");
    assertThat(lines.get(1))
        .matches(
            "tool=fluxgate_get_access subject=\"calllog-ok\" client=\"test-client\""
                + " generation=modern outcome=ok upstreamStatus=200"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(1))
        .contains(" resultBytes=" + access.text().getBytes(StandardCharsets.UTF_8).length + " ");
  }

  @Test
  void theNumbersOfALineAreMillisecondsAndBytes(CapturedOutput output) {
    String subject = "calllog-numbers";
    String token = issuer.mint(subject);
    Map<String, Object> arguments = Map.of("marker", "\ud55c\uae00", "maxDelayMs", 60);

    long started = System.nanoTime();
    Reply reply = client.callTool(token, PROBE, arguments);
    long elapsedMillis = (System.nanoTime() - started) / 1_000_000 + 1;

    Matcher numbers =
        Pattern.compile(" durationMs=(\\d+) resultBytes=(\\d+) ")
            .matcher(callLines(output, subject).get(0));
    assertThat(numbers.find()).isTrue();
    assertThat(Long.parseLong(numbers.group(1))).isBetween(0L, elapsedMillis);
    int bytes = reply.text().getBytes(StandardCharsets.UTF_8).length;
    assertThat(bytes)
        .as("the result holds letters of three bytes")
        .isGreaterThan(reply.text().length());
    assertThat(Integer.parseInt(numbers.group(2))).isEqualTo(bytes);
  }

  /** Whatever else is no object is refused by the library before a tool can run. */
  @Test
  void theLibraryTakesABlankTextForNoArguments(CapturedOutput output) {
    String subject = "calllog-blank-arguments";
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", PROBE);
    params.put("arguments", " ");

    Reply reply = client.modern(issuer.mint(subject), "tools/call", params, Map.of());

    assertThat(reply.structured().path("subject").asString()).isEqualTo(subject);
    assertThat(callLines(output, subject)).singleElement().asString().endsWith("arguments={}");
  }

  @Test
  void theOutcomeIsTheErrorCodeAndTheUpstreamStatusIsThereWhenACallWasMade(CapturedOutput output) {
    String subject = "calllog-errors";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);
    String access = ToolNames.GET_ACCESS;

    client.callTool(
        token, TestToolsConfiguration.ARGUMENTS_TOOL, Map.of("needed", "x", "count", 500));
    script.serveFor("GET", "/api/me", "outage.mongo-stopped.me.user");
    client.callTool(token, access, Map.of());
    script.serveFor("GET", "/api/me", "menu-gate.2-rules-off.rules.user");
    client.callTool(token, access, Map.of());
    script.fault(Fault.status(200, "application/json", "[]"));
    client.callTool(token, access, Map.of());
    script.fault(Fault.reset());
    client.callTool(token, access, Map.of());
    client.callTool(token, TestToolsConfiguration.FAIL_TOOL, Map.of("kind", "runtime"));
    client.callTool(token, TestToolsConfiguration.FAIL_TOOL, Map.of("kind", "tool_failure"));

    List<String> lines = callLines(output, subject);
    assertThat(lines).hasSize(7);
    String head = " subject=\"calllog-errors\" client=\"test-client\" generation=modern outcome=";
    assertThat(lines.get(0))
        .matches(
            "tool=test_arguments"
                + head
                + "invalid_argument"
                + NUMBERS
                + "arguments=\\{count=500, needed=\"x\"\\}");
    assertThat(lines.get(1))
        .matches(
            "tool=fluxgate_get_access"
                + head
                + "backend_unavailable upstreamStatus=503"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(2))
        .matches(
            "tool=fluxgate_get_access"
                + head
                + "access_denied upstreamStatus=403"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(3))
        .matches(
            "tool=fluxgate_get_access"
                + head
                + "backend_error upstreamStatus=200"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(4))
        .matches(
            "tool=fluxgate_get_access"
                + head
                + "backend_unavailable"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(5))
        .matches(
            "tool=test_fail"
                + head
                + "backend_error"
                + NUMBERS
                + "arguments=\\{kind=\"runtime\"\\}");
    assertThat(lines.get(6))
        .matches(
            "tool=test_fail"
                + head
                + "not_found"
                + NUMBERS
                + "arguments=\\{kind=\"tool_failure\"\\}");
  }

  @Test
  void noTokenNoSecretNoLongValueAndNoUpstreamBodyIsWritten(CapturedOutput output) {
    String subject = "calllog-secrecy";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject).serve("me.user");
    String tail = "TAIL-OF-A-LONG-VALUE-7731";

    client.callTool(token, PROBE, Map.of("marker", "A".repeat(70) + tail));
    client.callTool(token, PROBE, Map.of("marker", "first\nsecond outcome=ok \"tool\"=forged"));
    client.callTool(token, PROBE, Map.of("marker", token));
    client.callTool(token, PROBE, Map.of("marker", List.of("in", "a", "list")));
    Map<String, Object> odd = new HashMap<>();
    odd.put("bad\u202ename=1 outcome=ok", Map.of("nested", "value-inside-an-object-5512"));
    odd.put("marker", "x");
    client.callTool(token, PROBE, odd);
    client.callTool(token, ToolNames.GET_ACCESS, Map.of());
    script.fault(Fault.garbage());
    client.callTool(token, ToolNames.GET_ACCESS, Map.of());
    script.fault(
        Fault.status(
            400, "application/json", "{\"status\":400,\"message\":\"rejected-text-6621\"}"));
    client.callTool(token, ToolNames.GET_ACCESS, Map.of());

    List<String> lines = callLines(output, subject);
    assertThat(lines).as("a line break inside a value does not start a new line").hasSize(8);
    assertThat(lines.get(0)).endsWith("arguments={marker=\"" + "A".repeat(64) + "\u2026\"}");
    assertThat(lines.get(1))
        .as("a value with a line break is refused, and its line shows it on one line")
        .contains(" outcome=invalid_argument durationMs=")
        .endsWith(
            "arguments={marker=\"first second outcome\\u003dok \\u0022tool\\u0022\\u003dforged\"}");
    assertThat(lines.get(2))
        .contains(" outcome=ok durationMs=", "arguments={marker=\"")
        .endsWith("\u2026\"}");
    assertThat(lines.get(3))
        .contains(" outcome=invalid_argument durationMs=")
        .endsWith("arguments={marker=array}");
    assertThat(lines.get(4))
        .contains(" outcome=invalid_argument durationMs=")
        .endsWith("arguments={marker=\"x\", unknown=1}");
    assertThat(lines.get(5)).contains(" outcome=ok upstreamStatus=200 durationMs=");
    assertThat(lines.get(6)).contains(" outcome=backend_error upstreamStatus=200 durationMs=");
    assertThat(lines.get(7)).contains(" outcome=invalid_argument upstreamStatus=400 durationMs=");

    String written = output.getAll();
    assertThat(written)
        .doesNotContain(
            tail,
            "value-inside-an-object-5512",
            "rejected-text-6621",
            StubAdminApi.BODY_MARKER,
            "Normal User",
            "username");

    List<String> secrets = new ArrayList<>();
    secrets.addAll(issuer.mintedTokens());
    secrets.addAll(issuer.issuedTokens());
    secrets.add(issuer.clientSecret());
    assertThat(secrets).hasSizeGreaterThan(2);
    long leaks = secrets.stream().filter(written::contains).count();
    assertThat(leaks).as("tokens and secrets found in the captured output").isZero();
    long signatures =
        secrets.stream()
            .filter(value -> value.chars().filter(c -> c == '.').count() == 2)
            .map(value -> value.substring(value.lastIndexOf('.') + 1))
            .filter(signature -> signature.length() > 40)
            .filter(written::contains)
            .count();
    assertThat(signatures).as("token signatures found in the captured output").isZero();
  }
}
