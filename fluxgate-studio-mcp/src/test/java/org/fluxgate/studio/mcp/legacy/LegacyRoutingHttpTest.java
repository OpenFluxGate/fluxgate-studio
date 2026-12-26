package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.node.ObjectNode;

/**
 * Which of the two transports on the endpoint answers a request, and with which status. The table
 * holds every kind of method header next to every kind of version header, each time with a body
 * that fits the headers and with one that differs from them.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class LegacyRoutingHttpTest {

  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
  private static final String ANY_OLDER = "older";
  private static final List<String> OLDER = List.of("2025-03-26", "2025-06-18", "2025-11-25");

  @LocalServerPort private int port;

  @Autowired
  @Qualifier("legacyServerRouterFunction")
  private RouterFunction<ServerResponse> olderRoute;

  private final StubIssuer issuer = TestEnvironment.issuer();

  @ParameterizedTest(name = "{0}, {1}, with {2} {3}")
  @CsvSource(
      delimiter = '|',
      nullValues = "none",
      textBlock =
          """
          # Mcp-Method | version header | method in the body | version in the body | transport | status | error code
          none         | none           | initialize         | none                | older     | 200    | none
          none         | none           | tools/call         | none                | older     | 200    | none
          none         | none           | tools/call         | 2026-07-28          | older     | 400    | -32020
          none         | older          | initialize         | none                | older     | 200    | none
          none         | older          | tools/call         | none                | older     | 200    | none
          none         | older          | tools/call         | 2026-07-28          | older     | 400    | -32020
          none         | 2026-07-28     | initialize         | none                | current   | 400    | -32020
          none         | 2026-07-28     | tools/call         | 2026-07-28          | current   | 400    | -32020
          none         | 2026-07-28     | tools/call         | none                | current   | 400    | -32020
          none         | 2099-01-01     | initialize         | none                | older     | 200    | none
          none         | 2099-01-01     | tools/call         | 2099-01-01          | older     | 400    | -32022
          none         | 2099-01-01     | tools/call         | none                | older     | 400    | -32600
          none         | garbage        | initialize         | none                | older     | 200    | none
          none         | garbage        | tools/call         | garbage             | older     | 400    | -32022
          none         | garbage        | tools/call         | none                | older     | 400    | -32600
          initialize   | none           | initialize         | none                | older     | 200    | none
          initialize   | none           | tools/call         | none                | older     | 400    | -32020
          initialize   | none           | initialize         | 2026-07-28          | older     | 400    | -32020
          initialize   | older          | initialize         | none                | older     | 200    | none
          initialize   | older          | tools/call         | none                | older     | 400    | -32020
          initialize   | older          | initialize         | 2026-07-28          | older     | 400    | -32020
          initialize   | 2026-07-28     | initialize         | none                | current   | 400    | -32022
          initialize   | 2026-07-28     | tools/call         | none                | current   | 400    | -32020
          initialize   | 2099-01-01     | initialize         | none                | current   | 400    | -32022
          initialize   | 2099-01-01     | tools/call         | none                | current   | 400    | -32020
          initialize   | garbage        | initialize         | none                | current   | 400    | -32022
          initialize   | garbage        | tools/call         | none                | current   | 400    | -32020
          tools/list   | none           | tools/list         | none                | current   | 400    | -32602
          tools/list   | none           | tools/call         | none                | current   | 400    | -32020
          tools/list   | older          | tools/list         | none                | older     | 200    | none
          tools/list   | older          | tools/call         | none                | older     | 400    | -32020
          tools/list   | older          | tools/list         | 2026-07-28          | older     | 400    | -32020
          tools/list   | 2026-07-28     | tools/list         | 2026-07-28          | current   | 200    | none
          tools/list   | 2026-07-28     | tools/call         | 2026-07-28          | current   | 400    | -32020
          tools/list   | 2099-01-01     | tools/list         | 2099-01-01          | current   | 400    | -32022
          tools/list   | 2099-01-01     | tools/call         | 2099-01-01          | current   | 400    | -32020
          tools/list   | garbage        | tools/list         | garbage             | current   | 400    | -32022
          tools/list   | garbage        | tools/call         | garbage             | current   | 400    | -32020
          tools/call   | none           | tools/call         | none                | current   | 400    | -32602
          tools/call   | none           | tools/list         | none                | current   | 400    | -32020
          tools/call   | older          | tools/call         | none                | older     | 200    | none
          tools/call   | older          | tools/list         | none                | older     | 400    | -32020
          tools/call   | older          | tools/call         | 2026-07-28          | older     | 400    | -32020
          tools/call   | older          | tools/call         | 2099-01-01          | older     | 400    | -32022
          tools/call   | 2026-07-28     | tools/call         | 2026-07-28          | current   | 200    | none
          tools/call   | 2026-07-28     | tools/list         | 2026-07-28          | current   | 400    | -32020
          tools/call   | 2099-01-01     | tools/call         | 2099-01-01          | current   | 400    | -32022
          tools/call   | 2099-01-01     | tools/list         | 2099-01-01          | current   | 400    | -32020
          tools/call   | garbage        | tools/call         | garbage             | current   | 400    | -32022
          tools/call   | garbage        | tools/list         | garbage             | current   | 400    | -32020
          """)
  void theHeadersDecideWhoAnswersAndTheBodyHasToFitThem(
      String methodHeader,
      String versionHeader,
      String bodyMethod,
      String bodyVersion,
      String transport,
      int status,
      Integer errorCode) {
    String token = issuer.mint("legacy-routing");
    List<String> versions =
        ANY_OLDER.equals(versionHeader) ? OLDER : Collections.singletonList(versionHeader);
    for (String version : versions) {
      Map<String, String> headers = LegacyTestClient.headers(token, version);
      if (methodHeader != null) {
        headers.put("Mcp-Method", methodHeader);
      }
      if ("tools/call".equals(methodHeader)) {
        headers.put("Mcp-Name", PROBE);
      }
      int bodyCalls = ProbeToolConfiguration.calls();
      String request = body(bodyMethod, bodyVersion).toString();

      Reply reply = new LegacyTestClient(port).post(headers, request);

      String seen = "version header " + version + ", answer " + reply.body();
      assertThat(takenByTheOlderTransport(headers)).as(seen).isEqualTo("older".equals(transport));
      assertThat(reply.status()).as(seen).isEqualTo(status);
      assertThat(reply.json().has("result")).as(seen).isEqualTo(errorCode == null);
      assertThat(reply.error().path("code").asInt(0))
          .as(seen)
          .isEqualTo(errorCode == null ? 0 : errorCode);
      assertThat(ProbeToolConfiguration.calls() - bodyCalls)
          .as("runs of the tool, " + seen)
          .isEqualTo(errorCode == null && "tools/call".equals(bodyMethod) ? 1 : 0);
    }
  }

  @Test
  void aSessionThatMirrorsItsMethodsIntoHeadersRunsInEveryOlderRevision(CapturedOutput output) {
    String subject = "legacy-routing-mirrored";
    String token = issuer.mint(subject);
    LegacyTestClient client = new LegacyTestClient(port);
    for (String revision : OLDER) {
      Reply opened =
          client.post(
              mirrored(token, null, "initialize"),
              LegacyTestClient.initializeRequest(revision).toString());
      assertThat(opened.result().path("protocolVersion").asString()).isEqualTo(revision);

      Reply noted =
          client.post(
              mirrored(token, revision, "notifications/initialized"),
              LegacyTestClient.notification("notifications/initialized").toString());
      assertThat(noted.status()).as(revision).isEqualTo(202);

      Reply listed =
          client.post(
              mirrored(token, revision, "tools/list"),
              LegacyTestClient.request("tools/list", null).toString());
      assertThat(listed.result().path("tools").size()).as(revision).isPositive();

      Map<String, String> headers = mirrored(token, revision, "tools/call");
      headers.put("Mcp-Name", PROBE);
      Reply called = client.post(headers, body("tools/call", null).toString());
      assertThat(called.structured().path("marker").asString()).as(revision).isEqualTo("routing");
    }
    assertThat(
            output
                .getAll()
                .lines()
                .filter(line -> line.contains(" subject=\"" + subject + "\" "))
                .filter(line -> line.contains(" generation=legacy outcome=ok ")))
        .hasSize(OLDER.size());
  }

  @Test
  void aCallWithARepeatedHeaderIsRefusedAndRunsNothing() {
    String token = issuer.mint("legacy-routing-repeated");
    int bodyCalls = ProbeToolConfiguration.calls();
    for (String repeated : List.of("mcp-method", "mcp-name")) {
      Map<String, String> headers = mirrored(token, "2025-06-18", "tools/call");
      headers.put("Mcp-Name", PROBE);
      headers.put(repeated, "tools/list");

      RawReply reply =
          new McpTestClient(port).raw("POST", "/mcp", headers, body("tools/call", null).toString());

      assertThat(reply.status()).as(repeated).isEqualTo(400);
      assertThat(reply.json().path("error").path("code").asInt()).as(repeated).isEqualTo(-32020);
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
  }

  @Test
  void aLaterClientGetsTheSameAnswerFromBothTransports() {
    String token = issuer.mint("legacy-routing-later");
    LegacyTestClient client = new LegacyTestClient(port);
    String request = body("tools/list", "2027-01-01").toString();

    Reply older = client.post(LegacyTestClient.headers(token, "2027-01-01"), request);
    Reply current = client.post(mirrored(token, "2027-01-01", "tools/list"), request);

    LegacyTestClient.assertJsonAnswer(older, 400);
    assertThat(older.error().path("data").toString())
        .isEqualTo("{\"supported\":[\"2026-07-28\"],\"requested\":\"2027-01-01\"}");
    assertThat(older.json()).isEqualTo(current.json());
  }

  private static Map<String, String> mirrored(String token, String revision, String method) {
    Map<String, String> headers = LegacyTestClient.headers(token, revision);
    headers.put("Mcp-Method", method);
    return headers;
  }

  // The route in front takes what belongs to the older transport. The rest is for the other one.
  private boolean takenByTheOlderTransport(Map<String, String> headers) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
    headers.forEach(request::addHeader);
    ServletRequestPathUtils.parseAndCache(request);
    return olderRoute
        .route(ServerRequest.create(request, List.of(new ByteArrayHttpMessageConverter())))
        .isPresent();
  }

  // A version in the body stands in the request metadata, as a client of a new revision puts it.
  private static ObjectNode body(String method, String version) {
    ObjectNode params = LegacyTestClient.JSON.createObjectNode();
    if ("initialize".equals(method)) {
      params.put("protocolVersion", "2025-06-18");
    }
    if ("tools/call".equals(method)) {
      params.put("name", PROBE).putObject("arguments").put("marker", "routing");
    }
    if (version == null) {
      return LegacyTestClient.request(method, params);
    }
    ObjectNode request = McpTestClient.request(method, params);
    ((ObjectNode) request.path("params").path("_meta"))
        .put("io.modelcontextprotocol/protocolVersion", version);
    return request;
  }
}
