package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.node.ObjectNode;

/**
 * A header that mirrors a part of the body counts only when it is there once. Something in front of
 * this server may read another line than this server, and would then let a call pass that it takes
 * for another one. In every test the first of the lines is the one that fits.
 */
@StudioMcpHttpTest
class RepeatedHeaderHttpTest {

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  @ParameterizedTest
  @ValueSource(strings = {"MCP-Protocol-Version", "Mcp-Method", "Mcp-Name"})
  void aCurrentCallIsRefusedAndNothingIsAsked(String header) {
    String subject = "repeated-current-" + header;
    ObjectNode call = callOfGetAccess();
    RawReply refused =
        refusedAfterTheSameCallWasServed(subject, header, call, currentHeaders(subject, call));
    assertThat(refused.json().path("error").path("code").asInt()).isEqualTo(-32020);
    assertThat(refused.json().path("id").asLong()).isEqualTo(call.path("id").asLong());
  }

  @ParameterizedTest
  @ValueSource(strings = {"MCP-Protocol-Version", "Mcp-Method", "Mcp-Name"})
  void aCallOfAnOlderClientIsRefusedAndNothingIsAsked(String header) {
    String subject = "repeated-older-" + header;
    ObjectNode call = callOfGetAccess();
    ((ObjectNode) call.path("params")).remove("_meta");
    Map<String, String> headers = currentHeaders(subject, call);
    headers.put("MCP-Protocol-Version", "2025-06-18");
    headers.remove("Mcp-Method");
    headers.remove("Mcp-Name");
    refusedAfterTheSameCallWasServed(subject, header, call, headers);
  }

  private static ObjectNode callOfGetAccess() {
    ObjectNode params = McpTestClient.JSON.createObjectNode().put("name", "fluxgate_get_access");
    params.putObject("arguments");
    return McpTestClient.request("tools/call", params);
  }

  private Map<String, String> currentHeaders(String subject, ObjectNode call) {
    return McpTestClient.headers(call, issuer.mint(subject));
  }

  /** Sends the call as it is, which must work, and then with two more lines of the header. */
  private RawReply refusedAfterTheSameCallWasServed(
      String subject, String header, ObjectNode call, Map<String, String> headers) {
    adminApi.subject(subject).serve("me.user");
    RawReply served = client.raw("POST", "/mcp", headers, call.toString());
    assertThat(served.status()).isEqualTo(200);
    assertThat(served.json().path("result").path("isError").asBoolean()).isFalse();
    int asked = adminApi.requestsOf(subject).size();

    Map<String, String> repeated = new LinkedHashMap<>(headers);
    repeated.putIfAbsent(header, McpTestClient.headers(call, null).get(header));
    repeated.put(header.toLowerCase(Locale.ROOT), "other");
    repeated.put(header.toUpperCase(Locale.ROOT), "another");
    RawReply refused = client.raw("POST", "/mcp", repeated, call.toString());
    assertThat(refused.status()).isEqualTo(400);
    assertThat(adminApi.requestsOf(subject)).hasSize(asked);
    return refused;
  }
}
