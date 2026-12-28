package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.TestToolsConfiguration;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Clients of both protocol generations at the same time, in an application that allows three tool
 * calls per minute. The calls of one subject are counted in one window whatever path they took, and
 * nothing that the transport for older revisions accepts or refuses gets a call around the limit.
 * Every test uses subjects of its own, because the count of a subject lasts for a minute.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.limits.calls-per-minute=3")
@ExtendWith(OutputCaptureExtension.class)
class LegacyMixedTrafficHttpTest {

  private static final int LIMIT = 3;
  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
  private static final String SENTENCE =
      "The limit of tool calls per minute is reached. Wait for the number of seconds given in"
          + " retryAfterSeconds and try again.";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  private Reply legacy(String token) {
    return client.callTool(token, PROBE, Map.of("marker", "limit"));
  }

  private Reply modern(String token) {
    return client.modern().callTool(token, PROBE, Map.of("marker", "limit"));
  }

  private static void assertRan(Reply reply, String name) {
    assertThat(reply.status()).as(name).isEqualTo(200);
    assertThat(reply.toolError()).as(name + " is inside the limit").isFalse();
    assertThat(reply.structured().path("marker").asString()).as(name).isEqualTo("limit");
  }

  private static void assertLimited(Reply reply) {
    JsonNode error = ToolAssertions.assertToolError(reply, "rate_limited");
    assertThat(error.path("message").asString()).isEqualTo(SENTENCE);
    assertThat(error.path("retryAfterSeconds").isIntegralNumber()).isTrue();
    assertThat(error.path("retryAfterSeconds").asInt()).isBetween(1, 60);
    assertThat(error.has("argument")).isFalse();
    ToolAssertions.assertNoLeak(reply);
  }

  private static String batchOfProbeCalls(int count) {
    StringBuilder batch = new StringBuilder("[");
    for (int i = 0; i < count; i++) {
      batch
          .append(i == 0 ? "" : ",")
          .append("{\"jsonrpc\":\"2.0\",\"id\":")
          .append(i + 1)
          .append(",\"method\":\"tools/call\",\"params\":{\"name\":\"")
          .append(PROBE)
          .append("\",\"arguments\":{\"marker\":\"limit\"}}}");
    }
    return batch.append("]").toString();
  }

  @Test
  void callsOfBothGenerationsShareTheWindowOfTheirSubject(CapturedOutput output) {
    String subject = "legacy-limit-mixed";
    String token = issuer.mint(subject);
    String other = issuer.mint("legacy-limit-mixed-other");
    int bodyCalls = ProbeToolConfiguration.calls();

    assertRan(modern(token), "first call, current revision");
    assertRan(legacy(token), "second call, older revision");
    assertRan(modern(token), "third call, current revision");
    assertLimited(legacy(token));
    assertLimited(modern(token));
    assertLimited(legacy(issuer.mint(subject)));
    assertThat(ProbeToolConfiguration.calls())
        .as("a refused call never reaches the body of the tool")
        .isEqualTo(bodyCalls + LIMIT);

    assertRan(legacy(other), "another subject on the path of the older revisions");

    List<String> lines =
        output
            .getAll()
            .lines()
            .filter(line -> line.contains(" subject=\"" + subject + "\" "))
            .map(line -> line.substring(line.indexOf(" generation="), line.indexOf(" durationMs=")))
            .toList();
    assertThat(lines)
        .as("the call log names the generation of every call, also of a refused one")
        .containsExactly(
            " generation=modern outcome=ok",
            " generation=legacy outcome=ok",
            " generation=modern outcome=ok",
            " generation=legacy outcome=rate_limited",
            " generation=modern outcome=rate_limited",
            " generation=legacy outcome=rate_limited");
  }

  @Test
  void callsOfTheOlderRevisionsUseUpTheWindowForTheCurrentRevisionToo() {
    String token = issuer.mint("legacy-limit-legacy-first");

    assertRan(legacy(token), "first call");
    ToolAssertions.assertToolError(
        client.callTool(token, TestToolsConfiguration.ARGUMENTS_TOOL, Map.of()),
        "invalid_argument");
    assertRan(legacy(token), "third call");

    assertLimited(modern(token));
    assertLimited(legacy(token));
    assertLimited(client.callTool(token, TestToolsConfiguration.ARGUMENTS_TOOL, Map.of()));
  }

  @Test
  void aBatchGetsNoCallAroundTheLimitAndUsesNothingUp() {
    String token = issuer.mint("legacy-limit-batch");
    int bodyCalls = ProbeToolConfiguration.calls();

    Reply early = client.post(token, batchOfProbeCalls(10));
    LegacyTestClient.assertRefusal(early, 400, -32600, LegacyTestClient.BATCH, null);
    assertThat(ProbeToolConfiguration.calls()).as("nothing of the batch ran").isEqualTo(bodyCalls);

    for (int i = 0; i < LIMIT; i++) {
      assertRan(legacy(token), "call " + (i + 1) + " after a refused batch");
    }
    assertLimited(legacy(token));

    Reply late = client.post(token, batchOfProbeCalls(2));
    LegacyTestClient.assertRefusal(late, 400, -32600, LegacyTestClient.BATCH, null);
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls + LIMIT);
    assertLimited(modern(token));
  }

  @Test
  void theHandshakeTheListingAndWhatIsRefusedAsAMessageAreNotCounted() {
    String token = issuer.mint("legacy-limit-not-counted");
    for (int i = 0; i < 4; i++) {
      assertThat(client.initialize(token, LegacyTestClient.REVISION).status()).isEqualTo(200);
      assertThat(client.initialized(token).status()).isEqualTo(202);
      assertThat(client.listTools(token).status()).isEqualTo(200);
      assertThat(client.ping(token).status()).isEqualTo(200);
      assertThat(
              client
                  .callTool(token, "fluxgate_no_such_tool", Map.of())
                  .error()
                  .path("code")
                  .asInt())
          .isEqualTo(-32602);
      assertThat(
              client
                  .post(
                      token,
                      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
                          + PROBE
                          + "\",\"arguments\":[]}}")
                  .error()
                  .path("code")
                  .asInt())
          .isEqualTo(-32602);
      assertThat(
              client
                  .post(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"")
                  .status())
          .isEqualTo(400);
      assertThat(
              client
                  .post(
                      LegacyTestClient.headers(token, "2099-01-01"),
                      LegacyTestClient.callRequest(PROBE, null).toString())
                  .status())
          .isEqualTo(400);
    }

    for (int i = 0; i < LIMIT; i++) {
      assertRan(legacy(token), "call " + (i + 1));
    }
    assertLimited(legacy(token));

    Reply listed = client.listTools(token);
    assertThat(listed.status()).isEqualTo(200);
    assertThat(listed.result().path("tools").size()).isPositive();
    assertThat(client.initialize(token, LegacyTestClient.REVISION).status()).isEqualTo(200);
    assertThat(client.ping(token).status()).isEqualTo(200);
  }

  @Test
  void requestsThatFailAuthenticationAreNotCounted() {
    String subject = "legacy-limit-unauthenticated";
    for (int i = 0; i < 6; i++) {
      assertThat(legacy(issuer.mint(issuer.token(subject).expiresIn(-60))).status()).isEqualTo(401);
      assertThat(legacy(issuer.mint(issuer.token(subject).scope("other"))).status()).isEqualTo(403);
    }
    assertThat(legacy(null).status()).isEqualTo(401);

    String token = issuer.mint(subject);
    for (int i = 0; i < LIMIT; i++) {
      assertRan(legacy(token), "call " + (i + 1));
    }
    assertLimited(legacy(token));
  }
}
