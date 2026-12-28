package org.fluxgate.studio.mcp.tools.monitoring;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.upstream.MonitoringClient;

/**
 * The time range rule that the three monitoring tools share. A caller gives either a window, which
 * is a range of a fixed length that ends now, or a start and an end. This class declares the three
 * arguments, checks the rules that span them, and knows what is sent to the Admin API and what a
 * result reports as its range. Times are handled in milliseconds, the precision of the Admin API,
 * so digits beyond milliseconds are cut off before anything is compared.
 */
final class MonitoringRange {

  static final String WINDOW = "window";
  static final String FROM = "from";
  static final String TO = "to";
  static final String DEFAULT_WINDOW = "1h";

  /** The longest span between a start and an end. */
  static final Duration MAX_SPAN = Duration.ofHours(24);

  /** How far an end may lie ahead of the clock of this server. */
  static final Duration FUTURE_TOLERANCE = Duration.ofSeconds(60);

  static final String COMBINED_RULE =
      "cannot be combined with from and to. Send either window or both from and to.";
  static final String TO_MISSING_RULE = "is required when from is given.";
  static final String FROM_MISSING_RULE = "is required when to is given.";
  static final String ORDER_RULE = "must be before to.";
  static final String SPAN_RULE = "must be at most 24 hours before to.";
  static final String FUTURE_RULE = "must not be more than 60 seconds ahead of the current time.";

  /** The text for the range of a result that comes from the answer of the Admin API. */
  static final String REPORTED_TEXT = "The time range that the Admin API used.";

  /** The text for the range of a result whose answer reports none. */
  static final String COMPUTED_TEXT =
      "The time range of the ranking. The Admin API does not report it. For a window this server"
          + " computes it from its own clock, so it can differ by some seconds from the range that"
          + " the Admin API used.";

  private static final Map<String, Duration> WINDOWS = windows();

  private final String window;
  private final Instant from;
  private final Instant to;

  private MonitoringRange(String window, Instant from, Instant to) {
    this.window = window;
    this.from = from;
    this.to = to;
  }

  private static Map<String, Duration> windows() {
    Map<String, Duration> windows = new LinkedHashMap<>();
    windows.put("5m", Duration.ofMinutes(5));
    windows.put("15m", Duration.ofMinutes(15));
    windows.put(DEFAULT_WINDOW, Duration.ofHours(1));
    windows.put("6h", Duration.ofHours(6));
    windows.put("24h", Duration.ofHours(24));
    return windows;
  }

  /**
   * The declarations of the three arguments, in the order window, from, to. The window has no
   * published default, because some clients send every default and would then always send a window
   * next to from and to.
   */
  static List<ArgumentSpec> arguments() {
    return List.of(
        ArgumentSpec.choice(WINDOW, WINDOWS.keySet().toArray(String[]::new))
            .description(
                "Length of a time range that ends now. One of 5m, 15m, 1h, 6h, 24h. When window,"
                    + " from and to are all left out, the last hour is used. Do not send window"
                    + " together with from or to."),
        ArgumentSpec.timestamp(FROM)
            .description(
                "Start of the time range, included, as an ISO 8601 time in UTC that ends with Z or"
                    + " +00:00, such as 2026-12-25T01:00:00Z. Send it together with to and without"
                    + " window. It must be before to and at most 24 hours before it. Digits beyond"
                    + " milliseconds are ignored."),
        ArgumentSpec.timestamp(TO)
            .description(
                "End of the time range, not included, as an ISO 8601 time in UTC that ends with Z or"
                    + " +00:00, such as 2026-12-25T02:00:00Z. Send it together with from and"
                    + " without window. It may lie at most 60 seconds ahead of the current time."
                    + " Digits beyond milliseconds are ignored."));
  }

  /**
   * Applies the rule to the checked arguments of one call. The clock is read once. A violation is a
   * tool failure for an invalid argument that names the argument to correct.
   */
  static MonitoringRange resolve(ToolArguments arguments, Clock clock) {
    Instant now = Instant.ofEpochMilli(clock.millis());
    Instant from = arguments.timestamp(FROM);
    Instant to = arguments.timestamp(TO);
    if (from == null && to == null) {
      String window = arguments.provided(WINDOW) ? arguments.text(WINDOW) : DEFAULT_WINDOW;
      return new MonitoringRange(window, now.minus(WINDOWS.get(window)), now);
    }
    if (arguments.provided(WINDOW)) {
      throw ToolFailure.invalidArgument(WINDOW, COMBINED_RULE);
    }
    if (to == null) {
      throw ToolFailure.invalidArgument(TO, TO_MISSING_RULE);
    }
    if (from == null) {
      throw ToolFailure.invalidArgument(FROM, FROM_MISSING_RULE);
    }
    long fromMillis = from.toEpochMilli();
    long toMillis = to.toEpochMilli();
    if (fromMillis >= toMillis) {
      throw ToolFailure.invalidArgument(FROM, ORDER_RULE);
    }
    if (toMillis - fromMillis > MAX_SPAN.toMillis()) {
      throw ToolFailure.invalidArgument(FROM, SPAN_RULE);
    }
    if (toMillis > now.toEpochMilli() + FUTURE_TOLERANCE.toMillis()) {
      throw ToolFailure.invalidArgument(TO, FUTURE_RULE);
    }
    return new MonitoringRange(
        null, Instant.ofEpochMilli(fromMillis), Instant.ofEpochMilli(toMillis));
  }

  /** The window code, or null when a start and an end were given. */
  String window() {
    return window;
  }

  /** What is sent to the Admin API. It is the window code or the two times, never both. */
  MonitoringClient.Range query() {
    return window != null
        ? MonitoringClient.Range.ofWindow(window)
        : MonitoringClient.Range.between(from.toEpochMilli(), to.toEpochMilli());
  }

  /**
   * The origin block with the range that the Admin API reports in its answer. The window is added
   * when the caller asked with one.
   */
  ResultMeta reported(ResultMeta meta, Instant reportedFrom, Instant reportedTo) {
    return meta.withRange(reportedFrom, reportedTo, window);
  }

  /**
   * The origin block with the range that this server knows by itself, for an answer that reports
   * none. For a window the end is the time the clock showed when the rule was applied and the start
   * lies one window before it. Otherwise the range is the given start and end.
   */
  ResultMeta computed(ResultMeta meta) {
    return meta.withRange(from, to, window);
  }
}
