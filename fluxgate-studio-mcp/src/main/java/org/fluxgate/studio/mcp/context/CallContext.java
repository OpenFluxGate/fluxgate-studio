package org.fluxgate.studio.mcp.context;

import io.modelcontextprotocol.common.McpTransportContext;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The two values that travel with a request in the transport context. Tools read the caller and the
 * upstream access through this class only, never from the security context or the request.
 */
public final class CallContext {

  static final String CALLER_KEY = "fluxgate.studio.mcp.caller";
  static final String UPSTREAM_ACCESS_KEY = "fluxgate.studio.mcp.upstreamAccess";

  private CallContext() {}

  /** Builds the transport context of one request. A null value is left out. */
  public static McpTransportContext of(Caller caller, UpstreamAccess upstreamAccess) {
    Map<String, Object> values = new HashMap<>();
    if (caller != null) {
      values.put(CALLER_KEY, caller);
    }
    if (upstreamAccess != null) {
      values.put(UPSTREAM_ACCESS_KEY, upstreamAccess);
    }
    return values.isEmpty() ? McpTransportContext.EMPTY : McpTransportContext.create(values);
  }

  /** The authenticated caller, or empty when the request carries none. */
  public static Optional<Caller> caller(McpTransportContext context) {
    Object value = context == null ? null : context.get(CALLER_KEY);
    return value instanceof Caller caller ? Optional.of(caller) : Optional.empty();
  }

  /** The outcome of the token exchange, or empty when no exchange ran for the request. */
  public static Optional<UpstreamAccess> upstreamAccess(McpTransportContext context) {
    Object value = context == null ? null : context.get(UPSTREAM_ACCESS_KEY);
    return value instanceof UpstreamAccess access ? Optional.of(access) : Optional.empty();
  }
}
