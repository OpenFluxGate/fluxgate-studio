package org.fluxgate.studio.mcp.tool;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;

/**
 * Times in results are ISO 8601 texts in UTC with exactly three fraction digits. The Admin API
 * sends epoch milliseconds in monitoring answers and ISO texts with zero to nine fraction digits in
 * policy answers. The readers for fields of an upstream answer turn both into the one output form
 * with the help of this class.
 */
public final class Times {

  private static final DateTimeFormatter MILLIS =
      new DateTimeFormatterBuilder().appendInstant(3).toFormatter();

  private Times() {}

  /** The output form of a point in time. Digits beyond milliseconds are cut off, not rounded. */
  public static String iso(Instant instant) {
    return MILLIS.format(instant);
  }

  /**
   * Reads an ISO text in UTC with any number of fraction digits. A text that is not such a time
   * raises the date time exception of the platform.
   */
  public static Instant parseIso(String text) {
    return Instant.parse(text);
  }
}
