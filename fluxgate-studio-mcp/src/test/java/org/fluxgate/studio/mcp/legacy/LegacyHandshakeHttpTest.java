package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.InitializeResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.context.CallContextExtractor;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ModelTexts;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.TestToolsConfiguration;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The handshake of the older protocol revisions on the shared path, with raw HTTP and with the
 * client of the protocol library for these revisions. Every answer is pinned with its status, its
 * content type and the absence of a session.
 */
@StudioMcpHttpTest
class LegacyHandshakeHttpTest {

  private static final String CAPABILITIES = "{\"tools\":{\"listChanged\":false}}";

  @LocalServerPort private int port;

  @Autowired private McpServerProperties serverProperties;

  @Autowired private ApplicationContext context;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  // The result of a handshake as this server must give it for the negotiated revision.
  private ObjectNode expectedHandshake(String revision) {
    ObjectNode result = LegacyTestClient.JSON.createObjectNode();
    result.put("protocolVersion", revision);
    result.set("capabilities", LegacyTestClient.JSON.readTree(CAPABILITIES));
    ObjectNode server = result.putObject("serverInfo");
    server.put("name", serverProperties.getName());
    server.put("version", serverProperties.getVersion());
    result.put("instructions", serverProperties.getInstructions());
    return result;
  }

  @Test
  void theRawHandshakeOfAnOlderClientIsAnsweredStepByStep() {
    String subject = "legacy-handshake-raw";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    Map<String, String> first = new LinkedHashMap<>();
    first.put("Accept", "text/event-stream, application/json");
    first.put("Content-Type", "application/json");
    first.put("Authorization", "Bearer " + token);
    Map<String, String> later = new LinkedHashMap<>(first);
    later.put("MCP-Protocol-Version", "2025-06-18");

    ObjectNode initialize = LegacyTestClient.initializeRequest("2025-06-18");
    Reply opened = client.post(first, initialize.toString());
    LegacyTestClient.assertJsonAnswer(opened, 200);
    assertThat(opened.json().propertyNames()).containsExactly("jsonrpc", "id", "result");
    assertThat(opened.json().path("jsonrpc").asString()).isEqualTo("2.0");
    LegacyTestClient.assertSameId(opened, initialize);
    assertThat(opened.result()).isEqualTo(expectedHandshake("2025-06-18"));
    assertThat(opened.result().path("serverInfo").path("name").asString())
        .isEqualTo("fluxgate-studio-mcp");
    assertThat(opened.headerValues("WWW-Authenticate")).isEmpty();

    Reply ready =
        client.post(later, LegacyTestClient.notification("notifications/initialized").toString());
    assertThat(ready.status()).isEqualTo(202);
    assertThat(ready.body()).isEmpty();
    assertThat(ready.header("Content-Type")).isNull();
    LegacyTestClient.assertStateless(ready);

    ObjectNode list = LegacyTestClient.request("tools/list", null);
    Reply listed = client.post(later, list.toString());
    LegacyTestClient.assertJsonAnswer(listed, 200);
    LegacyTestClient.assertSameId(listed, list);
    assertThat(listed.result().propertyNames()).containsExactly("tools");
    List<String> names = new ArrayList<>();
    listed.result().path("tools").forEach(tool -> names.add(tool.path("name").asString()));
    assertThat(names).contains(ToolNames.GET_ACCESS, ProbeToolConfiguration.PROBE_TOOL).isSorted();

    ObjectNode call = LegacyTestClient.callRequest(ToolNames.GET_ACCESS, null);
    Reply called = client.post(later, call.toString());
    LegacyTestClient.assertSameId(called, call);
    assertThat(called.result().propertyNames())
        .containsExactly("content", "isError", "structuredContent");
    JsonNode payload = client.assertSuccess(token, ToolNames.GET_ACCESS, called);
    assertThat(payload.path("roles").path(0).asString()).isEqualTo("USER");
    assertThat(payload.path("meta").path("source").asString()).isEqualTo("GET /api/me");

    ObjectNode ping = LegacyTestClient.request("ping", null);
    Reply alive = client.post(later, ping.toString());
    LegacyTestClient.assertJsonAnswer(alive, 200);
    assertThat(alive.body())
        .isEqualTo("{\"jsonrpc\":\"2.0\",\"id\":" + ping.path("id").asLong() + ",\"result\":{}}");

    assertThat(adminApi.requestsOf(subject)).as("one call, one upstream request").hasSize(1);
    assertThat(issuer.exchangesOf(subject)).as("one token, one exchange").hasSize(1);
  }

  @Test
  void aServedRevisionIsAnsweredAsAskedAndAnyOtherWithTheNewestServedOne() {
    String token = issuer.mint("legacy-handshake-revisions");
    Map<String, String> negotiated = new LinkedHashMap<>();
    for (String asked :
        List.of(
            "2025-03-26",
            "2025-06-18",
            "2025-11-25",
            "2024-11-05",
            "2026-07-28",
            "2099-01-01",
            "2025-06-18 ",
            "not a revision",
            "")) {
      Reply reply = client.initialize(token, asked);
      LegacyTestClient.assertJsonAnswer(reply, 200);
      String answered = reply.result().path("protocolVersion").asString();
      assertThat(reply.result()).as("asked %s", asked).isEqualTo(expectedHandshake(answered));
      negotiated.put(asked, answered);
    }

    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("2025-03-26", "2025-03-26");
    expected.put("2025-06-18", "2025-06-18");
    expected.put("2025-11-25", "2025-11-25");
    expected.put("2024-11-05", "2025-11-25");
    expected.put("2026-07-28", "2025-11-25");
    expected.put("2099-01-01", "2025-11-25");
    expected.put("2025-06-18 ", "2025-11-25");
    expected.put("not a revision", "2025-11-25");
    expected.put("", "2025-11-25");
    assertThat(negotiated).containsExactlyEntriesOf(expected);
  }

  @Test
  void theServerNamesItselfAsTheServerOfTheCurrentRevisionDoes() {
    String token = issuer.mint("legacy-handshake-identity");

    JsonNode legacy = client.initialize(token, LegacyTestClient.REVISION).result();
    JsonNode modern = client.modern().discover(token).result();
    JsonNode modernServer = modern.path("_meta").path("io.modelcontextprotocol/serverInfo");

    assertThat(modernServer.propertyNames()).containsExactly("name", "version");
    assertThat(legacy.path("serverInfo")).isEqualTo(modernServer);
    assertThat(legacy.path("serverInfo").path("name").asString()).isEqualTo("fluxgate-studio-mcp");
    assertThat(legacy.path("serverInfo").path("version").asString()).isNotBlank();
    assertThat(legacy.path("instructions").asString())
        .isEqualTo(modern.path("instructions").asString())
        .isEqualTo(serverProperties.getInstructions())
        .isNotBlank();
    assertThat(legacy.path("capabilities").propertyNames())
        .as("tools and nothing else")
        .containsExactly("tools");
    assertThat(legacy.path("capabilities").path("tools").path("listChanged").asBoolean(true))
        .as("no notification about a changed list")
        .isFalse();
  }

  @Test
  void theTextsForAModelAreShortAndCallTextOfOthersData() {
    String token = issuer.mint("legacy-handshake-texts");

    ModelTexts.assertUsable(
        client
            .initialize(token, LegacyTestClient.REVISION)
            .result()
            .path("instructions")
            .asString(),
        client.listTools(token).result().path("tools"));
  }

  @Test
  void theTransportUsesTheValidatorTheExtractorAndTheMapperOfTheOtherTransport() {
    LegacyHttpTransport transport = context.getBean(LegacyHttpTransport.class);

    assertThat(context.getBeanNamesForType(LegacyHttpTransport.class))
        .containsExactly("legacyServerTransport");
    assertThat(context.getBeanNamesForType(McpStatelessSyncServer.class))
        .containsExactly("legacyServer");
    assertThat(ReflectionTestUtils.getField(transport, "headerValidator"))
        .isSameAs(context.getBean("mcpHeaderValidator"));
    assertThat(ReflectionTestUtils.getField(transport, "contextExtractor"))
        .isSameAs(context.getBean(CallContextExtractor.class));
    assertThat(ReflectionTestUtils.getField(transport, "mapper"))
        .isSameAs(context.getBean("mcpServerJsonMapper"));
    assertThat(ReflectionTestUtils.getField(transport, "maxRequestBytes"))
        .isEqualTo(properties.limits().maxRequestBytes());
    assertThat(ReflectionTestUtils.getField(transport, "handler"))
        .as("the server of the protocol library is wired to the transport")
        .isNotNull();
    assertThat(properties.legacyClients().enabled()).isTrue();
  }

  @Test
  void everyVersionHeaderOfAServedRevisionIsAcceptedAfterTheHandshake() {
    String token = issuer.mint("legacy-handshake-headers");
    for (String revision : new String[] {null, "2025-03-26", "2025-06-18", "2025-11-25"}) {
      Map<String, String> headers = LegacyTestClient.headers(token, revision);
      String name = "version header " + revision;

      Reply ready =
          client.post(
              headers, LegacyTestClient.notification("notifications/initialized").toString());
      assertThat(ready.status()).as(name).isEqualTo(202);
      assertThat(ready.body()).as(name).isEmpty();

      Reply listed = client.post(headers, LegacyTestClient.request("tools/list", null).toString());
      assertThat(listed.status()).as(name).isEqualTo(200);
      assertThat(listed.result().path("tools").size()).as(name).isPositive();

      Reply called =
          client.post(
              headers,
              LegacyTestClient.callRequest(
                      ProbeToolConfiguration.PROBE_TOOL,
                      LegacyTestClient.JSON.createObjectNode().put("marker", "header"))
                  .toString());
      assertThat(called.structured().path("subject").asString())
          .as(name)
          .isEqualTo("legacy-handshake-headers");
    }
  }

  @Test
  void otherMethodsOnTheEndpointAreNotServedAndOpenNoStream() {
    String token = issuer.mint("legacy-handshake-methods");
    for (String method : List.of("GET", "DELETE")) {
      for (String revision : new String[] {null, "2025-06-18"}) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        headers.put("Accept", "text/event-stream");
        if (revision != null) {
          headers.put("MCP-Protocol-Version", revision);
        }
        String name = method + " with version header " + revision;

        Reply reply = client.modern().send(method, "/mcp", headers, (String) null);

        assertThat(reply.status()).as(name).isEqualTo(405);
        assertThat(reply.headerValues("Allow")).as(name).containsExactly("POST");
        assertThat(reply.body()).as(name).isEmpty();
        assertThat(reply.header("Content-Type")).as(name).isNull();
        LegacyTestClient.assertStateless(reply);
      }
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void theClientLibraryOfTheOlderRevisionsShakesHandsListsAndCalls() {
    String subject = "legacy-handshake-sdk";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    HttpClientStreamableHttpTransport transport =
        HttpClientStreamableHttpTransport.builder(client.modern().baseUrl())
            .endpoint("/mcp")
            .httpRequestCustomizer(
                (builder, method, endpoint, body, context) ->
                    builder.header("Authorization", "Bearer " + token))
            .build();
    McpSyncClient sdk =
        McpClient.sync(transport)
            .clientInfo(new Implementation("studio-mcp-test-legacy-sdk", "0.0.1"))
            .requestTimeout(Duration.ofSeconds(20))
            .initializationTimeout(Duration.ofSeconds(20))
            .build();
    try {
      InitializeResult opened = sdk.initialize();
      assertThat(opened.protocolVersion()).isEqualTo("2025-11-25");
      assertThat(opened.serverInfo().name()).isEqualTo(serverProperties.getName());
      assertThat(opened.serverInfo().version()).isEqualTo(serverProperties.getVersion());
      assertThat(opened.instructions()).isEqualTo(serverProperties.getInstructions());
      assertThat(opened.capabilities().tools().listChanged()).isFalse();
      assertThat(opened.capabilities().resources()).isNull();
      assertThat(opened.capabilities().prompts()).isNull();
      assertThat(opened.capabilities().completions()).isNull();
      assertThat(opened.capabilities().logging()).isNull();

      assertThat(sdk.ping()).isNotNull();

      List<Tool> tools = sdk.listTools().tools();
      Tool access =
          tools.stream()
              .filter(tool -> tool.name().equals(ToolNames.GET_ACCESS))
              .findFirst()
              .orElseThrow();
      JsonNode listedRaw = client.definition(token, ToolNames.GET_ACCESS);
      assertThat(access.title()).isEqualTo(listedRaw.path("title").asString()).isNotBlank();
      assertThat(access.description()).isEqualTo(listedRaw.path("description").asString());
      assertThat(
              LegacyTestClient.JSON
                  .valueToTree(access.inputSchema())
                  .equals(listedRaw.path("inputSchema")))
          .as("the client library reads the strict schema that the raw list shows")
          .isTrue();
      assertThat(access.inputSchema().get("additionalProperties")).isEqualTo(false);
      assertThat(access.outputSchema()).containsKey("properties");
      assertThat(access.annotations().readOnlyHint()).isTrue();
      assertThat(access.annotations().openWorldHint()).isFalse();
      assertThat(access.annotations().destructiveHint()).isNull();
      assertThat(access.annotations().idempotentHint()).isNull();
      assertThat(access.annotations().title()).isNull();

      CallToolResult result = sdk.callTool(CallToolRequest.builder(ToolNames.GET_ACCESS).build());
      assertThat(result.isError()).isFalse();
      Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
      JsonNode seenByTheLibrary = LegacyTestClient.JSON.valueToTree(structured);
      Reply rawCall = client.callTool(token, ToolNames.GET_ACCESS, Map.of());
      assertThat(Golden.normalize(seenByTheLibrary))
          .as("the client library gets the payload that a raw call gets")
          .isEqualTo(Golden.normalize(client.assertSuccess(token, ToolNames.GET_ACCESS, rawCall)));
      assertThat(structured.get("roles")).isEqualTo(List.of("USER"));
      assertThat(result.content()).hasSize(1);
      assertThat(result.content().get(0)).isInstanceOf(TextContent.class);
      String text = ((TextContent) result.content().get(0)).text();
      assertThat(LegacyTestClient.JSON.readTree(text))
          .isEqualTo(LegacyTestClient.JSON.valueToTree(structured));

      CallToolResult refused =
          sdk.callTool(
              CallToolRequest.builder(TestToolsConfiguration.ARGUMENTS_TOOL)
                  .arguments(Map.of("needed", "x", "count", 500))
                  .build());
      assertThat(refused.isError()).isTrue();
      assertThat(refused.structuredContent()).isNull();
      assertThat(refused.content()).hasSize(1);
      JsonNode error =
          LegacyTestClient.JSON
              .readTree(((TextContent) refused.content().get(0)).text())
              .path("error");
      assertThat(error.path("code").asString()).isEqualTo("invalid_argument");
      assertThat(error.path("argument").asString()).isEqualTo("count");
      assertThat(error.path("message").asString())
          .isEqualTo("count must be an integer between 1 and 100.");
    } finally {
      sdk.closeGracefully();
    }

    assertThat(adminApi.requestsOf(subject))
        .as("one request for the call of the client library and one for the raw call")
        .hasSize(2);
    Reply after = client.listTools(token);
    ToolAssertions.assertNoLeak(after);
    assertThat(after.status()).as("the server needs no session to go on").isEqualTo(200);
  }
}
