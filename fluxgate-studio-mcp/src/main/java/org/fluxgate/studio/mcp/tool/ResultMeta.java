package org.fluxgate.studio.mcp.tool;

import java.time.Instant;
import java.util.Map;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The origin block that every payload carries under the member meta. It names the Admin API call as
 * method and path template, the time the answer was fetched, whether elements were left out, and
 * for tools with a time range the range that was used. The runner writes it into the payload.
 */
public record ResultMeta(String source, Instant fetchedAt, boolean truncated, Range range) {

  /** The time range of a monitoring result. The window is null for a range given by two times. */
  public record Range(Instant from, Instant to, String window) {}

  public ResultMeta {
    if (source == null || source.isBlank() || fetchedAt == null) {
      throw new IllegalArgumentException("The origin of a result needs a source and a time");
    }
  }

  public static ResultMeta of(String source, Instant fetchedAt) {
    return new ResultMeta(source, fetchedAt, false, null);
  }

  /** The same block with the flag that tells a reader that elements were left out. */
  public ResultMeta withTruncated(boolean value) {
    return new ResultMeta(source, fetchedAt, value, range);
  }

  /** The same block with a time range. Pass null as the window when none was used. */
  public ResultMeta withRange(Instant from, Instant to, String window) {
    return new ResultMeta(source, fetchedAt, truncated, new Range(from, to, window));
  }

  ObjectNode toNode() {
    ObjectNode node = JsonNodeFactory.instance.objectNode();
    node.put("source", source);
    node.put("fetchedAt", Times.iso(fetchedAt));
    node.put("truncated", truncated);
    if (range != null) {
      ObjectNode rangeNode = node.putObject("range");
      rangeNode.put("from", Times.iso(range.from()));
      rangeNode.put("to", Times.iso(range.to()));
      if (range.window() != null) {
        rangeNode.put("window", range.window());
      }
    }
    return node;
  }

  /** The schema of the block for a tool without a time range. */
  public static Map<String, Object> schema() {
    return Schemas.object(properties(), "source", "fetchedAt", "truncated");
  }

  /** The schema of the block for a tool with a time range. The text tells whose range it is. */
  public static Map<String, Object> schemaWithRange(String rangeDescription) {
    Map<String, Object> properties = properties();
    properties.put(
        "range",
        Schemas.object(
            rangeDescription,
            Schemas.properties(
                "from", Schemas.timestamp("Start of the range, included."),
                "to", Schemas.timestamp("End of the range, not included."),
                "window", Schemas.string("The window that was asked for, when one was used.")),
            "from",
            "to"));
    return Schemas.object(properties, "source", "fetchedAt", "truncated", "range");
  }

  private static Map<String, Object> properties() {
    return Schemas.properties(
        "source", Schemas.string("The Admin API call the data came from."),
        "fetchedAt", Schemas.timestamp("When this server fetched the data."),
        "truncated",
            Schemas.bool(
                "True when entries were left out of the main list of the result. What a single rule"
                    + " lost is marked on that rule."));
  }
}
