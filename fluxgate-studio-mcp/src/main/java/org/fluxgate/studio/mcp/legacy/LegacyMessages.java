package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.modern.McpSchema.MetaKeys;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.text.QuotedText;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads the body of a request of an older protocol revision and decides what it is, before the
 * protocol library sees anything of it. The library of this generation answers a message it cannot
 * map with the text of its own exception, and it writes parts of a message into the log as they
 * came. So the envelope is checked here, and the library gets params that were built here from
 * checked values and that it can always map. Everything that does not fit is refused with a fixed
 * sentence.
 */
final class LegacyMessages {

  /** Longest text of a client that is handed on for a log line of the protocol library. */
  static final int LOGGED_TEXT_LIMIT = 64;

  private static final TypeReference<LinkedHashMap<String, Object>> ARGUMENTS =
      new TypeReference<>() {};

  private LegacyMessages() {}

  /** What a body turned out to be. The params are an object or null. */
  sealed interface Message permits Request, Notification {

    /** The node that the client sent, or null for a message without an id. */
    JsonNode id();

    String method();

    ObjectNode params();
  }

  /** A request. */
  record Request(JsonNode id, String method, ObjectNode params) implements Message {}

  /** A notification, which has no id and gets no answer in the protocol. */
  record Notification(String method, ObjectNode params) implements Message {

    @Override
    public JsonNode id() {
      return null;
    }
  }

  /**
   * Reads one message. The body must be UTF 8 and exactly one JSON object with the version text of
   * JSON RPC, a method that is a text, an id that is a text or a whole number when there is one,
   * and params that are an object when there are any. An array of messages is refused as a whole,
   * so nothing inside it ever runs.
   */
  static Message parse(JsonMapper mapper, byte[] body) {
    JsonNode root = tree(mapper, body);
    if (root.isArray()) {
      throw LegacyRefusal.batch();
    }
    if (!root.isObject()) {
      throw LegacyRefusal.invalidMessage(null);
    }
    JsonNode method = root.get("method");
    if (method == null) {
      throw root.has("result") || root.has("error")
          ? LegacyRefusal.notARequest()
          : LegacyRefusal.invalidMessage(null);
    }
    JsonNode id = root.get("id");
    JsonNode usableId = id != null && (id.isString() || id.isIntegralNumber()) ? id : null;
    JsonNode version = root.get("jsonrpc");
    JsonNode params = root.get("params");
    boolean versionFits =
        version != null
            && version.isString()
            && McpSchema.JSONRPC_VERSION.equals(version.asString());
    boolean idFits = id == null || usableId != null;
    boolean paramsFit = params == null || params.isNull() || params.isObject();
    if (!versionFits || !method.isString() || !idFits || !paramsFit) {
      throw LegacyRefusal.invalidMessage(usableId);
    }
    ObjectNode object = params instanceof ObjectNode given ? given : null;
    return id == null
        ? new Notification(method.asString(), object)
        : new Request(id, method.asString(), object);
  }

  // The JSON reader gets the decoded text, because from bytes it reads other encodings as well.
  private static JsonNode tree(JsonMapper mapper, byte[] body) {
    JsonNode root;
    try {
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
      root = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
    } catch (CharacterCodingException | JacksonException unreadable) {
      throw LegacyRefusal.parseError();
    }
    if (root == null || root.isMissingNode()) {
      throw LegacyRefusal.parseError();
    }
    return root;
  }

  /**
   * The revision that the request metadata names, or null when there is none. Such metadata came
   * with the revision of 2026 07 28. A body with it belongs to the other transport and must never
   * run here under the label of the older revisions.
   */
  static JsonNode revisionInMetadata(ObjectNode params) {
    return params != null && params.get("_meta") instanceof ObjectNode meta
        ? meta.get(MetaKeys.PROTOCOL_VERSION)
        : null;
  }

  /** The tool that a call names with a text, or null for any other name and any other message. */
  static String toolName(Message message) {
    if (!McpSchema.METHOD_TOOLS_CALL.equals(message.method()) || message.params() == null) {
      return null;
    }
    JsonNode name = message.params().get("name");
    return name != null && name.isString() ? name.asString() : null;
  }

  /**
   * The params that the protocol library gets for a request. Only three methods take params here.
   * For every other method the library gets none, because it either ignores them or does not know
   * the method at all.
   */
  static Object libraryParams(JsonMapper mapper, Request request, List<String> servedVersions) {
    return switch (request.method()) {
      case McpSchema.METHOD_INITIALIZE -> initialize(request, servedVersions);
      case McpSchema.METHOD_TOOLS_CALL -> toolCall(mapper, request);
      case McpSchema.METHOD_TOOLS_LIST -> toolList(request);
      default -> null;
    };
  }

  /**
   * The library only reads the asked revision. It writes the revision, the capabilities and the
   * client info into the log, so it gets no capabilities and every text of the client in the form
   * for a log line. The quotes also keep a revision that is not served from ever being equal to a
   * served one after the cleaning.
   */
  private static Map<String, Object> initialize(Request request, List<String> servedVersions) {
    ObjectNode params = request.params();
    JsonNode asked = params == null ? null : params.get("protocolVersion");
    if (asked == null
        || !asked.isString()
        || !objectOrAbsent(params.get("capabilities"))
        || !objectOrAbsent(params.get("clientInfo"))) {
      throw LegacyRefusal.invalidParams(request.id());
    }
    String version = asked.asString();
    JsonNode client = params.get("clientInfo");
    Map<String, Object> shaped = new LinkedHashMap<>();
    shaped.put("protocolVersion", servedVersions.contains(version) ? version : loggable(version));
    shaped.put("capabilities", Map.of());
    shaped.put(
        "clientInfo",
        Map.of("name", clientText(client, "name"), "version", clientText(client, "version")));
    return shaped;
  }

  /**
   * The name must be a text and the arguments an object, null or absent. What is inside the
   * arguments is not looked at here, because the runner checks it for every server alike.
   */
  private static Map<String, Object> toolCall(JsonMapper mapper, Request request) {
    String name = toolName(request);
    if (name == null || !objectOrAbsent(request.params().get("arguments"))) {
      throw LegacyRefusal.invalidParams(request.id());
    }
    Map<String, Object> shaped = new LinkedHashMap<>();
    shaped.put("name", name);
    if (request.params().get("arguments") instanceof ObjectNode arguments) {
      shaped.put("arguments", mapper.treeToValue(arguments, ARGUMENTS));
    }
    return shaped;
  }

  private static Object toolList(Request request) {
    JsonNode cursor = request.params() == null ? null : request.params().get("cursor");
    if (cursor != null && !cursor.isNull()) {
      throw LegacyRefusal.unknownCursor(request.id());
    }
    return null;
  }

  private static boolean objectOrAbsent(JsonNode node) {
    return node == null || node.isNull() || node.isObject();
  }

  private static String clientText(JsonNode client, String member) {
    JsonNode value = client == null ? null : client.get(member);
    return value != null && value.isString() ? loggable(value.asString()) : "";
  }

  private static String loggable(String text) {
    return QuotedText.of(text, LOGGED_TEXT_LIMIT);
  }
}
