package org.fluxgate.studio.mcp.tool;

import java.util.function.UnaryOperator;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the body of a tool returns. The payload is a tree without the member meta. The runner adds
 * the origin block, applies the size limit and checks the payload against the output schema. The
 * status is the HTTP status of the Admin API answer and goes into the call log only.
 */
public record ToolResult(ObjectNode payload, ResultMeta meta, Integer upstreamStatus) {

  public ToolResult {
    if (payload == null || meta == null) {
      throw new IllegalArgumentException("A tool result needs a payload and its origin");
    }
  }

  /** The same result with a changed origin block, for example with a time range. */
  public ToolResult withMeta(UnaryOperator<ResultMeta> change) {
    return new ToolResult(payload, change.apply(meta), upstreamStatus);
  }
}
