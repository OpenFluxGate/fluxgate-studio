package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.modern.McpSchema.UnsupportedProtocolVersionData;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import java.util.List;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import tools.jackson.databind.JsonNode;

/**
 * An answer that the transport for older protocol revisions gives by itself, without asking the
 * protocol library. It holds the HTTP status, the JSON RPC error code, a fixed sentence and the id
 * of the request when the request had a usable one. Nothing a client sent is ever part of the
 * sentence, so an answer of this kind cannot carry text of a client or of the inside of the server.
 * Only the refusal of a later client has data, which repeats the asked revision after cleaning.
 */
final class LegacyRefusal extends RuntimeException {

  static final String PARSE_ERROR = "Parse error";
  static final String INVALID_MESSAGE = "Invalid JSON-RPC message";
  static final String BATCH = "JSON-RPC batches are not supported";
  static final String NOT_A_REQUEST = "The server accepts either requests or notifications";
  static final String UNSUPPORTED_VERSION = "Unsupported MCP-Protocol-Version header";
  static final String UNKNOWN_REVISION = "Unsupported protocol version";
  static final String MODERN_WITHOUT_HEADERS = "Missing required header: Mcp-Method";
  static final String MODERN_UNDER_OLDER_REVISION =
      "MCP-Protocol-Version header does not match _meta protocol version";
  static final String OTHER_METHOD = "Mcp-Method header does not match request method";
  static final String OTHER_NAME = "Mcp-Name header does not match request name/uri";
  static final String INVALID_PARAMS = "Invalid params";
  static final String UNKNOWN_CURSOR = "Unknown cursor";
  static final String UNKNOWN_TOOL = "Unknown tool";
  static final String UNKNOWN_METHOD = "Method not found";
  static final String INTERNAL_ERROR = "Internal error";

  /** The code of the revision of 2026 07 28 for headers that do not fit the body. */
  static final int HEADER_MISMATCH =
      io.modelcontextprotocol.modern.McpSchema.ErrorCodes.HEADER_MISMATCH;

  /** The code of the revision of 2026 07 28 for a revision that is not served. */
  static final int UNSUPPORTED_PROTOCOL_VERSION =
      io.modelcontextprotocol.modern.McpSchema.ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION;

  private static final int SHOWN_REVISION_LIMIT = 64;
  private static final long serialVersionUID = 1L;
  private static final int BAD_REQUEST = 400;
  private static final int OK = 200;

  private final int status;
  private final int code;
  private final transient JsonNode id;
  private final transient UnsupportedProtocolVersionData data;

  private LegacyRefusal(int status, int code, String sentence, JsonNode id) {
    this(status, code, sentence, id, null);
  }

  private LegacyRefusal(
      int status, int code, String sentence, JsonNode id, UnsupportedProtocolVersionData data) {
    super(sentence, null, false, false);
    this.status = status;
    this.code = code;
    this.id = id;
    this.data = data;
  }

  /** The body is not one JSON document. */
  static LegacyRefusal parseError() {
    return new LegacyRefusal(BAD_REQUEST, ErrorCodes.PARSE_ERROR, PARSE_ERROR, null);
  }

  /** The body is JSON but no request and no notification of the protocol. */
  static LegacyRefusal invalidMessage(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, ErrorCodes.INVALID_REQUEST, INVALID_MESSAGE, id);
  }

  /** The body is an array of messages. */
  static LegacyRefusal batch() {
    return new LegacyRefusal(BAD_REQUEST, ErrorCodes.INVALID_REQUEST, BATCH, null);
  }

  /** The body is a response. This server never asks a client anything. */
  static LegacyRefusal notARequest() {
    return new LegacyRefusal(BAD_REQUEST, ErrorCodes.INVALID_REQUEST, NOT_A_REQUEST, null);
  }

  /** The version header names a revision that this transport does not serve. */
  static LegacyRefusal unsupportedVersion(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, ErrorCodes.INVALID_REQUEST, UNSUPPORTED_VERSION, id);
  }

  /**
   * The body has request metadata that names another revision than the one of 2026 07 28, which is
   * the way of a later client. It gets the answer of the other transport, so that it learns which
   * revision it can use.
   */
  static LegacyRefusal unknownRevision(JsonNode id, String revision) {
    return new LegacyRefusal(
        BAD_REQUEST,
        UNSUPPORTED_PROTOCOL_VERSION,
        UNKNOWN_REVISION,
        id,
        new UnsupportedProtocolVersionData(
            List.of(LegacyHeaders.MODERN_REVISION),
            TextSanitizer.clean(revision, SHOWN_REVISION_LIMIT)));
  }

  /**
   * The body has the request metadata of the revision of 2026 07 28 but came without its headers.
   * The answer is the one that the transport of that revision gives for the same request.
   */
  static LegacyRefusal modernWithoutHeaders(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, HEADER_MISMATCH, MODERN_WITHOUT_HEADERS, id);
  }

  /** The body has the request metadata of the revision of 2026 07 28 under an older revision. */
  static LegacyRefusal modernUnderOlderRevision(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, HEADER_MISMATCH, MODERN_UNDER_OLDER_REVISION, id);
  }

  /** The method header stands there twice or does not name the method of the body. */
  static LegacyRefusal otherMethodInHeader(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, HEADER_MISMATCH, OTHER_METHOD, id);
  }

  /** The name header stands there twice, cannot be read or does not name the tool of the body. */
  static LegacyRefusal otherNameInHeader(JsonNode id) {
    return new LegacyRefusal(BAD_REQUEST, HEADER_MISMATCH, OTHER_NAME, id);
  }

  /** The params of a known method have the wrong form. The request itself was understood. */
  static LegacyRefusal invalidParams(JsonNode id) {
    return new LegacyRefusal(OK, ErrorCodes.INVALID_PARAMS, INVALID_PARAMS, id);
  }

  /** The list of tools has one page, so a cursor can only be one that this server never gave. */
  static LegacyRefusal unknownCursor(JsonNode id) {
    return new LegacyRefusal(OK, ErrorCodes.INVALID_PARAMS, UNKNOWN_CURSOR, id);
  }

  /** The call names no tool of this server. */
  static LegacyRefusal unknownTool(JsonNode id) {
    return new LegacyRefusal(OK, ErrorCodes.INVALID_PARAMS, UNKNOWN_TOOL, id);
  }

  /** The protocol has no such method, or this server does not offer it. */
  static LegacyRefusal unknownMethod(JsonNode id) {
    return new LegacyRefusal(OK, ErrorCodes.METHOD_NOT_FOUND, UNKNOWN_METHOD, id);
  }

  /** Something failed inside the server. The cause is in the log and never in the answer. */
  static LegacyRefusal internalError(JsonNode id) {
    return new LegacyRefusal(OK, ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR, id);
  }

  int status() {
    return status;
  }

  int code() {
    return code;
  }

  /** The id of the refused request as the client sent it, or null when there is none to name. */
  JsonNode id() {
    return id;
  }

  /** The data of the error, or null when the code and the sentence say it all. */
  UnsupportedProtocolVersionData data() {
    return data;
  }
}
