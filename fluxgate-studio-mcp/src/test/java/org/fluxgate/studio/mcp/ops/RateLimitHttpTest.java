package org.fluxgate.studio.mcp.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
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
 * The limit of tool calls per minute through real HTTP. The application of this class allows three
 * calls per minute, so every test reaches the limit quickly. Every test uses subjects of its own,
 * because the count of a subject lasts for a minute.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.limits.calls-per-minute=3")
@ExtendWith(OutputCaptureExtension.class)
class RateLimitHttpTest {

  private static final int LIMIT = 3;
  private static final String SENTENCE =
      "The limit of tool calls per minute is reached. Wait for the number of seconds given in"
          + " retryAfterSeconds and try again.";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private Reply probe(String token) {
    return client.callTool(token, ProbeToolConfiguration.PROBE_TOOL, Map.of("marker", "limit"));
  }

  private void useUp(String token) {
    for (int i = 0; i < LIMIT; i++) {
      Reply reply = probe(token);
      assertThat(reply.status()).isEqualTo(200);
      assertThat(reply.toolError()).as("call %s is inside the limit", i + 1).isFalse();
    }
  }

  private static void assertLimited(Reply reply) {
    JsonNode error = ToolAssertions.assertToolError(reply, "rate_limited");
    assertThat(error.path("message").asString()).isEqualTo(SENTENCE);
    assertThat(error.path("retryAfterSeconds").isIntegralNumber()).isTrue();
    assertThat(error.path("retryAfterSeconds").asInt()).isBetween(1, 60);
    assertThat(error.has("argument")).isFalse();
    ToolAssertions.assertNoLeak(reply);
  }

  @Test
  void theCallAfterTheLastAllowedOneIsRefusedForThatSubjectOnly(CapturedOutput output) {
    String first = issuer.mint("limit-first");
    String second = issuer.mint("limit-second");
    int bodyCalls = ProbeToolConfiguration.calls();

    useUp(first);
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls + LIMIT);
    assertLimited(probe(first));
    assertLimited(probe(first));
    assertThat(ProbeToolConfiguration.calls())
        .as("a refused call never reaches the body of the tool")
        .isEqualTo(bodyCalls + LIMIT);

    useUp(second);
    assertLimited(probe(second));

    long refusedLines =
        output
            .getAll()
            .lines()
            .filter(line -> line.contains("subject=\"limit-first\""))
            .filter(line -> line.contains(" outcome=rate_limited "))
            .count();
    assertThat(refusedLines).as("a refused call is written to the call log").isEqualTo(2);
  }

  @Test
  void theCountBelongsToTheSubjectAndCoversEveryToolAndEveryToken() {
    String subject = "limit-shared";
    String one = issuer.mint(subject);
    String two = issuer.mint(issuer.token(subject).authorizedParty("another-client"));
    String arguments = TestToolsConfiguration.ARGUMENTS_TOOL;

    assertThat(probe(one).toolError()).isFalse();
    assertThat(probe(two).toolError()).isFalse();
    ToolAssertions.assertToolError(client.callTool(one, arguments, Map.of()), "invalid_argument");

    assertLimited(probe(two));
    assertLimited(probe(one));
    assertLimited(client.callTool(one, arguments, Map.of()));
  }

  @Test
  void listingAndDiscoveryAreNotCounted() {
    String token = issuer.mint("limit-listing");
    for (int i = 0; i < 8; i++) {
      assertThat(client.listTools(token).status()).isEqualTo(200);
      assertThat(client.discover(token).status()).isEqualTo(200);
    }

    useUp(token);
    assertLimited(probe(token));

    Reply list = client.listTools(token);
    assertThat(list.status()).isEqualTo(200);
    assertThat(list.result().path("tools").size()).isPositive();
    assertThat(client.discover(token).status()).isEqualTo(200);
  }

  @Test
  void requestsThatFailAuthenticationAreNotCounted() {
    String subject = "limit-unauthenticated";
    for (int i = 0; i < 6; i++) {
      assertThat(probe(issuer.mint(issuer.token(subject).expiresIn(-60))).status()).isEqualTo(401);
      assertThat(probe(issuer.mint(issuer.token(subject).scope("other"))).status()).isEqualTo(403);
    }
    assertThat(probe(null).status()).isEqualTo(401);

    String token = issuer.mint(subject);
    useUp(token);
    assertLimited(probe(token));
  }

  @Test
  void aCallOfAToolThatDoesNotExistIsAProtocolErrorAndNotCounted() {
    String token = issuer.mint("limit-unknown-tool");
    for (int i = 0; i < 6; i++) {
      Reply reply = client.callTool(token, "fluxgate_no_such_tool", Map.of());
      assertThat(reply.error().path("code").asInt()).isEqualTo(-32602);
      assertThat(reply.result().isMissingNode()).isTrue();
      ToolAssertions.assertNoLeak(reply);
    }

    useUp(token);
    assertLimited(probe(token));
  }
}
