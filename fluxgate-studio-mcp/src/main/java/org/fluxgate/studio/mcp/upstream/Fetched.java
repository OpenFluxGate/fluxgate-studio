package org.fluxgate.studio.mcp.upstream;

import java.time.Instant;
import java.util.function.Function;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import tools.jackson.databind.node.ObjectNode;

/**
 * One successful answer of the Admin API together with where and when it was fetched. The value is
 * first the JSON tree and then, after mapping, the few fields that a tool may use.
 */
public record Fetched<T>(T value, String source, Instant fetchedAt, int status) {

  /**
   * Maps the value. A tool failure raised by the mapping, such as a missing field, gets the status
   * of this answer for the call log.
   */
  public <R> Fetched<R> map(Function<? super T, ? extends R> mapping) {
    try {
      return new Fetched<>(mapping.apply(value), source, fetchedAt, status);
    } catch (ToolFailure failure) {
      throw failure.withUpstreamStatus(status);
    }
  }

  /** The origin block for a result that was built from this answer. */
  public ResultMeta meta() {
    return ResultMeta.of(source, fetchedAt);
  }

  /** The result of a tool whose payload was built from this answer. */
  public ToolResult result(ObjectNode payload) {
    return new ToolResult(payload, meta(), status);
  }
}
