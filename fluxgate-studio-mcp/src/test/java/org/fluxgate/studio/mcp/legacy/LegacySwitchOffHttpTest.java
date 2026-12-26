package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.node.ObjectNode;

/**
 * An application with the switch for older clients off. Nothing of the package for older revisions
 * exists, and a request of an older client reaches the transport of the current revision, whose
 * answer is pinned here with its status and its body.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.legacy-clients.enabled=false")
@ExtendWith(OutputCaptureExtension.class)
class LegacySwitchOffHttpTest {

  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;

  @LocalServerPort private int port;

  @Autowired private ApplicationContext context;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  // What the transport of the current revision answers to a request without its method header.
  private static String missingMethodHeader(ObjectNode request) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + request.path("id")
        + ",\"error\":{\"code\":-32020,\"message\":\"Missing required header: Mcp-Method\"}}";
  }

  @Test
  void nothingOfThePackageForOlderRevisionsIsActive() {
    assertThat(properties.legacyClients().enabled()).isFalse();
    assertThat(context.getBeanNamesForType(McpStatelessSyncServer.class)).isEmpty();
    assertThat(context.getBeanNamesForType(McpStatelessServerTransport.class)).isEmpty();
    assertThat(context.getBeanNamesForType(LegacyHttpTransport.class)).isEmpty();
    assertThat(context.getBeanNamesForType(LegacyServerConfiguration.class)).isEmpty();
    for (String name :
        List.of("legacyServerTransport", "legacyServer", "legacyServerRouterFunction")) {
      assertThat(context.containsBean(name)).as(name).isFalse();
    }
    String ownPackage = LegacyServerConfiguration.class.getPackageName();
    List<String> ofThePackage = new ArrayList<>();
    for (String name : context.getBeanDefinitionNames()) {
      Class<?> type = context.getType(name);
      if (type != null && type.getName().startsWith(ownPackage)) {
        ofThePackage.add(name);
      }
    }
    assertThat(ofThePackage).isEmpty();
  }

  @Test
  void aRequestOfAnOlderClientGetsTheAnswerOfTheTransportOfTheCurrentRevision(
      CapturedOutput output) {
    String subject = "legacy-off-requests";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    ObjectNode arguments = LegacyTestClient.JSON.createObjectNode().put("marker", "switched off");
    Map<String, ObjectNode> requests = new LinkedHashMap<>();
    requests.put("handshake", LegacyTestClient.initializeRequest("2025-06-18"));
    requests.put("listing", LegacyTestClient.request("tools/list", null));
    requests.put("call", LegacyTestClient.callRequest(PROBE, arguments));
    requests.put("access", LegacyTestClient.callRequest(ToolNames.GET_ACCESS, null));
    requests.put("ping", LegacyTestClient.request("ping", null));

    requests.forEach(
        (name, request) -> {
          for (String revision : new String[] {null, "2025-06-18", "2025-11-25"}) {
            Reply reply =
                client.post(LegacyTestClient.headers(token, revision), request.toString());
            assertThat(reply.status()).as(name).isEqualTo(400);
            assertThat(reply.header("Content-Type")).as(name).isEqualTo("application/json");
            assertThat(reply.body()).as(name).isEqualTo(missingMethodHeader(request));
            LegacyTestClient.assertStateless(reply);
            ToolAssertions.assertNoLeak(reply);
          }
        });

    assertThat(ProbeToolConfiguration.calls()).as("no tool ran").isEqualTo(bodyCalls);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
    assertThat(output.getAll())
        .as("no call was counted or logged")
        .doesNotContain(" subject=\"" + subject + "\" ");
  }

  @Test
  void aBodyOfTheCurrentRevisionWithoutItsHeadersGetsTheAnswerItGetsWithTheSwitchOn() {
    String token = issuer.mint("legacy-off-modern-body");
    ObjectNode params = LegacyTestClient.JSON.createObjectNode().put("name", PROBE);
    ObjectNode request = McpTestClient.request("tools/call", params);

    Reply reply = client.post(LegacyTestClient.headers(token, null), request.toString());

    LegacyTestClient.assertRefusal(
        reply, 400, -32020, LegacyTestClient.MISSING_METHOD_HEADER, request.path("id"));
    assertThat(reply.body()).isEqualTo(missingMethodHeader(request));
  }

  @Test
  void otherMethodsOnTheEndpointAreAnsweredAsWithTheSwitchOn() {
    String token = issuer.mint("legacy-off-methods");
    for (String method : List.of("GET", "DELETE")) {
      Map<String, String> headers = new LinkedHashMap<>();
      headers.put("Authorization", "Bearer " + token);
      headers.put("Accept", "text/event-stream");

      Reply reply = client.modern().send(method, "/mcp", headers, (String) null);

      assertThat(reply.status()).as(method).isEqualTo(405);
      assertThat(reply.headerValues("Allow")).as(method).containsExactly("POST");
      assertThat(reply.body()).as(method).isEmpty();
      assertThat(reply.header("Content-Type")).as(method).isNull();
      LegacyTestClient.assertStateless(reply);
    }
  }

  @Test
  void theServerOfTheCurrentRevisionWorksAsBefore() {
    String subject = "legacy-off-modern";
    String token = issuer.mint(subject);

    assertThat(client.modern().discover(token).status()).isEqualTo(200);
    Reply listed = client.modern().listTools(token);
    assertThat(listed.status()).isEqualTo(200);
    assertThat(listed.result().path("tools").size()).isPositive();
    Reply called = client.modern().callTool(token, PROBE, Map.of("marker", "modern"));
    assertThat(called.structured().path("subject").asString()).isEqualTo(subject);
  }
}
