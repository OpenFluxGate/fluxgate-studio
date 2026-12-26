package org.fluxgate.studio.mcp.ops;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.fluxgate.studio.mcp.context.Caller;
import org.fluxgate.studio.mcp.text.QuotedText;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes one line per tool call on a logger of its own, so that operators can route or silence the
 * call log apart from everything else. The line holds pairs of a key and a value. It never holds a
 * token or anything of a result. Argument values are cleaned and cut, so a long value never appears
 * in full.
 */
public final class ToolCallLog {

  static final int VALUE_LIMIT = 64;
  static final int IDENTITY_LIMIT = 128;

  private static final Logger log = LoggerFactory.getLogger(ToolCallLog.class);

  /**
   * The facts of one finished call. The caller is null when the call carried none. The declared
   * names are the ones of the tool, the arguments are what the caller sent.
   */
  public record Entry(
      String tool,
      Caller caller,
      String generation,
      String outcome,
      Integer upstreamStatus,
      long durationMillis,
      int resultBytes,
      List<String> declaredNames,
      Map<String, Object> arguments) {}

  /** Writes the line. A failure in here must never fail the tool call. */
  public void record(Entry entry) {
    try {
      if (log.isInfoEnabled()) {
        log.info("{}", line(entry));
      }
    } catch (RuntimeException failure) {
      log.warn("A tool call could not be written to the call log");
    }
  }

  /**
   * Writes the line of a call that never reaches the runner, because it names no tool of this
   * server. The asked name is text of the caller. So it is shown as a value and never as the name
   * of the tool.
   */
  public void recordUnknownTool(String asked, Caller caller, String generation) {
    record(
        new Entry(
            "unknown",
            caller,
            generation,
            "unknown_tool",
            null,
            0,
            0,
            List.of("name"),
            Map.of("name", asked)));
  }

  static String line(Entry entry) {
    StringBuilder line = new StringBuilder(256);
    line.append("tool=").append(entry.tool());
    line.append(" subject=")
        .append(identity(entry.caller() == null ? null : entry.caller().subject()));
    line.append(" client=")
        .append(identity(entry.caller() == null ? null : entry.caller().clientId()));
    line.append(" generation=").append(entry.generation());
    line.append(" outcome=").append(entry.outcome());
    if (entry.upstreamStatus() != null) {
      line.append(" upstreamStatus=").append(entry.upstreamStatus());
    }
    line.append(" durationMs=").append(entry.durationMillis());
    line.append(" resultBytes=").append(entry.resultBytes());
    line.append(" arguments=").append(summary(entry.declaredNames(), entry.arguments()));
    return line.toString();
  }

  private static String identity(String text) {
    return text == null || text.isBlank() ? "none" : QuotedText.of(text, IDENTITY_LIMIT);
  }

  /**
   * The arguments that the tool declares, with their cleaned and cut values, in the order of the
   * names. The caller chose the names of all others, so only their number is written.
   */
  static String summary(List<String> declaredNames, Map<String, Object> arguments) {
    if (arguments == null || arguments.isEmpty()) {
      return "{}";
    }
    List<String> pairs = new ArrayList<>();
    for (String name : new TreeSet<>(declaredNames)) {
      if (arguments.containsKey(name)) {
        pairs.add(name + "=" + shown(arguments.get(name)));
      }
    }
    int unknown = arguments.size() - pairs.size();
    if (unknown > 0) {
      pairs.add("unknown=" + unknown);
    }
    return "{" + String.join(", ", pairs) + "}";
  }

  private static String shown(Object value) {
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return QuotedText.of(text, VALUE_LIMIT);
    }
    if (value instanceof Number || value instanceof Boolean) {
      return TextSanitizer.clean(String.valueOf(value), VALUE_LIMIT);
    }
    if (value instanceof List<?>) {
      return "array";
    }
    return "object";
  }
}
