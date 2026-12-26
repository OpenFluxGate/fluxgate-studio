package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The result size limit against the captured page of rules. No captured page is larger than the
 * limit of the other test applications, so the application of this class has a small limit of its
 * own. The page then loses rules from its end, and what is left is the start of the whole page.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.limits.max-result-bytes=2048")
class ListRulesTruncationHttpTest {

  private static final String TOOL = ToolNames.LIST_RULES;
  private static final int LIMIT = 2048;

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  // The whole page as the golden file of the application with the usual limit holds it.
  private static JsonNode wholePage(String goldenName) {
    String file = "/golden/" + goldenName + ".json";
    try (InputStream in = ListRulesTruncationHttpTest.class.getResourceAsStream(file)) {
      assertThat(in).as("golden file %s", goldenName).isNotNull();
      return McpTestClient.JSON.readTree(in.readAllBytes());
    } catch (IOException e) {
      throw new IllegalStateException("The golden file " + goldenName + " cannot be read", e);
    }
  }

  private void assertCutPage(
      String subject, String arguments, String goldenName, String wholeName, int kept) {
    assertThat(properties.limits().maxResultBytes()).isEqualTo(LIMIT);
    adminApi.subject(subject).serve("rules.page0-size25.user");
    String token = issuer.mint(subject);

    Reply reply = RuleToolTesting.call(client, token, TOOL, arguments);

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches(goldenName, payload);
    int textBytes = reply.text().getBytes(StandardCharsets.UTF_8).length;
    assertThat(textBytes).isLessThanOrEqualTo(LIMIT);
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(payload.path("page").asLong()).isZero();
    assertThat(payload.path("size").asLong()).isEqualTo(25);
    assertThat(payload.path("totalRules").asLong()).isEqualTo(9);

    JsonNode whole = wholePage(wholeName).path("rules");
    JsonNode rules = payload.path("rules");
    assertThat(whole).hasSize(9);
    assertThat(rules).hasSize(kept);
    for (int i = 0; i < kept; i++) {
      assertThat(rules.path(i)).as("rule %s of the cut page", i).isEqualTo(whole.path(i));
    }
    int nextBytes = whole.path(kept).toString().getBytes(StandardCharsets.UTF_8).length;
    assertThat(LIMIT - textBytes)
        .as("the next rule of %s bytes and its comma would not fit", nextBytes)
        .isLessThan(nextBytes + 1);
    assertThat(adminApi.requestsOf(subject)).hasSize(1);
    assertThat(adminApi.requestsOf(subject).get(0).rawQuery()).isEqualTo("page=0&size=25");
  }

  @Test
  void aPageAboveTheLimitLosesRulesFromItsEnd() {
    assertCutPage(
        "list-rules-cut", "{}", "fluxgate_list_rules.truncated", "fluxgate_list_rules.default", 5);
  }

  @Test
  void withAttributesFewerRulesFit() {
    assertCutPage(
        "list-rules-cut-attributes",
        "{\"includeAttributes\":true}",
        "fluxgate_list_rules.truncated-attributes",
        "fluxgate_list_rules.attributes",
        4);
  }

  @Test
  void aPageBelowTheLimitIsNotMarkedAsTruncated() {
    String subject = "list-rules-not-cut";
    adminApi.subject(subject).serve("rules.size-1.user", "rules.page-beyond.user");
    String token = issuer.mint(subject);

    JsonNode one =
        ToolAssertions.assertSuccess(
            client, token, TOOL, RuleToolTesting.call(client, token, TOOL, "{\"size\":1}"));
    Golden.assertMatches("fluxgate_list_rules.size-1", one);
    assertThat(one.path("meta").path("truncated").asBoolean())
        .as("eight more rules on later pages are no truncation")
        .isFalse();

    JsonNode beyond =
        ToolAssertions.assertSuccess(
            client,
            token,
            TOOL,
            RuleToolTesting.call(client, token, TOOL, "{\"page\":99,\"size\":2}"));
    Golden.assertMatches("fluxgate_list_rules.page-beyond", beyond);
  }
}
