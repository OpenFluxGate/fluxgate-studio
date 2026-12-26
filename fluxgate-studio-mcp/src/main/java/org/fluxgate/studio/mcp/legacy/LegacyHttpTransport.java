package org.fluxgate.studio.mcp.legacy;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import io.modelcontextprotocol.server.transport.HeaderAccessor;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.fluxgate.studio.mcp.context.CallContext;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Message;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Notification;
import org.fluxgate.studio.mcp.legacy.LegacyMessages.Request;
import org.fluxgate.studio.mcp.ops.ToolCallLog;
import org.fluxgate.studio.mcp.tool.ToolRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The HTTP side of the server for older protocol revisions. It takes one POST with one message and
 * gives one answer. A request gets one JSON document, a notification gets status 202 without a
 * body. There is no session, no event stream and nothing that outlives a request. It is written
 * here and not taken from the starter, because the transport of the starter for these revisions
 * answers a message it cannot read with a whole exception as the body, stack trace included, and
 * writes the message into the log. This one reads the body up to the limit for request bodies, lets
 * the reader of messages check it, and hands the protocol library only what that reader built. The
 * library never gets the id of a client either. It gets a fixed id, and the id of the client is put
 * into the answer here. So nothing that a client sent reaches a log line of the library as it came.
 * What the library says about an internal error, an unknown method or an unknown tool is replaced
 * by a fixed sentence.
 */
final class LegacyHttpTransport implements McpStatelessServerTransport {

  private static final Logger log = LoggerFactory.getLogger(LegacyHttpTransport.class);

  /** The id that the protocol library sees for every request. */
  private static final Integer LIBRARY_ID = 0;

  /** The notifications that the protocol library has a handler for. Every other one is dropped. */
  private static final Set<String> LIBRARY_NOTIFICATIONS =
      Set.of(
          McpSchema.METHOD_NOTIFICATION_INITIALIZED,
          McpSchema.METHOD_NOTIFICATION_ROOTS_LIST_CHANGED);

  private final JsonMapper mapper;
  private final ServerHttpHeaderValidator headerValidator;
  private final McpTransportContextExtractor<ServerRequest> contextExtractor;
  private final int maxRequestBytes;
  private final ToolCallLog callLog;
  private volatile McpStatelessServerHandler handler;
  private volatile boolean closing;

  LegacyHttpTransport(
      JsonMapper mapper,
      ServerHttpHeaderValidator headerValidator,
      McpTransportContextExtractor<ServerRequest> contextExtractor,
      int maxRequestBytes,
      ToolCallLog callLog) {
    this.mapper = mapper;
    this.headerValidator = headerValidator;
    this.contextExtractor = contextExtractor;
    this.maxRequestBytes = maxRequestBytes;
    this.callLog = callLog;
  }

  /** Called by the server of the protocol library when it is built. */
  @Override
  public void setMcpHandler(McpStatelessServerHandler mcpHandler) {
    this.handler = mcpHandler;
  }

  @Override
  public Mono<Void> closeGracefully() {
    return Mono.fromRunnable(() -> closing = true);
  }

  /**
   * Answers one POST. Authentication, the scope check and the token exchange have run in the
   * filters in front, so the caller and the upstream access wait on the request.
   */
  ServerResponse handle(ServerRequest request) {
    McpStatelessServerHandler library = handler;
    if (closing || library == null) {
      return ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE).build();
    }
    try {
      headerValidator.validate(new RequestHeaders(request));
    } catch (ServerTransportSecurityException refused) {
      return ServerResponse.status(refused.getStatusCode()).build();
    }
    if (!announcesJson(request)) {
      return ServerResponse.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
    }
    byte[] body;
    try {
      body = read(request.servletRequest());
    } catch (BodyTooLarge tooLarge) {
      return ServerResponse.status(HttpStatus.CONTENT_TOO_LARGE).build();
    } catch (IOException unreadable) {
      return ServerResponse.badRequest().build();
    }
    Message message;
    try {
      message = LegacyMessages.parse(mapper, body);
      // Not inside the methods below. The firewall refuses a header at the moment it is read, and
      // that refusal holds text of the sender, so it must not meet the code that logs a failure.
      LegacyHeaders.check(request, message, protocolVersions());
    } catch (LegacyRefusal refusal) {
      return refuse(refusal);
    }
    return switch (message) {
      case Request call -> answer(library, request, call);
      case Notification notification -> accept(library, request, notification);
    };
  }

  private ServerResponse answer(
      McpStatelessServerHandler library, ServerRequest request, Request call) {
    try {
      McpTransportContext context = contextExtractor.extract(request);
      return json(HttpStatus.OK.value(), envelope(call, run(library, context, call), context));
    } catch (LegacyRefusal refusal) {
      return refuse(refusal);
    } catch (RuntimeException failure) {
      log.error("The server for older protocol revisions failed to answer a request", failure);
      return refuse(LegacyRefusal.internalError(call.id()));
    }
  }

  private JSONRPCResponse run(
      McpStatelessServerHandler library, McpTransportContext context, Request call) {
    Object params = LegacyMessages.libraryParams(mapper, call, protocolVersions());
    return library
        .handleRequest(
            context,
            new McpSchema.JSONRPCRequest(
                McpSchema.JSONRPC_VERSION, call.method(), LIBRARY_ID, params))
        .contextWrite(reactor -> reactor.put(McpTransportContext.KEY, context))
        .block();
  }

  private ServerResponse accept(
      McpStatelessServerHandler library, ServerRequest request, Notification notification) {
    try {
      if (LIBRARY_NOTIFICATIONS.contains(notification.method())) {
        McpTransportContext context = contextExtractor.extract(request);
        library
            .handleNotification(
                context,
                new McpSchema.JSONRPCNotification(
                    McpSchema.JSONRPC_VERSION, notification.method(), null))
            .contextWrite(reactor -> reactor.put(McpTransportContext.KEY, context))
            .block();
      }
      return ServerResponse.accepted().build();
    } catch (RuntimeException failure) {
      log.error("The server for older protocol revisions failed to take a notification", failure);
      return ServerResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }
  }

  private static boolean announcesJson(ServerRequest request) {
    try {
      return request
          .headers()
          .contentType()
          .filter(MediaType.APPLICATION_JSON::equalsTypeAndSubtype)
          .isPresent();
    } catch (InvalidMediaTypeException unreadable) {
      return false;
    }
  }

  // The size filter in front counts the same limit. This count holds when the filter is not there.
  private byte[] read(HttpServletRequest request) throws IOException {
    InputStream in = request.getInputStream();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int count;
    while ((count = in.read(buffer)) != -1) {
      if (bytes.size() + count > maxRequestBytes) {
        throw new BodyTooLarge();
      }
      bytes.write(buffer, 0, count);
    }
    return bytes.toByteArray();
  }

  /**
   * The answer of the protocol library with the id that the client sent. A result and an error that
   * the library chose on purpose pass as they are, except for the errors that get an own sentence.
   */
  private ObjectNode envelope(Request call, JSONRPCResponse answer, McpTransportContext context) {
    if (answer == null) {
      throw new IllegalStateException("The protocol library gave no answer");
    }
    JSONRPCResponse.JSONRPCError error = answer.error();
    if (error != null) {
      refuseInOwnWords(call, error.code(), context);
    }
    ObjectNode envelope = mapper.createObjectNode();
    envelope.put("jsonrpc", McpSchema.JSONRPC_VERSION);
    envelope.set("id", call.id());
    if (error == null) {
      envelope.putPOJO("result", answer.result());
      return envelope;
    }
    ObjectNode shown = envelope.putObject("error");
    shown.put("code", error.code());
    shown.put("message", error.message());
    if (error.data() != null) {
      shown.putPOJO("data", error.data());
    }
    return envelope;
  }

  /**
   * An internal error of the library carries the text of an exception, for an unknown method it
   * repeats the client, and for an unknown tool it names a tool that nobody asked for. The params
   * of a call were checked before, so there the library can only complain about the name. Such a
   * call never reaches the runner, so its line in the call log is written here.
   */
  private void refuseInOwnWords(Request call, int code, McpTransportContext context) {
    if (code == ErrorCodes.INTERNAL_ERROR) {
      throw LegacyRefusal.internalError(call.id());
    }
    if (code == ErrorCodes.METHOD_NOT_FOUND) {
      throw LegacyRefusal.unknownMethod(call.id());
    }
    if (code == ErrorCodes.INVALID_PARAMS && McpSchema.METHOD_TOOLS_CALL.equals(call.method())) {
      callLog.recordUnknownTool(
          LegacyMessages.toolName(call),
          CallContext.caller(context).orElse(null),
          ToolRunner.GENERATION_LEGACY);
      throw LegacyRefusal.unknownTool(call.id());
    }
  }

  private ServerResponse refuse(LegacyRefusal refusal) {
    ObjectNode envelope = mapper.createObjectNode();
    envelope.put("jsonrpc", McpSchema.JSONRPC_VERSION);
    if (refusal.id() != null) {
      envelope.set("id", refusal.id());
    }
    ObjectNode shown = envelope.putObject("error");
    shown.put("code", refusal.code());
    shown.put("message", refusal.getMessage());
    if (refusal.data() != null) {
      shown.putPOJO("data", refusal.data());
    }
    return json(refusal.status(), envelope);
  }

  private ServerResponse json(int status, ObjectNode document) {
    return ServerResponse.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(mapper.writeValueAsBytes(document));
  }

  /** Thrown by the reader of the body at the moment the body passes the limit. */
  private static final class BodyTooLarge extends IOException {

    private static final long serialVersionUID = 1L;
  }

  /** The headers of a request in the form that the header validator reads. */
  private record RequestHeaders(ServerRequest request) implements HeaderAccessor {

    @Override
    public List<String> getHeader(String name) {
      return request.headers().header(name);
    }

    @Override
    public List<String> getHeaderNames() {
      return List.copyOf(request.headers().asHttpHeaders().headerNames());
    }
  }
}
