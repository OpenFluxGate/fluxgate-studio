package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.server.transport.HeaderAccessor;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCNotification;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import jakarta.servlet.ServletInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP side of the server for older protocol revisions alone, with a protocol library that only
 * records what it is asked. So every answer that the transport gives by itself is seen here, also
 * the ones that the filters of the application normally give first.
 */
@ExtendWith(OutputCaptureExtension.class)
class LegacyHttpTransportTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<HttpMessageConverter<?>> CONVERTERS =
      List.of(new ByteArrayHttpMessageConverter());
  private static final int LIMIT = 512;
  private static final String MARKER = "transport-failure-marker-5519";
  private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
  private static final String CALL =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"some_tool\"}}";
  private static final String INTERNAL_ERROR =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32603,\"message\":\"Internal error\"}}";

  private final McpTransportContext context = McpTransportContext.create(Map.of("who", "c-1"));
  private final RecordingLibrary library = new RecordingLibrary();
  private final List<HeaderAccessor> validated = new ArrayList<>();
  private ServerHttpHeaderValidator validator = validated::add;
  private Function<ServerRequest, McpTransportContext> extractor = request -> context;
  private LegacyHttpTransport transport;

  /** Stands in for the server of the protocol library and keeps what the transport handed over. */
  private static final class RecordingLibrary implements McpStatelessServerHandler {

    private final List<JSONRPCRequest> requests = new ArrayList<>();
    private final List<JSONRPCNotification> notifications = new ArrayList<>();
    private final List<McpTransportContext> contexts = new ArrayList<>();
    private final List<Object> reactorContexts = new ArrayList<>();
    private Function<JSONRPCRequest, Mono<JSONRPCResponse>> answer =
        request -> Mono.just(JSONRPCResponse.result(request.id(), Map.of("fine", true)));
    private Supplier<Mono<Void>> noted = Mono::empty;

    @Override
    public Mono<JSONRPCResponse> handleRequest(
        McpTransportContext transportContext, JSONRPCRequest request) {
      contexts.add(transportContext);
      requests.add(request);
      return Mono.deferContextual(
          view -> {
            reactorContexts.add(view.getOrDefault(McpTransportContext.KEY, null));
            return answer.apply(request);
          });
    }

    @Override
    public Mono<Void> handleNotification(
        McpTransportContext transportContext, JSONRPCNotification notification) {
      contexts.add(transportContext);
      notifications.add(notification);
      return Mono.deferContextual(
          view -> {
            reactorContexts.add(view.getOrDefault(McpTransportContext.KEY, null));
            return noted.get();
          });
    }

    private boolean untouched() {
      return requests.isEmpty() && notifications.isEmpty();
    }
  }

  /** What the transport wrote for one request. */
  private record Answer(int status, String contentType, String body) {

    JsonNode json() {
      return JSON.readTree(body);
    }
  }

  @BeforeEach
  void setUp() {
    transport =
        new LegacyHttpTransport(
            JSON,
            headers -> validator.validate(headers),
            request -> extractor.apply(request),
            LIMIT,
            new ToolCallLog());
    transport.setMcpHandler(library);
  }

  private static MockHttpServletRequest post(String body) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
    request.addHeader("Content-Type", "application/json");
    request.setContent(body.getBytes(StandardCharsets.UTF_8));
    return request;
  }

  private Answer send(MockHttpServletRequest request) throws Exception {
    return send(transport, request);
  }

  private static Answer send(LegacyHttpTransport target, MockHttpServletRequest request)
      throws Exception {
    ServerResponse response = target.handle(ServerRequest.create(request, CONVERTERS));
    MockHttpServletResponse written = new MockHttpServletResponse();
    response.writeTo(request, written, () -> CONVERTERS);
    return new Answer(
        written.getStatus(),
        written.getContentType(),
        written.getContentAsString(StandardCharsets.UTF_8));
  }

  private static void assertEmpty(Answer answer, int status) {
    assertThat(answer.status()).isEqualTo(status);
    assertThat(answer.body()).isEmpty();
    assertThat(answer.contentType()).isNull();
  }

  private static void assertJson(Answer answer, int status, String body) {
    assertThat(answer.status()).isEqualTo(status);
    assertThat(answer.contentType()).isEqualTo("application/json");
    assertThat(answer.body()).isEqualTo(body);
  }

  private static String refusal(String id, int code, String sentence) {
    return "{\"jsonrpc\":\"2.0\","
        + (id == null ? "" : "\"id\":" + id + ",")
        + "\"error\":{\"code\":"
        + code
        + ",\"message\":\""
        + sentence
        + "\"}}";
  }

  @Test
  void theServedRevisionsAreTheOnesOfTheProtocolLibrary() {
    assertThat(transport.protocolVersions())
        .containsExactly("2025-03-26", "2025-06-18", "2025-11-25");
  }

  @Test
  void aRequestGetsTheAnswerOfTheLibraryAsOneJsonDocument() throws Exception {
    MockHttpServletRequest request =
        post("{\"jsonrpc\":\"2.0\",\"id\":\"abc\",\"method\":\"ping\",\"params\":{\"x\":\"y\"}}");
    request.addHeader("Origin", "https://studio.example.com");

    Answer answer = send(request);

    assertJson(answer, 200, "{\"jsonrpc\":\"2.0\",\"id\":\"abc\",\"result\":{\"fine\":true}}");
    assertThat(library.requests).hasSize(1);
    JSONRPCRequest handed = library.requests.get(0);
    assertThat(handed.jsonrpc()).isEqualTo("2.0");
    assertThat(handed.method()).isEqualTo("ping");
    assertThat(handed.id()).as("the library never sees the id of a client").isEqualTo(0);
    assertThat(handed.params()).as("ping takes no params").isNull();
    assertThat(library.contexts).containsExactly(context);
    assertThat(library.reactorContexts).containsExactly(context);
    assertThat(library.notifications).isEmpty();
    assertThat(validated).hasSize(1);
    assertThat(validated.get(0).getHeader("Origin")).containsExactly("https://studio.example.com");
    assertThat(validated.get(0).getHeader("origin")).containsExactly("https://studio.example.com");
    assertThat(validated.get(0).getHeader("X-Not-Sent")).isEmpty();
    assertThat(validated.get(0).getHeaderNames())
        .extracting(name -> name.toLowerCase(Locale.ROOT))
        .contains("origin", "content-type");
  }

  @Test
  void theIdOfTheClientComesBackExactlyAsItWasSent() throws Exception {
    for (String id :
        List.of(
            "0",
            "-7",
            "9007199254740993",
            "18446744073709551621",
            "\"\"",
            "\"0\"",
            "\"a b\"",
            "\"line\\nbreak\"",
            "\"quote\\\"inside\"",
            "\"\\ud55c\\uae00\"")) {
      Answer answer =
          send(post("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}"));

      assertThat(answer.status()).as(id).isEqualTo(200);
      assertThat(answer.json().get("id")).as(id).isEqualTo(JSON.readTree(id));
      assertThat(answer.json().propertyNames()).containsExactly("jsonrpc", "id", "result");
    }
    assertThat(library.requests).hasSize(10);
    assertThat(library.requests).allSatisfy(handed -> assertThat(handed.id()).isEqualTo(0));
    assertThat(
            send(post("{\"jsonrpc\":\"2.0\",\"id\":18446744073709551621,\"method\":\"ping\"}"))
                .json()
                .get("id")
                .bigIntegerValue())
        .isEqualTo(new BigInteger("18446744073709551621"));
  }

  @Test
  void theLibraryGetsParamsThatWereBuiltHereAndNeverTheOnesOfTheClient() throws Exception {
    send(
        post(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":"
                + "\"2025-06-18\",\"capabilities\":{\"roots\":{}},\"clientInfo\":{\"name\":"
                + "\"a\\nb\",\"version\":\"1\"}}}"));
    send(
        post(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"t\","
                + "\"arguments\":{\"count\":18446744073709551621},\"_meta\":{\"progressToken\":1}}}"));
    send(post("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\",\"params\":{\"x\":1}}"));
    send(post("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"anything/else\",\"params\":{\"x\":1}}"));

    assertThat(library.requests)
        .extracting(JSONRPCRequest::method)
        .containsExactly("initialize", "tools/call", "tools/list", "anything/else");
    assertThat(library.requests.get(0).params())
        .isEqualTo(
            Map.of(
                "protocolVersion",
                "2025-06-18",
                "capabilities",
                Map.of(),
                "clientInfo",
                Map.of("name", "\"a b\"", "version", "\"1\"")));
    assertThat(library.requests.get(1).params())
        .isEqualTo(
            Map.of(
                "name", "t", "arguments", Map.of("count", new BigInteger("18446744073709551621"))));
    assertThat(library.requests.get(2).params()).isNull();
    assertThat(library.requests.get(3).params()).isNull();
  }

  @Test
  void anErrorThatTheLibraryChoseOnPurposePassesWithItsData() throws Exception {
    library.answer =
        request ->
            Mono.just(
                JSONRPCResponse.error(
                    request.id(),
                    new JSONRPCError(-32602, "Unknown tool: invalid_tool_name", "Tool not found")));

    assertJson(
        send(post(PING)),
        200,
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":"
            + "\"Unknown tool: invalid_tool_name\",\"data\":\"Tool not found\"}}");

    library.answer =
        request ->
            Mono.just(
                JSONRPCResponse.error(request.id(), new JSONRPCError(-32601, "Method not found")));

    assertJson(
        send(post(PING)),
        200,
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32601,\"message\":"
            + "\"Method not found\"}}");
  }

  @Test
  void whatTheLibrarySaysAboutAnUnknownToolOrMethodIsReplacedByAFixedSentence() throws Exception {
    library.answer =
        request ->
            Mono.just(
                JSONRPCResponse.error(
                    request.id(),
                    new JSONRPCError(-32602, "Unknown tool: invalid_tool_name", "some_tool")));

    assertJson(send(post(CALL)), 200, refusal("1", -32602, "Unknown tool"));

    library.answer =
        request ->
            Mono.just(
                JSONRPCResponse.error(
                    request.id(),
                    new JSONRPCError(-32601, "Method not found: " + MARKER, "some data")));

    assertJson(send(post(PING)), 200, refusal("1", -32601, "Method not found"));
    assertJson(send(post(CALL)), 200, refusal("1", -32601, "Method not found"));
  }

  @Test
  void anInternalErrorOfTheLibraryIsAnsweredWithAFixedSentence() throws Exception {
    library.answer =
        request ->
            Mono.just(
                JSONRPCResponse.error(
                    request.id(),
                    new JSONRPCError(
                        -32603, "java.lang.IllegalStateException: " + MARKER, MARKER)));

    Answer answer = send(post(PING));

    assertJson(answer, 200, INTERNAL_ERROR);
    assertThat(answer.body()).doesNotContain(MARKER, "Exception", "java.");
  }

  @Test
  void aFailureBehindTheTransportIsAnsweredWithAFixedSentenceAndWrittenToTheLog(
      CapturedOutput output) throws Exception {
    List<Function<JSONRPCRequest, Mono<JSONRPCResponse>>> failures =
        List.of(
            request -> Mono.error(new IllegalStateException(MARKER)),
            request -> Mono.error(new IOException(MARKER)),
            request -> Mono.error(new AssertionError(MARKER)),
            request -> {
              throw new IllegalArgumentException(MARKER);
            },
            request -> Mono.empty());
    for (Function<JSONRPCRequest, Mono<JSONRPCResponse>> failure : failures) {
      library.answer = failure;

      Answer answer = send(post(PING));

      assertJson(answer, 200, INTERNAL_ERROR);
      assertThat(answer.body()).doesNotContain(MARKER, "Exception", "java.");
    }
    extractor =
        request -> {
          throw new IllegalStateException(MARKER);
        };

    assertJson(send(post(PING)), 200, INTERNAL_ERROR);
    assertThat(library.requests).hasSize(failures.size());
    assertThat(output.getAll())
        .contains("The server for older protocol revisions failed to answer a request");
  }

  @Test
  void aNotificationGetsStatus202WithoutABody() throws Exception {
    Answer known =
        send(
            post(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\","
                    + "\"params\":{\"text\":\"of the client\"}}"));

    assertEmpty(known, 202);
    assertThat(library.notifications).hasSize(1);
    assertThat(library.notifications.get(0).method()).isEqualTo("notifications/initialized");
    assertThat(library.notifications.get(0).jsonrpc()).isEqualTo("2.0");
    assertThat(library.notifications.get(0).params()).isNull();
    assertThat(library.contexts).containsExactly(context);
    assertThat(library.reactorContexts).containsExactly(context);

    assertEmpty(
        send(post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/roots/list_changed\"}")), 202);
    assertThat(library.notifications).hasSize(2);
    assertThat(library.requests).isEmpty();
  }

  @Test
  void aNotificationThatTheLibraryDoesNotKnowIsTakenAndDropped(CapturedOutput output)
      throws Exception {
    for (String method :
        List.of(
            "notifications/cancelled",
            "notifications/progress",
            "notifications/unknown\\nforged line",
            "tools/call",
            "initialize",
            "")) {
      Answer answer =
          send(
              post(
                  "{\"jsonrpc\":\"2.0\",\"method\":\""
                      + method
                      + "\",\"params\":{\"name\":\"t\"}}"));

      assertEmpty(answer, 202);
    }
    assertThat(library.untouched()).isTrue();
    assertThat(output.getAll()).doesNotContain("forged line");
  }

  @Test
  void aFailureWhileTakingANotificationGivesStatus500WithoutABody(CapturedOutput output)
      throws Exception {
    String body = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    library.noted = () -> Mono.error(new IllegalStateException(MARKER));

    assertEmpty(send(post(body)), 500);

    library.noted = Mono::empty;
    extractor =
        request -> {
          throw new IllegalStateException(MARKER);
        };

    assertEmpty(send(post(body)), 500);
    assertThat(output.getAll())
        .contains("The server for older protocol revisions failed to take a notification");
  }

  @Test
  void aTransportThatIsClosingOrHasNoServerYetAnswers503() throws Exception {
    LegacyHttpTransport unwired =
        new LegacyHttpTransport(JSON, validated::add, request -> context, LIMIT, new ToolCallLog());

    assertEmpty(send(unwired, post(PING)), 503);
    assertThat(validated).isEmpty();

    assertJson(send(post(PING)), 200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"fine\":true}}");
    transport.closeGracefully().block();

    assertEmpty(send(post(PING)), 503);
    assertEmpty(send(post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")), 503);
    assertThat(library.requests).hasSize(1);
    assertThat(library.notifications).isEmpty();
    assertThat(validated).hasSize(1);
  }

  @Test
  void closingThroughTheShortFormOfTheLibraryStopsTheTransportToo() throws Exception {
    transport.close();

    assertEmpty(send(post(PING)), 503);
    assertThat(library.untouched()).isTrue();
  }

  @Test
  void aRefusalOfTheHeaderValidatorIsAnsweredWithItsStatusAndNothingElse() throws Exception {
    for (int status : List.of(403, 400, 421)) {
      validator =
          headers -> {
            throw new ServerTransportSecurityException(status, "Invalid Origin header " + MARKER);
          };

      Answer answer = send(post(PING));

      assertEmpty(answer, status);
    }
    assertThat(library.untouched()).isTrue();
  }

  @Test
  void aBodyThatDoesNotAnnounceJsonIsRefusedWith415BeforeItIsRead() throws Exception {
    for (String contentType :
        new String[] {
          null,
          "text/plain",
          "application/x-www-form-urlencoded",
          "application/json-seq",
          "application/*",
          "*/*",
          "text/json",
          "@@@",
          "application/",
          ""
        }) {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
      if (contentType != null) {
        request.addHeader("Content-Type", contentType);
      }
      request.setContent(PING.getBytes(StandardCharsets.UTF_8));

      Answer answer = send(request);

      assertThat(answer.status()).as(String.valueOf(contentType)).isEqualTo(415);
      assertThat(answer.body()).isEmpty();
    }
    assertThat(library.untouched()).isTrue();

    for (String contentType :
        List.of(
            "application/json",
            "application/json;charset=UTF-8",
            "application/json; charset=utf-8",
            "APPLICATION/JSON",
            "application/json;q=0.5;other=1")) {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
      request.addHeader("Content-Type", contentType);
      request.setContent(PING.getBytes(StandardCharsets.UTF_8));

      assertThat(send(request).status()).as(contentType).isEqualTo(200);
    }
    assertThat(library.requests).hasSize(5);
  }

  @Test
  void aBodyAboveTheLimitIsRefusedWith413AndABodyAtTheLimitIsServed() throws Exception {
    String start = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":{\"pad\":\"";
    String end = "\"}}";
    String atTheLimit = start + "x".repeat(LIMIT - start.length() - end.length()) + end;
    String aboveTheLimit = start + "x".repeat(LIMIT - start.length() - end.length() + 1) + end;
    assertThat(atTheLimit.getBytes(StandardCharsets.UTF_8)).hasSize(LIMIT);

    assertThat(send(post(atTheLimit)).status()).isEqualTo(200);
    assertEmpty(send(post(aboveTheLimit)), 413);
    assertEmpty(send(post("[" + " ".repeat(20_000) + "]")), 413);
    assertEmpty(send(post("x".repeat(100_000))), 413);
    assertThat(library.requests).hasSize(1);
  }

  @Test
  void aBodyThatCannotBeReadIsRefusedWith400() throws Exception {
    InputStream failing =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException(MARKER);
          }
        };
    MockHttpServletRequest broken =
        new MockHttpServletRequest("POST", "/mcp") {
          @Override
          public ServletInputStream getInputStream() {
            return new DelegatingServletInputStream(failing);
          }
        };
    broken.addHeader("Content-Type", "application/json");

    Answer answer = send(broken);

    assertEmpty(answer, 400);
    assertThat(library.untouched()).isTrue();
  }

  @Test
  void whatIsNoMessageIsRefusedWithStatus400AndAFixedSentence() throws Exception {
    assertJson(send(post("{")), 400, refusal(null, -32700, "Parse error"));
    assertJson(send(post("")), 400, refusal(null, -32700, "Parse error"));
    assertJson(send(post(PING + PING)), 400, refusal(null, -32700, "Parse error"));
    assertJson(
        send(post("[" + PING + "," + PING + "]")),
        400,
        refusal(null, -32600, "JSON-RPC batches are not supported"));
    assertJson(send(post("[]")), 400, refusal(null, -32600, "JSON-RPC batches are not supported"));
    assertJson(
        send(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}")),
        400,
        refusal(null, -32600, "The server accepts either requests or notifications"));
    assertJson(send(post("5")), 400, refusal(null, -32600, "Invalid JSON-RPC message"));
    assertJson(
        send(post("{\"jsonrpc\":\"1.0\",\"id\":\"k\",\"method\":\"ping\"}")),
        400,
        refusal("\"k\"", -32600, "Invalid JSON-RPC message"));
    assertJson(
        send(post("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"ping\",\"params\":[]}")),
        400,
        refusal("8", -32600, "Invalid JSON-RPC message"));
    assertThat(library.untouched()).isTrue();
  }

  @Test
  void paramsInTheWrongFormAreRefusedWithStatus200AndTheIdOfTheRequest() throws Exception {
    assertJson(
        send(post("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{}}")),
        200,
        refusal("5", -32602, "Invalid params"));
    assertJson(
        send(
            post(
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"t\","
                    + "\"arguments\":[1]}}")),
        200,
        refusal("5", -32602, "Invalid params"));
    assertJson(
        send(post("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"initialize\"}")),
        200,
        refusal("5", -32602, "Invalid params"));
    assertJson(
        send(
            post(
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/list\",\"params\":{\"cursor\":"
                    + "\"next\"}}")),
        200,
        refusal("5", -32602, "Unknown cursor"));
    assertThat(library.untouched()).isTrue();
  }

  @Test
  void aVersionHeaderMustNameAServedRevisionExceptOnTheHandshake() throws Exception {
    for (String served : List.of("2025-03-26", "2025-06-18", "2025-11-25")) {
      MockHttpServletRequest request = post(PING);
      request.addHeader("MCP-Protocol-Version", served);

      assertThat(send(request).status()).as(served).isEqualTo(200);
    }
    for (String other :
        List.of(
            "2024-11-05", "2026-07-28", "2099-01-01", "2025-06-18 ", "2025-06-18,2025-06-18", "")) {
      MockHttpServletRequest request = post(PING);
      request.addHeader("mcp-protocol-version", other);

      assertJson(
          send(request), 400, refusal("1", -32600, "Unsupported MCP-Protocol-Version header"));

      MockHttpServletRequest notification =
          post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
      notification.addHeader("MCP-Protocol-Version", other);

      assertJson(
          send(notification),
          400,
          refusal(null, -32600, "Unsupported MCP-Protocol-Version header"));
    }
    MockHttpServletRequest twice = post(PING);
    twice.addHeader("MCP-Protocol-Version", "2025-06-18");
    twice.addHeader("MCP-Protocol-Version", "2025-06-18");

    assertJson(send(twice), 400, refusal("1", -32600, "Unsupported MCP-Protocol-Version header"));
    assertThat(library.requests).hasSize(3);
    assertThat(library.notifications).isEmpty();

    MockHttpServletRequest handshake =
        post(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2099-01-01\"}}");
    handshake.addHeader("MCP-Protocol-Version", "2099-01-01");

    assertThat(send(handshake).status()).isEqualTo(200);
    assertThat(library.requests).hasSize(4);
    assertThat(library.requests.get(3).params())
        .isEqualTo(
            Map.of(
                "protocolVersion",
                "\"2099-01-01\"",
                "capabilities",
                Map.of(),
                "clientInfo",
                Map.of("name", "", "version", "")));
  }

  private static String laterRevisionRefusal(String id, String requested) {
    return "{\"jsonrpc\":\"2.0\","
        + (id == null ? "" : "\"id\":" + id + ",")
        + "\"error\":{\"code\":-32022,\"message\":\"Unsupported protocol version\",\"data\":"
        + "{\"supported\":[\"2026-07-28\"],\"requested\":\""
        + requested
        + "\"}}}";
  }

  private static String named(String method, String id, String revision) {
    return "{\"jsonrpc\":\"2.0\","
        + (id == null ? "" : "\"id\":" + id + ",")
        + "\"method\":\""
        + method
        + "\",\"params\":{\"name\":\"t\",\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
        + revision
        + "\"}}}";
  }

  @Test
  void aBodyThatNamesAnUnknownRevisionLearnsTheServedOneWhateverTheHeadersSay() throws Exception {
    for (String version : new String[] {null, "2025-06-18", "2027-01-01", "garbage"}) {
      for (String method :
          List.of("tools/call", "tools/list", "initialize", "ping", "server/discover")) {
        MockHttpServletRequest request = post(named(method, "\"m\"", "2027-01-01"));
        if (version != null) {
          request.addHeader("MCP-Protocol-Version", version);
        }

        assertJson(send(request), 400, laterRevisionRefusal("\"m\"", "2027-01-01"));
      }
    }
    assertJson(
        send(post(named("notifications/initialized", null, "2027-01-01"))),
        400,
        laterRevisionRefusal(null, "2027-01-01"));
    assertJson(
        send(post(named("ping", "1", "later\\n" + "v".repeat(80)))),
        400,
        laterRevisionRefusal("1", "later " + "v".repeat(58) + "\u2026"));
    assertThat(library.untouched()).isTrue();
  }

  // A request whose client also writes parts of the body into headers.
  private static MockHttpServletRequest mirrored(String body, String header, List<String> lines) {
    MockHttpServletRequest request = post(body);
    lines.forEach(line -> request.addHeader(header, line));
    return request;
  }

  @Test
  void aMirroredMethodHasToStandThereOnceAndToBeTheOneOfTheBody() throws Exception {
    Map<String, String> bodies =
        Map.of(
            "ping",
            PING,
            "tools/list",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}",
            "tools/call",
            CALL,
            "initialize",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-06-18\"}}");
    for (Map.Entry<String, String> body : bodies.entrySet()) {
      String method = body.getKey();
      assertThat(send(mirrored(body.getValue(), "mcp-method", List.of(method))).status())
          .as(method)
          .isEqualTo(200);
      for (List<String> lines :
          List.of(
              List.of("resources/list"),
              List.of(""),
              List.of(method.toUpperCase(Locale.ROOT)),
              List.of(method + ", " + method),
              List.of(method, method),
              List.of(method, "resources/list"),
              List.of("resources/list", method))) {
        assertJson(
            send(mirrored(body.getValue(), "Mcp-Method", lines)),
            400,
            refusal("1", -32020, "Mcp-Method header does not match request method"));
      }
    }
    assertThat(library.requests).as("only what fitted").hasSize(bodies.size());

    String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    assertJson(
        send(mirrored(notification, "Mcp-Method", List.of("tools/call"))),
        400,
        refusal(null, -32020, "Mcp-Method header does not match request method"));
    assertThat(library.notifications).isEmpty();
    assertEmpty(
        send(mirrored(notification, "Mcp-Method", List.of("notifications/initialized"))), 202);
  }

  @Test
  void aMirroredToolNameHasToStandThereOnceAndToBeTheOneOfTheBody() throws Exception {
    for (String fitting : List.of("some_tool", "=?base64?c29tZV90b29s?=")) {
      assertThat(send(mirrored(CALL, "mcp-name", List.of(fitting))).status())
          .as(fitting)
          .isEqualTo(200);
    }
    assertThat(library.requests).hasSize(2);

    String sentence = "Mcp-Name header does not match request name/uri";
    for (List<String> lines :
        List.of(
            List.of("other_tool"),
            List.of(""),
            List.of("SOME_TOOL"),
            List.of("some_tool, some_tool"),
            List.of("=?base64?b3RoZXJfdG9vbA==?="),
            List.of("=?base64?not base64?="),
            List.of("some_tool", "some_tool"),
            List.of("some_tool", "other_tool"),
            List.of("other_tool", "some_tool"))) {
      assertJson(send(mirrored(CALL, "Mcp-Name", lines)), 400, refusal("1", -32020, sentence));
    }
    assertJson(
        send(
            mirrored(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{}}",
                "Mcp-Name",
                List.of("some_tool"))),
        400,
        refusal("1", -32020, sentence));
    assertThat(library.requests).as("nothing of these ran").hasSize(2);

    assertThat(send(mirrored(PING, "Mcp-Name", List.of("any", "thing"))).status())
        .as("only a call has a name to compare")
        .isEqualTo(200);
  }

  @Test
  void aBodyWithTheRequestMetadataOfTheCurrentRevisionNeverReachesTheLibrary() throws Exception {
    String meta = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"}";
    for (String method :
        List.of("tools/call", "tools/list", "initialize", "ping", "server/discover")) {
      Answer answer =
          send(
              post(
                  "{\"jsonrpc\":\"2.0\",\"id\":\"m\",\"method\":\""
                      + method
                      + "\",\"params\":{\"name\":\"t\",\"arguments\":{},"
                      + meta
                      + "}}"));

      assertJson(answer, 400, refusal("\"m\"", -32020, "Missing required header: Mcp-Method"));
    }
    assertJson(
        send(
            post(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{"
                    + meta
                    + "}}")),
        400,
        refusal(null, -32020, "Missing required header: Mcp-Method"));
    assertThat(library.untouched()).isTrue();
  }
}
