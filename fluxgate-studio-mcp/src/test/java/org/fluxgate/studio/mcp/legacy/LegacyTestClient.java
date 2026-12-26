package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sends what a client of an older protocol revision sends. Such a client opens with a handshake,
 * puts no method header on a request, and names its revision in the version header only after the
 * handshake. The requests go through the plain client of the other tests, so a test can change any
 * header or send any body. Nothing in here follows a rule of the protocol by itself.
 */
final class LegacyTestClient {

  /** The revision that the tests use when the revision is not the subject of the test. */
  static final String REVISION = "2025-06-18";

  static final String JSON_TYPE = "application/json";

  /** The fixed sentences of the transport, as a client reads them. */
  static final String PARSE_ERROR = "Parse error";

  static final String INVALID_MESSAGE = "Invalid JSON-RPC message";
  static final String BATCH = "JSON-RPC batches are not supported";
  static final String NOT_A_REQUEST = "The server accepts either requests or notifications";
  static final String UNSUPPORTED_VERSION = "Unsupported MCP-Protocol-Version header";
  static final String MISSING_METHOD_HEADER = "Missing required header: Mcp-Method";
  static final String UNKNOWN_TOOL = "Unknown tool";
  static final String UNKNOWN_METHOD = "Method not found";

  static final JsonMapper JSON = McpTestClient.JSON;

  private static final AtomicLong IDS = new AtomicLong(5_000);

  private final McpTestClient http;

  LegacyTestClient(int port) {
    this.http = new McpTestClient(port);
  }

  /** The plain client, for requests of the revision of 2026 07 28 in the same test. */
  McpTestClient modern() {
    return http;
  }

  /** The headers of an older client. A null revision leaves the version header out. */
  static Map<String, String> headers(String bearer, String revision) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", JSON_TYPE);
    headers.put("Accept", "application/json, text/event-stream");
    if (revision != null) {
      headers.put("MCP-Protocol-Version", revision);
    }
    if (bearer != null) {
      headers.put("Authorization", "Bearer " + bearer);
    }
    return headers;
  }

  /** A request with a fresh id. Null params are left out. */
  static ObjectNode request(String method, ObjectNode params) {
    ObjectNode request = JSON.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", IDS.getAndIncrement());
    request.put("method", method);
    if (params != null) {
      request.set("params", params);
    }
    return request;
  }

  static ObjectNode notification(String method) {
    ObjectNode notification = JSON.createObjectNode();
    notification.put("jsonrpc", "2.0");
    notification.put("method", method);
    return notification;
  }

  /** The first request of a client, which asks for a revision and names itself. */
  static ObjectNode initializeRequest(String revision) {
    ObjectNode params = JSON.createObjectNode();
    params.put("protocolVersion", revision);
    params.putObject("capabilities").putObject("elicitation");
    ObjectNode client = params.putObject("clientInfo");
    client.put("name", "studio-mcp-legacy-test");
    client.put("title", "Studio MCP legacy test");
    client.put("version", "0.0.1");
    return request("initialize", params);
  }

  static ObjectNode callRequest(String tool, JsonNode arguments) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    if (arguments != null) {
      params.set("arguments", arguments);
    }
    return request("tools/call", params);
  }

  /** Sends a body with the headers of a client that finished its handshake. */
  Reply post(String bearer, String body) {
    return post(headers(bearer, REVISION), body);
  }

  Reply post(Map<String, String> headers, String body) {
    return http.send("POST", "/mcp", headers, body);
  }

  /** The handshake request. It carries no version header, as the first request of a client. */
  Reply initialize(String bearer, String revision) {
    return post(headers(bearer, null), initializeRequest(revision).toString());
  }

  Reply initialized(String bearer) {
    return post(bearer, notification("notifications/initialized").toString());
  }

  Reply listTools(String bearer) {
    return post(bearer, request("tools/list", null).toString());
  }

  Reply ping(String bearer) {
    return post(bearer, request("ping", null).toString());
  }

  Reply callTool(String bearer, String tool, Map<String, Object> arguments) {
    return post(bearer, callRequest(tool, JSON.valueToTree(arguments)).toString());
  }

  /** Sends the arguments as the JSON text spells them, so that a number keeps its form. */
  Reply callToolRaw(String bearer, String tool, String argumentsJson) {
    return post(bearer, callRequest(tool, JSON.readTree(argumentsJson)).toString());
  }

  /** The definition of a tool as the list of tools shows it to an older client. */
  JsonNode definition(String bearer, String tool) {
    for (JsonNode definition : listTools(bearer).result().path("tools")) {
      if (tool.equals(definition.path("name").asString())) {
        return definition;
      }
    }
    throw new AssertionError("The list of tools has no tool " + tool);
  }

  /**
   * Asserts a successful result and returns its payload. The answer is one JSON document, the text
   * block holds exactly the JSON of the structured content, and the payload follows the output
   * schema that the list of tools declares to an older client.
   */
  JsonNode assertSuccess(String bearer, String tool, Reply reply) {
    assertJsonAnswer(reply, 200);
    assertThat(reply.error().isMissingNode()).as("no protocol error").isTrue();
    assertThat(reply.result().path("isError").isBoolean()).as("isError is stated").isTrue();
    assertThat(reply.toolError()).as("no tool error, text %s", reply.text()).isFalse();
    JsonNode content = reply.result().path("content");
    assertThat(content).as("one content block").hasSize(1);
    assertThat(content.path(0).path("type").asString()).isEqualTo("text");
    JsonNode structured = reply.structured();
    assertThat(structured.isObject()).as("structured content is an object").isTrue();
    assertThat(reply.text()).as("the text block is the same JSON").isEqualTo(structured.toString());
    ToolAssertions.assertConforms(definition(bearer, tool).path("outputSchema"), structured);
    return structured;
  }

  /** An answer with a body is one JSON document, and no answer ever opens a session. */
  static void assertJsonAnswer(Reply reply, int status) {
    assertThat(reply.status()).as("HTTP status, body %s", reply.body()).isEqualTo(status);
    assertThat(reply.header("Content-Type")).isEqualTo(JSON_TYPE);
    assertStateless(reply);
    assertThat(reply.json().isObject()).as("one JSON object").isTrue();
  }

  static void assertStateless(Reply reply) {
    assertThat(reply.headerValues("Mcp-Session-Id")).as("no session").isEmpty();
    assertThat(reply.headerValues("Set-Cookie")).as("no cookie").isEmpty();
    assertThat(reply.header("Content-Type"))
        .as("no event stream")
        .isNotEqualTo("text/event-stream");
  }

  /**
   * Asserts an answer that the transport gave by itself. It has the fixed sentence, the id of the
   * request when one is given, no result, and nothing from inside the server.
   */
  static void assertRefusal(Reply reply, int status, int code, String sentence, JsonNode id) {
    assertJsonAnswer(reply, status);
    JsonNode body = reply.json();
    assertThat(body.path("jsonrpc").asString()).isEqualTo("2.0");
    assertThat(body.has("result")).as("no result").isFalse();
    assertThat(body.path("error").propertyNames()).containsExactly("code", "message");
    assertThat(body.path("error").path("code").asInt()).isEqualTo(code);
    assertThat(body.path("error").path("message").asString()).isEqualTo(sentence);
    if (id == null) {
      assertThat(body.has("id")).as("no id").isFalse();
    } else {
      assertThat(body.path("id").toString()).as("the id as it was sent").isEqualTo(id.toString());
    }
    ToolAssertions.assertNoLeak(reply);
  }

  /** The answer names the request it belongs to, with the id exactly as the request spelled it. */
  static void assertSameId(Reply reply, JsonNode request) {
    assertThat(reply.json().path("id").toString())
        .as("the id as it was sent")
        .isEqualTo(request.path("id").toString());
  }
}
