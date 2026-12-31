package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * A server that does not know the address of the console. It has no tool that prepares a change. A
 * Compose file that passes an empty variable on can turn it into blanks.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.changes.console-url=\\u0020\\u0020")
class NoPreparedChangesHttpTest {

  private static final List<String> PREPARING =
      List.of(ToolNames.PREPARE_RULE_CHANGE, ToolNames.PREPARE_NEW_RULE);

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();

  @Test
  void theTwoToolsAreNeitherListedNorNamedNorCallable() {
    McpTestClient client = new McpTestClient(port);
    String subject = "no-console";
    TestEnvironment.adminApi().subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    JsonNode tools = client.listTools(token).result().path("tools");
    List<String> names = new ArrayList<>();
    tools.forEach(tool -> names.add(tool.path("name").asString()));
    assertThat(names)
        .containsAll(ToolNames.ALL.stream().filter(name -> !PREPARING.contains(name)).toList())
        .doesNotContainAnyElementsOf(PREPARING);
    assertThat(tools.toString()).doesNotContain(PREPARING);

    JsonNode access =
        ToolAssertions.assertSuccess(
            client,
            token,
            ToolNames.GET_ACCESS,
            client.callTool(token, ToolNames.GET_ACCESS, Map.of()));
    assertThat(RuleToolTesting.texts(access.path("availableTools")))
        .hasSize(ToolNames.ALL.size() - PREPARING.size())
        .doesNotContainAnyElementsOf(PREPARING);

    for (String tool : PREPARING) {
      assertThat(client.callTool(token, tool, Map.of()).error().path("code").asInt())
          .as(tool)
          .isEqualTo(-32602);
    }
  }
}
