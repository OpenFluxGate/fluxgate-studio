package org.fluxgate.studio.mcp.tool;

import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.context.UpstreamAccess;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the body of a tool gets for one call. The arguments are checked, the caller is
 * authenticated, and the upstream token is the one that was exchanged for this caller. The string
 * form holds no token.
 */
public final class ToolCall {

  private final ToolArguments arguments;
  private final Caller caller;
  private final UpstreamAccess.Granted upstream;
  private final JsonMapper mapper;

  public ToolCall(
      ToolArguments arguments, Caller caller, UpstreamAccess.Granted upstream, JsonMapper mapper) {
    this.arguments = arguments;
    this.caller = caller;
    this.upstream = upstream;
    this.mapper = mapper;
  }

  public ToolArguments arguments() {
    return arguments;
  }

  public Caller caller() {
    return caller;
  }

  /** The bearer for the Admin API. Pass it to a client method, never log it and never return it. */
  public String upstreamToken() {
    return upstream.token();
  }

  /** A new empty payload made by the JSON mapper of the MCP server. */
  public ObjectNode newPayload() {
    return mapper.createObjectNode();
  }

  @Override
  public String toString() {
    return "ToolCall[subject=" + caller.subject() + "]";
  }
}
