package org.fluxgate.studio.mcp.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A plain HTTP client for tests of the started application. It sends the requests of the 2026 07 28
 * protocol revision with the headers a well behaved client sends, and it can send any other request
 * exactly as a test spells it. It follows no rule of the protocol by itself, so a test can leave a
 * header out or change it.
 */
public final class McpTestClient {

  public static final String MODERN = "2026-07-28";
  public static final JsonMapper JSON = JsonMapper.builder().build();

  private static final AtomicLong IDS = new AtomicLong(1);
  private static final HttpClient HTTP =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .followRedirects(HttpClient.Redirect.NEVER)
          .connectTimeout(Duration.ofSeconds(5))
          .build();

  private final int port;

  public McpTestClient(int port) {
    this.port = port;
  }

  public int port() {
    return port;
  }

  /** The address of the application without a path. */
  public String baseUrl() {
    return "http://127.0.0.1:" + port;
  }

  /** One HTTP answer with helpers for the parts of a JSON RPC message. */
  public record Reply(int status, HttpHeaders headers, String body) {

    public String header(String name) {
      return headers.firstValue(name).orElse(null);
    }

    public List<String> headerValues(String name) {
      return headers.allValues(name);
    }

    public JsonNode json() {
      return JSON.readTree(body);
    }

    public JsonNode result() {
      return json().path("result");
    }

    public JsonNode error() {
      return json().path("error");
    }

    public JsonNode structured() {
      return result().path("structuredContent");
    }

    public boolean toolError() {
      return result().path("isError").asBoolean(false);
    }

    /** The text of the first content block of a tool result. */
    public String text() {
      return result().path("content").path(0).path("text").asString("");
    }

    /** The error object of a tool error, read from the JSON inside its one text block. */
    public JsonNode toolErrorObject() {
      return JSON.readTree(text()).path("error");
    }

    /** The code of a tool error, or an empty text when the result is no tool error. */
    public String toolErrorCode() {
      return toolError() ? toolErrorObject().path("code").asString("") : "";
    }
  }

  /** The request metadata that every request of the modern revision carries in its body. */
  public static ObjectNode meta() {
    ObjectNode meta = JSON.createObjectNode();
    meta.put("io.modelcontextprotocol/protocolVersion", MODERN);
    meta.putObject("io.modelcontextprotocol/clientCapabilities");
    ObjectNode client = meta.putObject("io.modelcontextprotocol/clientInfo");
    client.put("name", "studio-mcp-test");
    client.put("version", "0.0.1");
    return meta;
  }

  /** A JSON RPC request of the modern revision. The params may be null. */
  public static ObjectNode request(String method, ObjectNode params) {
    ObjectNode request = JSON.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", IDS.getAndIncrement());
    request.put("method", method);
    ObjectNode body = params == null ? JSON.createObjectNode() : params.deepCopy();
    body.set("_meta", meta());
    request.set("params", body);
    return request;
  }

  /** The headers a well behaved modern client sends for the request, with the bearer if given. */
  public static Map<String, String> headers(ObjectNode request, String bearer) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "application/json");
    headers.put("Accept", "application/json, text/event-stream");
    headers.put("MCP-Protocol-Version", MODERN);
    headers.put("Mcp-Method", request.path("method").asString(""));
    JsonNode name = request.path("params").path("name");
    if (name.isString()) {
      headers.put("Mcp-Name", name.asString());
    }
    if (bearer != null) {
      headers.put("Authorization", "Bearer " + bearer);
    }
    return headers;
  }

  public Reply discover(String bearer) {
    return modern(bearer, "server/discover", null, Map.of());
  }

  public Reply listTools(String bearer) {
    return modern(bearer, "tools/list", null, Map.of());
  }

  public Reply callTool(String bearer, String tool, Map<String, Object> arguments) {
    return callTool(bearer, tool, arguments, Map.of());
  }

  public Reply callTool(
      String bearer, String tool, Map<String, Object> arguments, Map<String, String> extra) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", JSON.valueToTree(arguments));
    return modern(bearer, "tools/call", params, extra);
  }

  /** Sends a well formed modern request to the endpoint. Extra headers win over the usual ones. */
  public Reply modern(String bearer, String method, ObjectNode params, Map<String, String> extra) {
    ObjectNode request = request(method, params);
    Map<String, String> headers = headers(request, bearer);
    headers.putAll(extra);
    return send("POST", "/mcp", headers, request.toString());
  }

  /** The body of a well formed tools list request, for tests that send it in their own way. */
  public static String listToolsBody() {
    return request("tools/list", null).toString();
  }

  /** Sends any request with the JDK client. The path is used as written. */
  public Reply send(String method, String path, Map<String, String> headers, String body) {
    HttpRequest.BodyPublisher publisher =
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
    return send(method, path, headers, publisher);
  }

  public Reply send(
      String method, String path, Map<String, String> headers, HttpRequest.BodyPublisher body) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(baseUrl() + path)).timeout(Duration.ofSeconds(60));
    headers.forEach(builder::header);
    builder.method(method, body);
    try {
      HttpResponse<String> response =
          HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      return new Reply(response.statusCode(), response.headers(), response.body());
    } catch (IOException e) {
      throw new IllegalStateException("HTTP exchange failed for " + method + " " + path, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("HTTP exchange was interrupted", e);
    }
  }

  public Reply get(String path, Map<String, String> headers) {
    return send("GET", path, headers, (String) null);
  }

  /** One answer that was read from a socket. Header names are compared without case. */
  public record RawReply(int status, Map<String, List<String>> headers, String body) {

    public String header(String name) {
      List<String> values = headers.get(name.toLowerCase(java.util.Locale.ROOT));
      return values == null || values.isEmpty() ? null : values.get(0);
    }

    public JsonNode json() {
      return JSON.readTree(body);
    }
  }

  /**
   * Writes a request by hand on a socket, so that the request target and the Host header are sent
   * exactly as given. The JDK client would normalize the first and refuses to set the second. The
   * connection is closed after the answer.
   */
  public RawReply raw(String method, String target, Map<String, String> headers, String body) {
    byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
    StringBuilder head = new StringBuilder();
    head.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
    boolean hostGiven = headers.keySet().stream().anyMatch(name -> name.equalsIgnoreCase("Host"));
    if (!hostGiven) {
      head.append("Host: 127.0.0.1:").append(port).append("\r\n");
    }
    headers.forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
    if (body != null) {
      head.append("Content-Length: ").append(payload.length).append("\r\n");
    }
    head.append("Connection: close\r\n\r\n");
    try (Socket socket = new Socket("127.0.0.1", port)) {
      socket.setSoTimeout(20_000);
      OutputStream out = socket.getOutputStream();
      out.write(head.toString().getBytes(StandardCharsets.UTF_8));
      out.write(payload);
      out.flush();
      return parse(socket.getInputStream());
    } catch (IOException e) {
      throw new IllegalStateException("Raw exchange failed for " + method + " " + target, e);
    }
  }

  private static RawReply parse(InputStream in) throws IOException {
    String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    int split = text.indexOf("\r\n\r\n");
    String head = split < 0 ? text : text.substring(0, split);
    String body = split < 0 ? "" : text.substring(split + 4);
    String[] lines = head.split("\r\n");
    String[] statusLine = lines[0].split(" ", 3);
    int status = statusLine.length > 1 ? Integer.parseInt(statusLine[1]) : -1;
    Map<String, List<String>> headers = new LinkedHashMap<>();
    for (int i = 1; i < lines.length; i++) {
      int colon = lines[i].indexOf(':');
      if (colon > 0) {
        headers
            .computeIfAbsent(
                lines[i].substring(0, colon).toLowerCase(java.util.Locale.ROOT),
                ignored -> new java.util.ArrayList<>())
            .add(lines[i].substring(colon + 1).trim());
      }
    }
    if ("chunked".equalsIgnoreCase(first(headers, "transfer-encoding"))) {
      body = unchunk(body);
    }
    return new RawReply(status, headers, body);
  }

  private static String first(Map<String, List<String>> headers, String name) {
    List<String> values = headers.get(name);
    return values == null || values.isEmpty() ? null : values.get(0);
  }

  private static String unchunk(String body) {
    StringBuilder plain = new StringBuilder();
    int position = 0;
    while (position < body.length()) {
      int lineEnd = body.indexOf("\r\n", position);
      if (lineEnd < 0) {
        break;
      }
      int size = Integer.parseInt(body.substring(position, lineEnd).trim(), 16);
      if (size == 0) {
        break;
      }
      plain.append(body, lineEnd + 2, lineEnd + 2 + size);
      position = lineEnd + 2 + size + 2;
    }
    return plain.toString();
  }
}
