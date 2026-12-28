package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the transport for older protocol revisions does with everything that is not a well formed
 * request of such a revision. Every case gets one clean answer, runs no tool under the wrong label
 * and leaves nothing of the request or of the inside of the server in the answer or in the log.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class LegacyProtocolEdgesHttpTest {

  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
  private static final int PARSE = -32700;
  private static final int INVALID_REQUEST = -32600;
  private static final int METHOD_NOT_FOUND = -32601;
  private static final int INVALID_PARAMS = -32602;
  private static final int HEADER_MISMATCH = -32020;
  private static final int UNSUPPORTED_REVISION = -32022;

  /** A body, the sentence of its refusal and the id that the refusal must name, if any. */
  private record Malformed(String body, int code, String sentence, String id) {}

  /** A request on the wrong path and the error code of the answer that it must get. */
  private record Misrouted(String name, Reply reply, int code) {}

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  private static String probeCall(String id, String marker) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + id
        + ",\"method\":\"tools/call\",\"params\":{\"name\":\""
        + PROBE
        + "\",\"arguments\":{\"marker\":\""
        + marker
        + "\"}}}";
  }

  private static JsonNode json(String text) {
    return text == null ? null : LegacyTestClient.JSON.readTree(text);
  }

  // The lines of the call log for one subject.
  private static List<String> callLines(CapturedOutput output, String subject) {
    return output
        .getAll()
        .lines()
        .filter(line -> line.contains(" subject=\"" + subject + "\" "))
        .toList();
  }

  @Test
  void aBatchIsRefusedAsAWholeAndNothingInsideItRuns(CapturedOutput output) {
    String subject = "legacy-edge-batch";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String access =
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + ToolNames.GET_ACCESS
            + "\"}}";

    for (String batch :
        List.of(
            "[" + probeCall("1", "one") + "," + probeCall("2", "two") + "]",
            "[" + probeCall("1", "alone") + "]",
            "[" + access + "," + probeCall("4", "after") + "]",
            "[{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}]",
            "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}},"
                + probeCall("2", "behind a handshake")
                + "]",
            "[" + probeCall("1", "x") + ",{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}]",
            "[[" + probeCall("1", "nested") + "]]",
            "[]")) {
      Reply reply = client.post(token, batch);
      LegacyTestClient.assertRefusal(reply, 400, INVALID_REQUEST, LegacyTestClient.BATCH, null);
    }

    assertThat(ProbeToolConfiguration.calls()).as("no call of a batch ran").isEqualTo(bodyCalls);
    assertThat(adminApi.requestsOf(subject)).as("nothing went upstream").isEmpty();
    assertThat(callLines(output, subject)).as("nothing was counted or logged as a call").isEmpty();
    Reply single = client.post(token, probeCall("9", "single"));
    assertThat(single.structured().path("marker").asString()).isEqualTo("single");
  }

  @Test
  void aBodyThatIsNoMessageOfTheProtocolIsRefusedWithAFixedSentence() {
    String token = issuer.mint("legacy-edge-malformed");
    String invalid = LegacyTestClient.INVALID_MESSAGE;
    String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
    List<Malformed> cases =
        List.of(
            new Malformed("", PARSE, LegacyTestClient.PARSE_ERROR, null),
            new Malformed("   ", PARSE, LegacyTestClient.PARSE_ERROR, null),
            new Malformed("not json", PARSE, LegacyTestClient.PARSE_ERROR, null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"",
                PARSE,
                LegacyTestClient.PARSE_ERROR,
                null),
            new Malformed(ping + " trailing", PARSE, LegacyTestClient.PARSE_ERROR, null),
            new Malformed(ping + ping, PARSE, LegacyTestClient.PARSE_ERROR, null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"pi\u0001ng\"}",
                PARSE,
                LegacyTestClient.PARSE_ERROR,
                null),
            new Malformed("\"text\"", INVALID_REQUEST, invalid, null),
            new Malformed("5", INVALID_REQUEST, invalid, null),
            new Malformed("true", INVALID_REQUEST, invalid, null),
            new Malformed("null", INVALID_REQUEST, invalid, null),
            new Malformed("{}", INVALID_REQUEST, invalid, null),
            new Malformed("{\"jsonrpc\":\"2.0\",\"id\":1}", INVALID_REQUEST, invalid, null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
                INVALID_REQUEST,
                LegacyTestClient.NOT_A_REQUEST,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-1,\"message\":\"no\"}}",
                INVALID_REQUEST,
                LegacyTestClient.NOT_A_REQUEST,
                null),
            new Malformed("{\"id\":1,\"method\":\"ping\"}", INVALID_REQUEST, invalid, "1"),
            new Malformed(
                "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                "1"),
            new Malformed(
                "{\"jsonrpc\":2.0,\"id\":1,\"method\":\"ping\"}", INVALID_REQUEST, invalid, "1"),
            new Malformed(
                "{\"jsonrpc\":null,\"id\":1,\"method\":\"ping\"}", INVALID_REQUEST, invalid, "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":\"seven\",\"method\":5}",
                INVALID_REQUEST,
                invalid,
                "\"seven\""),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":null}", INVALID_REQUEST, invalid, "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":[\"ping\"]}",
                INVALID_REQUEST,
                invalid,
                "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1.5,\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1.0,\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":{\"a\":1},\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":[1],\"method\":\"ping\"}",
                INVALID_REQUEST,
                invalid,
                null),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":[]}",
                INVALID_REQUEST,
                invalid,
                "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":\"SECRET-7\"}",
                INVALID_REQUEST,
                invalid,
                "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":5}",
                INVALID_REQUEST,
                invalid,
                "1"),
            new Malformed(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":[1]}",
                INVALID_REQUEST,
                invalid,
                null));

    int bodyCalls = ProbeToolConfiguration.calls();
    for (Malformed malformed : cases) {
      Reply reply = client.post(token, malformed.body());
      try {
        LegacyTestClient.assertRefusal(
            reply, 400, malformed.code(), malformed.sentence(), json(malformed.id()));
      } catch (AssertionError failure) {
        throw new AssertionError("for the body " + malformed.body(), failure);
      }
      assertThat(reply.body()).doesNotContain("SECRET-7");
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
  }

  @Test
  void anIdComesBackExactlyAsItWasSent() {
    String token = issuer.mint("legacy-edge-ids");
    for (String id :
        List.of(
            "0",
            "-1",
            "2147483648",
            "9007199254740993",
            "18446744073709551621",
            "\"text id\"",
            "\"\"",
            "\"with \\\"quotes\\\" and a\\nline break\"",
            "\"\ud55c\uae00\"")) {
      Reply reply =
          client.post(token, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}");
      LegacyTestClient.assertJsonAnswer(reply, 200);
      assertThat(reply.body())
          .as("id %s", id)
          .isEqualTo("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}");
    }
  }

  @Test
  void paramsInTheWrongFormAreAProtocolErrorAndNeverRunATool(CapturedOutput output) {
    String subject = "legacy-edge-params";
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String revision = "\"protocolVersion\":\"2025-06-18\"";
    String name = "\"name\":\"" + PROBE + "\"";
    Map<String, List<String>> refused = new LinkedHashMap<>();
    refused.put(
        "initialize",
        List.of(
            "",
            ",\"params\":null",
            ",\"params\":{}",
            ",\"params\":{\"protocolVersion\":5}",
            ",\"params\":{\"protocolVersion\":null}",
            ",\"params\":{\"protocolVersion\":[\"2025-06-18\"]}",
            ",\"params\":{" + revision + ",\"capabilities\":\"SECRET-8\"}",
            ",\"params\":{" + revision + ",\"capabilities\":[]}",
            ",\"params\":{" + revision + ",\"clientInfo\":\"SECRET-8\"}",
            ",\"params\":{" + revision + ",\"clientInfo\":7}"));
    refused.put(
        "tools/call",
        List.of(
            "",
            ",\"params\":null",
            ",\"params\":{}",
            ",\"params\":{\"name\":5}",
            ",\"params\":{\"name\":null,\"arguments\":{}}",
            ",\"params\":{\"name\":[\"" + PROBE + "\"]}",
            ",\"params\":{" + name + ",\"arguments\":[]}",
            ",\"params\":{" + name + ",\"arguments\":\"SECRET-8\"}",
            ",\"params\":{" + name + ",\"arguments\":5}",
            ",\"params\":{" + name + ",\"arguments\":true}"));

    refused.forEach(
        (method, forms) -> {
          for (String params : forms) {
            String body =
                "{\"jsonrpc\":\"2.0\",\"id\":41,\"method\":\"" + method + "\"" + params + "}";
            Reply reply = client.post(token, body);
            try {
              LegacyTestClient.assertRefusal(
                  reply, 200, INVALID_PARAMS, "Invalid params", json("41"));
            } catch (AssertionError failure) {
              throw new AssertionError("for the body " + body, failure);
            }
            assertThat(reply.body()).doesNotContain("SECRET-8");
          }
        });

    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(callLines(output, subject)).isEmpty();
    assertThat(output.getAll()).doesNotContain("SECRET-8");
  }

  @Test
  void aHandshakeNeedsOnlyTheRevisionAndIgnoresWhatItDoesNotUse() {
    String token = issuer.mint("legacy-edge-lenient");
    for (String params :
        List.of(
            "{\"protocolVersion\":\"2025-06-18\"}",
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":null,\"clientInfo\":null}",
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{}}",
            "{\"protocolVersion\":\"2025-06-18\",\"clientInfo\":{\"name\":5,\"version\":[1]}}",
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"roots\":{\"listChanged\":true},"
                + "\"sampling\":{},\"experimental\":{\"odd\":[1,{\"deep\":null}]}},"
                + "\"clientInfo\":{\"name\":\"n\",\"version\":\"v\",\"unknown\":true},"
                + "\"unknown\":{\"a\":1}}")) {
      Reply reply =
          client.post(
              LegacyTestClient.headers(token, null),
              "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":" + params + "}");
      LegacyTestClient.assertJsonAnswer(reply, 200);
      assertThat(reply.result().path("protocolVersion").asString())
          .as(params)
          .isEqualTo("2025-06-18");
    }
  }

  @Test
  void argumentsThatAreNullOrAbsentCountAsNoArguments() {
    String subject = "legacy-edge-no-arguments";
    String token = issuer.mint(subject);
    for (String params :
        List.of(
            "{\"name\":\"" + PROBE + "\"}",
            "{\"name\":\"" + PROBE + "\",\"arguments\":null}",
            "{\"name\":\"" + PROBE + "\",\"arguments\":{}}",
            "{\"name\":\""
                + PROBE
                + "\",\"arguments\":{},\"_meta\":{\"progressToken\":7},"
                + "\"task\":{\"ttl\":1},\"unknown\":[1]}")) {
      Reply reply =
          client.post(
              token,
              "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":" + params + "}");
      JsonNode payload = client.assertSuccess(token, PROBE, reply);
      assertThat(payload.path("subject").asString()).as(params).isEqualTo(subject);
      assertThat(payload.path("marker").asString()).as(params).isEmpty();
    }
  }

  @Test
  void theListHasOnePageSoACursorIsAProtocolError() {
    String token = issuer.mint("legacy-edge-cursor");
    for (String cursor : List.of("\"page-two\"", "\"\"", "5", "{\"page\":2}", "[2]", "true")) {
      Reply reply =
          client.post(
              token,
              "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/list\",\"params\":{\"cursor\":"
                  + cursor
                  + "}}");
      LegacyTestClient.assertRefusal(reply, 200, INVALID_PARAMS, "Unknown cursor", json("8"));
    }
    for (String params : List.of("{}", "{\"cursor\":null}", "null", "{\"_meta\":{}}")) {
      Reply reply =
          client.post(
              token,
              "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/list\",\"params\":" + params + "}");
      LegacyTestClient.assertJsonAnswer(reply, 200);
      assertThat(reply.result().path("tools").size()).as(params).isPositive();
      assertThat(reply.result().has("nextCursor")).as(params).isFalse();
    }
  }

  @Test
  void whatThisServerDoesNotOfferIsAnsweredAsAnUnknownMethod() {
    String token = issuer.mint("legacy-edge-methods");
    for (String method :
        List.of(
            "resources/list",
            "resources/read",
            "resources/templates/list",
            "resources/subscribe",
            "prompts/list",
            "prompts/get",
            "completion/complete",
            "logging/setLevel",
            "tasks/list",
            "server/discover",
            "subscriptions/listen",
            "tools/unknown",
            "TOOLS/LIST",
            "x".repeat(200_000),
            "")) {
      Reply reply =
          client.post(
              token, "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"" + method + "\",\"params\":{}}");
      LegacyTestClient.assertRefusal(
          reply, 200, METHOD_NOT_FOUND, LegacyTestClient.UNKNOWN_METHOD, json("12"));
    }
  }

  @Test
  void aToolThatDoesNotExistIsAProtocolErrorWithoutAnyCallUpstream(CapturedOutput output) {
    String subject = "legacy-edge-unknown-tool";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    for (String tool :
        List.of("fluxgate_delete_everything", "", "FLUXGATE_GET_ACCESS", "x".repeat(200_000))) {
      ObjectNode request = LegacyTestClient.callRequest(tool, null);
      LegacyTestClient.assertRefusal(
          client.post(token, request.toString()),
          200,
          INVALID_PARAMS,
          LegacyTestClient.UNKNOWN_TOOL,
          request.path("id"));
    }

    assertThat(adminApi.requestsOf(subject)).isEmpty();
    assertThat(callLines(output, subject))
        .as("one line per call, with the asked name as a value")
        .hasSize(4)
        .allMatch(line -> line.contains("tool=unknown subject="))
        .allMatch(line -> line.contains(" generation=legacy outcome=unknown_tool "))
        .anyMatch(line -> line.endsWith(" arguments={name=\"fluxgate_delete_everything\"}"))
        .anyMatch(line -> line.endsWith(" arguments={name=\"\"}"))
        .anyMatch(line -> line.endsWith(" arguments={name=\"" + "x".repeat(64) + "\u2026\"}"));
  }

  @Test
  void everyNotificationIsTakenWithoutAnAnswerAndWithoutALogLine(CapturedOutput output) {
    String token = issuer.mint("legacy-edge-notifications");
    for (String notification :
        List.of(
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":null}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/roots/list_changed\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\","
                + "\"params\":{\"requestId\":4,\"reason\":\"FORGED-9 gone\"}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\","
                + "\"params\":{\"progressToken\":1,\"progress\":1}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/FORGED-9\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"first\\nFORGED-9 second line\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                + PROBE
                + "\",\"arguments\":{\"marker\":\"FORGED-9\"}}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"\"}")) {
      int bodyCalls = ProbeToolConfiguration.calls();
      Reply reply = client.post(token, notification);
      assertThat(reply.status()).as(notification).isEqualTo(202);
      assertThat(reply.body()).as(notification).isEmpty();
      assertThat(reply.header("Content-Type")).as(notification).isNull();
      LegacyTestClient.assertStateless(reply);
      assertThat(ProbeToolConfiguration.calls())
          .as("a call without an id is a notification and runs nothing")
          .isEqualTo(bodyCalls);
    }
    assertThat(output.getAll()).doesNotContain("FORGED-9", "Missing handler");
  }

  @Test
  void aBodyOfTheCurrentRevisionWithoutItsHeadersIsRefusedAndRunsNoTool(CapturedOutput output) {
    String subject = "legacy-edge-modern-body";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    ObjectNode probe = LegacyTestClient.JSON.createObjectNode().put("name", PROBE);
    probe.putObject("arguments").put("marker", "modern body");
    ObjectNode access = LegacyTestClient.JSON.createObjectNode().put("name", ToolNames.GET_ACCESS);
    List<ObjectNode> requests =
        List.of(
            McpTestClient.request("tools/call", probe),
            McpTestClient.request("tools/call", access),
            McpTestClient.request("tools/list", null),
            McpTestClient.request("server/discover", null),
            McpTestClient.request("initialize", null),
            McpTestClient.request("ping", null));

    for (ObjectNode request : requests) {
      for (String revision : new String[] {null, "2025-06-18", "2025-11-25"}) {
        Reply reply = client.post(LegacyTestClient.headers(token, revision), request.toString());
        LegacyTestClient.assertRefusal(
            reply,
            400,
            HEADER_MISMATCH,
            LegacyTestClient.MISSING_METHOD_HEADER,
            request.path("id"));
      }
    }
    ObjectNode notification = LegacyTestClient.notification("notifications/initialized");
    notification.putObject("params").set("_meta", McpTestClient.meta());
    LegacyTestClient.assertRefusal(
        client.post(token, notification.toString()),
        400,
        HEADER_MISMATCH,
        LegacyTestClient.MISSING_METHOD_HEADER,
        null);

    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
    assertThat(callLines(output, subject)).as("no call under the label legacy").isEmpty();

    Reply plainMeta =
        client.post(
            token,
            "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + PROBE
                + "\",\"arguments\":{\"marker\":\"own meta\"},\"_meta\":{\"progressToken\":\"p\"}}}");
    assertThat(plainMeta.structured().path("marker").asString())
        .as("request metadata of an older revision is no reason to refuse")
        .isEqualTo("own meta");
  }

  @Test
  void aBodyOfAnOlderRevisionWithTheHeadersOfTheCurrentOneIsRefusedByThatTransport(
      CapturedOutput output) {
    String subject = "legacy-edge-modern-headers";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String call = probeCall("21", "legacy body");
    String handshake = LegacyTestClient.initializeRequest("2025-06-18").toString();
    String list = "{\"jsonrpc\":\"2.0\",\"id\":22,\"method\":\"tools/list\"}";
    List<Misrouted> cases = new ArrayList<>();

    Map<String, String> all = LegacyTestClient.headers(token, "2026-07-28");
    all.put("Mcp-Method", "tools/call");
    all.put("Mcp-Name", PROBE);
    cases.add(new Misrouted("every header, a call", client.post(all, call), INVALID_PARAMS));

    Map<String, String> methodOnly = LegacyTestClient.headers(token, null);
    methodOnly.put("Mcp-Method", "tools/call");
    cases.add(
        new Misrouted(
            "only the method header, a call", client.post(methodOnly, call), HEADER_MISMATCH));

    Map<String, String> emptyMethod = LegacyTestClient.headers(token, null);
    emptyMethod.put("Mcp-Method", "");
    cases.add(
        new Misrouted(
            "an empty method header, a call", client.post(emptyMethod, call), HEADER_MISMATCH));

    Map<String, String> versionOnly = LegacyTestClient.headers(token, "2026-07-28");
    cases.add(
        new Misrouted(
            "only the current revision, a call", client.post(versionOnly, call), HEADER_MISMATCH));
    cases.add(
        new Misrouted(
            "only the current revision, a handshake",
            client.post(versionOnly, handshake),
            HEADER_MISMATCH));
    cases.add(
        new Misrouted(
            "only the current revision, a listing",
            client.post(versionOnly, list),
            HEADER_MISMATCH));

    Map<String, String> handshakeHeader = LegacyTestClient.headers(token, "2026-07-28");
    handshakeHeader.put("Mcp-Method", "initialize");
    cases.add(
        new Misrouted(
            "every header of a handshake, a handshake",
            client.post(handshakeHeader, handshake),
            UNSUPPORTED_REVISION));

    Map<String, String> listHeaders = LegacyTestClient.headers(token, "2026-07-28");
    listHeaders.put("Mcp-Method", "tools/list");
    cases.add(
        new Misrouted("every header, a listing", client.post(listHeaders, list), INVALID_PARAMS));

    for (Misrouted misrouted : cases) {
      Reply reply = misrouted.reply();
      String name = misrouted.name() + ", answered " + reply.body();
      assertThat(reply.status()).as(name).isEqualTo(400);
      assertThat(reply.header("Content-Type")).as(name).isEqualTo("application/json");
      assertThat(reply.error().path("code").asInt()).as(name).isEqualTo(misrouted.code());
      assertThat(reply.error().path("message").asString()).as(name).isNotBlank();
      assertThat(reply.json().has("result")).as(name).isFalse();
      ToolAssertions.assertNoLeak(reply);
      LegacyTestClient.assertStateless(reply);
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
    assertThat(callLines(output, subject)).as("no call under any label").isEmpty();
  }

  @Test
  void theReaderKeepsTheLastOfTwoMembersWithOneNameAndThatIsWhatIsJudgedAndRun(
      CapturedOutput output) {
    String subject = "legacy-edge-duplicates";
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String modernMeta = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"}";
    String plainMeta = "\"_meta\":{\"progressToken\":1}";
    String start =
        "{\"jsonrpc\":\"2.0\",\"id\":77,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + PROBE
            + "\",\"arguments\":{\"marker\":\"twice\"},";

    Reply renamed =
        client.post(
            token,
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"id\":2,\"method\":\"tools/call\",\"method\":\"ping\"}");
    assertThat(renamed.body()).isEqualTo("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}");

    Reply modernLast = client.post(token, start + plainMeta + "," + modernMeta + "}}");
    LegacyTestClient.assertRefusal(
        modernLast, 400, HEADER_MISMATCH, LegacyTestClient.MISSING_METHOD_HEADER, json("77"));
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(callLines(output, subject)).isEmpty();

    Reply modernFirst = client.post(token, start + modernMeta + "," + plainMeta + "}}");
    assertThat(client.assertSuccess(token, PROBE, modernFirst).path("marker").asString())
        .isEqualTo("twice");
    assertThat(callLines(output, subject))
        .as("what ran, ran as a call of an older revision")
        .hasSize(1)
        .allMatch(line -> line.contains(" generation=legacy outcome=ok "));
  }

  @Test
  void aBodyBeyondTheLimitsOfTheJsonReaderIsAParseErrorAndNeverAFailureOfTheServer(
      CapturedOutput output) {
    String subject = "legacy-edge-reader-limits";
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String start =
        "{\"jsonrpc\":\"2.0\",\"id\":81,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + PROBE
            + "\",\"arguments\":{";
    String end = "}}}";
    List<String> beyond = new ArrayList<>();
    for (int depth : new int[] {600, 5_000, 40_000}) {
      beyond.add(start + "\"marker\":" + "[".repeat(depth) + "]".repeat(depth) + end);
      beyond.add(start + "\"marker\":" + "{\"a\":".repeat(depth) + "1" + "}".repeat(depth) + end);
    }
    beyond.add("[".repeat(100_000) + "]".repeat(100_000));
    beyond.add(start + "\"maxDelayMs\":" + "9".repeat(5_000) + end);
    beyond.add("{\"jsonrpc\":\"2.0\",\"id\":" + "9".repeat(5_000) + ",\"method\":\"ping\"}");

    for (String body : beyond) {
      Reply reply = client.post(token, body);
      try {
        LegacyTestClient.assertRefusal(reply, 400, PARSE, LegacyTestClient.PARSE_ERROR, null);
      } catch (AssertionError failure) {
        throw new AssertionError("for a body that starts with " + body.substring(0, 120), failure);
      }
    }
    assertThat(callLines(output, subject)).as("nothing was counted as a call").isEmpty();

    Map<String, String> inside = new LinkedHashMap<>();
    inside.put("\"marker\":" + "[".repeat(100) + "]".repeat(100), "marker");
    inside.put("\"marker\":" + "{\"a\":".repeat(100) + "1" + "}".repeat(100), "marker");
    inside.put("\"maxDelayMs\":" + "9".repeat(900), "maxDelayMs");
    inside.put("\"maxDelayMs\":-" + "9".repeat(900), "maxDelayMs");
    inside.put("\"maxDelayMs\":1e999999999", "maxDelayMs");
    inside.forEach(
        (arguments, argument) -> {
          Reply reply = client.post(token, start + arguments + end);
          LegacyTestClient.assertJsonAnswer(reply, 200);
          assertThat(reply.toolError()).as("%s is judged by the runner", argument).isTrue();
          JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
          assertThat(error.path("argument").asString()).isEqualTo(argument);
          ToolAssertions.assertNoLeak(reply);
        });
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(output.getAll())
        .as("none of these is a failure of the server")
        .doesNotContain("failed to answer a request", "StackOverflowError");
  }

  @Test
  void aVersionHeaderOfARevisionThatIsNotServedIsRefusedExceptOnTheHandshake(
      CapturedOutput output) {
    String subject = "legacy-edge-version-header";
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    List<String> unserved =
        List.of(
            "2099-01-01",
            "2024-11-05",
            "2025-06-18, 2026-07-28",
            "2025-06-18,2025-11-25",
            "2025-06-19",
            "latest",
            "FORGED-6");

    for (String revision : unserved) {
      Map<String, String> headers = LegacyTestClient.headers(token, revision);
      LegacyTestClient.assertRefusal(
          client.post(headers, probeCall("31", "version header")),
          400,
          INVALID_REQUEST,
          LegacyTestClient.UNSUPPORTED_VERSION,
          json("31"));
      LegacyTestClient.assertRefusal(
          client.post(headers, "{\"jsonrpc\":\"2.0\",\"id\":\"l\",\"method\":\"tools/list\"}"),
          400,
          INVALID_REQUEST,
          LegacyTestClient.UNSUPPORTED_VERSION,
          json("\"l\""));
      LegacyTestClient.assertRefusal(
          client.post(headers, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"),
          400,
          INVALID_REQUEST,
          LegacyTestClient.UNSUPPORTED_VERSION,
          null);

      Reply handshake =
          client.post(headers, LegacyTestClient.initializeRequest("2025-06-18").toString());
      LegacyTestClient.assertJsonAnswer(handshake, 200);
      assertThat(handshake.result().path("protocolVersion").asString())
          .as("the handshake settles the revision in its body, header %s", revision)
          .isEqualTo("2025-06-18");
    }

    Map<String, String> twice = new LinkedHashMap<>();
    twice.put("Content-Type", "application/json");
    twice.put("Authorization", "Bearer " + token);
    twice.put("MCP-Protocol-Version", "2025-06-18");
    twice.put("mcp-protocol-version", "2026-07-28");
    RawReply both = client.modern().raw("POST", "/mcp", twice, probeCall("32", "two headers"));
    assertThat(both.status()).isEqualTo(400);
    assertThat(both.json().path("error").path("message").asString())
        .isEqualTo(LegacyTestClient.UNSUPPORTED_VERSION);

    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);
    assertThat(callLines(output, subject)).isEmpty();
    assertThat(output.getAll()).doesNotContain("FORGED-6");
  }

  @Test
  void theBodyMustBeAnnouncedAsJson() {
    String subject = "legacy-edge-content-type";
    String token = issuer.mint(subject);
    int bodyCalls = ProbeToolConfiguration.calls();
    String call = probeCall("51", "content type");

    for (String type :
        new String[] {
          null,
          "text/plain",
          "application/x-www-form-urlencoded",
          "application/json-seq",
          "application/xml",
          "text/plain; a=application/json",
          "not a media type"
        }) {
      Map<String, String> headers = LegacyTestClient.headers(token, LegacyTestClient.REVISION);
      headers.remove("Content-Type");
      if (type != null) {
        headers.put("Content-Type", type);
      }
      Reply reply = client.post(headers, call);
      assertThat(reply.status()).as("content type %s", type).isEqualTo(415);
      assertThat(reply.body()).as("content type %s", type).isEmpty();
      LegacyTestClient.assertStateless(reply);
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(bodyCalls);

    for (String type :
        List.of("application/json", "application/json; charset=utf-8", "APPLICATION/JSON")) {
      Map<String, String> headers = LegacyTestClient.headers(token, LegacyTestClient.REVISION);
      headers.put("Content-Type", type);
      Reply reply = client.post(headers, call);
      assertThat(reply.structured().path("subject").asString()).as(type).isEqualTo(subject);
    }
  }

  @Test
  void theAnswerIsJsonWhateverTheClientSaysItAccepts() {
    String subject = "legacy-edge-accept";
    String token = issuer.mint(subject);
    for (String accept :
        new String[] {
          null,
          "application/json",
          "text/event-stream",
          "text/event-stream, application/json",
          "*/*",
          "text/html"
        }) {
      Map<String, String> headers = LegacyTestClient.headers(token, LegacyTestClient.REVISION);
      headers.remove("Accept");
      if (accept != null) {
        headers.put("Accept", accept);
      }
      Reply reply = client.post(headers, probeCall("61", "accept"));
      LegacyTestClient.assertJsonAnswer(reply, 200);
      assertThat(reply.structured().path("subject").asString()).as(accept).isEqualTo(subject);
    }
  }

  @Test
  void theEncodedSpellingOfTheEndpointIsServedLikeTheEndpoint() {
    String subject = "legacy-edge-encoded-path";
    String token = issuer.mint(subject);
    for (String target : List.of("/mcp", "/%6dcp", "/%6Dcp", "/m%63p")) {
      RawReply reply =
          client
              .modern()
              .raw(
                  "POST",
                  target,
                  LegacyTestClient.headers(token, LegacyTestClient.REVISION),
                  probeCall("71", "path"));
      assertThat(reply.status()).as(target).isEqualTo(200);
      JsonNode seen = reply.json().path("result").path("structuredContent");
      assertThat(seen.path("subject").asString()).as(target).isEqualTo(subject);
      assertThat(seen.path("marker").asString()).as(target).isEqualTo("path");
    }
  }

  @Test
  void textOfAClientNeverStartsALogLineAndNeverAppearsInFull(CapturedOutput output) {
    String token = issuer.mint("legacy-edge-log");
    String longName = "N".repeat(70) + "TAIL-OF-A-LONG-NAME-4417";
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":\"first\\nFORGED-5 id\",\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"1999-01-01\\nFORGED-5 revision\","
            + "\"capabilities\":{\"experimental\":{\"key\\nFORGED-5 key\":\"value\\nFORGED-5\"}},"
            + "\"clientInfo\":{\"name\":\"client\\nFORGED-5\\u2028name\\\", version=\\\"9\","
            + "\"title\":\"title\\nFORGED-5 title\",\"version\":\""
            + longName
            + "\"}}}";

    Reply reply = client.post(LegacyTestClient.headers(token, null), body);

    LegacyTestClient.assertJsonAnswer(reply, 200);
    assertThat(reply.result().path("protocolVersion").asString()).isEqualTo("2025-11-25");
    assertThat(reply.json().path("id").asString()).isEqualTo("first\nFORGED-5 id");
    List<String> lines = output.getAll().lines().toList();
    assertThat(lines).noneMatch(line -> line.startsWith("FORGED-5"));
    assertThat(lines)
        .as("the handshake is logged once, on one line, with cleaned and cut texts")
        .filteredOn(line -> line.contains("Client initialize request"))
        .filteredOn(line -> line.contains("client FORGED-5 name"))
        .hasSize(1)
        .allMatch(line -> line.contains("\"1999-01-01 FORGED-5 revision\""))
        .allMatch(
            line ->
                line.contains(
                    "name=\"client FORGED-5 name\\u0022, version\\u003d\\u00229\", title=null"))
        .allMatch(line -> line.contains("version=\"" + "N".repeat(64) + "\u2026\""));
    assertThat(output.getAll())
        .doesNotContain(
            "TAIL-OF-A-LONG-NAME-4417", "FORGED-5 key", "FORGED-5 title", "FORGED-5 id");
  }
}
