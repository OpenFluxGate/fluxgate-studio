package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.modern.server.transport.McpHeaderDecoder;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.function.Predicate;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Message;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Notification;
import org.springframework.web.servlet.function.ServerRequest;
import tools.jackson.databind.JsonNode;

/**
 * The headers of a request to the endpoint that both transports share. They tell which of the two
 * gets the request, and on the side of the older revisions they have to fit the body. The two rules
 * belong together. Without the second one something in front of this server that decides by the
 * headers could be shown one method while another one runs.
 */
final class LegacyHeaders {

  static final String MODERN_REVISION = "2026-07-28";

  private static final String VERSION = "MCP-Protocol-Version";
  private static final String METHOD = "Mcp-Method";
  private static final String NAME = "Mcp-Name";

  private LegacyHeaders() {}

  /**
   * True when the request belongs to the transport that serves the given older revisions. Without
   * the method header it does, unless the version header names the revision of 2026 07 28. An older
   * client may send the method header too. Then the version header must name one of the older
   * revisions, or it is not there yet and the method is the handshake.
   */
  static boolean fromOlderClient(ServerRequest request, List<String> servedRevisions) {
    String version = request.headers().firstHeader(VERSION);
    String method = request.headers().firstHeader(METHOD);
    if (method == null) {
      return !MODERN_REVISION.equals(version);
    }
    return version == null
        ? McpSchema.METHOD_INITIALIZE.equals(method)
        : servedRevisions.contains(version);
  }

  /**
   * What must hold before a message runs. A body that names a revision in its request metadata is
   * none of an older client. When it names another one than 2026 07 28 the client is a later one
   * and learns that first. The version header must name a served revision. The handshake is the
   * exception, because it names its revision in the body and the answer settles the revision. The
   * method header, and for a call the name header, must repeat what the body says.
   */
  static void check(ServerRequest request, Message message, List<String> servedRevisions) {
    ServerRequest.Headers headers = request.headers();
    JsonNode id = message.id();
    JsonNode named = LegacyMessages.revisionInMetadata(message.params());
    if (named != null && named.isString() && !MODERN_REVISION.equals(named.asString())) {
      throw LegacyRefusal.unknownRevision(id, named.asString());
    }
    if (!isHandshake(message) && !fits(headers.header(VERSION), servedRevisions::contains)) {
      throw LegacyRefusal.unsupportedVersion(id);
    }
    if (!fits(headers.header(METHOD), message.method()::equals)) {
      throw LegacyRefusal.otherMethodInHeader(id);
    }
    if (named != null) {
      throw headers.header(METHOD).isEmpty()
          ? LegacyRefusal.modernWithoutHeaders(id)
          : LegacyRefusal.modernUnderOlderRevision(id);
    }
    if (McpSchema.METHOD_TOOLS_CALL.equals(message.method())
        && !fits(headers.header(NAME), line -> namesTheTool(line, message))) {
      throw LegacyRefusal.otherNameInHeader(id);
    }
  }

  private static boolean isHandshake(Message message) {
    return McpSchema.METHOD_INITIALIZE.equals(message.method())
        && !(message instanceof Notification);
  }

  // An older client does not have to send these headers. One that is there must stand there once.
  private static boolean fits(List<String> lines, Predicate<String> rule) {
    return lines.isEmpty() || (lines.size() == 1 && rule.test(lines.get(0)));
  }

  private static boolean namesTheTool(String line, Message call) {
    String tool = LegacyMessages.toolName(call);
    return tool != null && tool.equals(McpHeaderDecoder.decodeValue(line));
  }
}
