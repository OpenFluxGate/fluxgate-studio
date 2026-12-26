package org.fluxgate.studio.mcp.upstream;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.fluxgate.studio.mcp.tool.Times;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Reads single fields from an answer of the Admin API. A client class reads exactly the fields it
 * is allowed to pass on, and nothing else of an answer travels further. A field that is missing or
 * has another JSON type than expected is a failure of the Admin API and never a null pointer. Only
 * the name of the field is logged, never a value.
 */
public final class UpstreamJson {

  private static final Logger log = LoggerFactory.getLogger(UpstreamJson.class);
  private static final Instant EARLIEST_TIME = Instant.parse("0001-01-01T00:00:00Z");
  private static final Instant LATEST_TIME = Instant.parse("9999-12-31T23:59:59.999999999Z");

  private UpstreamJson() {}

  /** The failure for a field that is missing or holds a value that cannot be right. */
  static ToolFailure unexpected(String field) {
    log.warn("An answer of the Admin API has no usable field {}", field);
    return ToolFailure.adminApiFailed();
  }

  private static boolean absent(JsonNode node) {
    return node == null || node.isNull() || node.isMissingNode();
  }

  private static JsonNode member(JsonNode parent, String field) {
    if (parent == null || !parent.isObject()) {
      throw unexpected(field);
    }
    return parent.get(field);
  }

  /** The answer itself as an object. The name is used in the log when it is something else. */
  public static JsonNode rootObject(JsonNode root, String name) {
    if (root == null || !root.isObject()) {
      throw unexpected(name);
    }
    return root;
  }

  /** The answer itself as an array. */
  public static JsonNode rootArray(JsonNode root, String name) {
    if (root == null || !root.isArray()) {
      throw unexpected(name);
    }
    return root;
  }

  /** A required string. */
  public static String text(JsonNode parent, String field) {
    String value = optionalText(parent, field);
    if (value == null) {
      throw unexpected(field);
    }
    return value;
  }

  /** A string that may be missing or JSON null. */
  public static String optionalText(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node)) {
      return null;
    }
    if (!node.isString()) {
      throw unexpected(field);
    }
    return node.stringValue();
  }

  /** A string that may be missing or JSON null. An empty one counts as missing. */
  public static String nonEmptyText(JsonNode parent, String field) {
    String value = optionalText(parent, field);
    return value == null || value.isEmpty() ? null : value;
  }

  /** A required whole number that fits into 64 bits. */
  public static long integer(JsonNode parent, String field) {
    Long value = optionalInteger(parent, field);
    if (value == null) {
      throw unexpected(field);
    }
    return value;
  }

  /** A whole number that may be missing or JSON null. */
  public static Long optionalInteger(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    return absent(node) ? null : wholeNumber(node, field);
  }

  private static long wholeNumber(JsonNode node, String field) {
    if (!node.isIntegralNumber() || !node.canConvertToLong()) {
      throw unexpected(field);
    }
    return node.longValue();
  }

  /** A required number that may have a fraction. */
  public static double number(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node) || !node.isNumber() || !Double.isFinite(node.doubleValue())) {
      throw unexpected(field);
    }
    return node.doubleValue();
  }

  /** A required boolean. */
  public static boolean bool(JsonNode parent, String field) {
    Boolean value = optionalBool(parent, field);
    if (value == null) {
      throw unexpected(field);
    }
    return value;
  }

  /** A boolean that may be missing or JSON null. */
  public static Boolean optionalBool(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node)) {
      return null;
    }
    if (!node.isBoolean()) {
      throw unexpected(field);
    }
    return node.booleanValue();
  }

  /** A required array. Its elements are read by the caller. */
  public static JsonNode array(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node) || !node.isArray()) {
      throw unexpected(field);
    }
    return node;
  }

  /** A required object. */
  public static JsonNode object(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node) || !node.isObject()) {
      throw unexpected(field);
    }
    return node;
  }

  /** An object that may be missing or JSON null. */
  public static JsonNode optionalObject(JsonNode parent, String field) {
    JsonNode node = member(parent, field);
    if (absent(node)) {
      return null;
    }
    if (!node.isObject()) {
      throw unexpected(field);
    }
    return node;
  }

  /** A required array whose elements are all strings. */
  public static List<String> texts(JsonNode parent, String field) {
    List<String> values = new ArrayList<>();
    for (JsonNode element : array(parent, field)) {
      if (!element.isString()) {
        throw unexpected(field);
      }
      values.add(element.stringValue());
    }
    return values;
  }

  /** An array of strings that may be missing or JSON null, which both give an empty list. */
  public static List<String> optionalTexts(JsonNode parent, String field) {
    return absent(member(parent, field)) ? List.of() : texts(parent, field);
  }

  /** A required array whose elements are all whole numbers that fit into 64 bits. */
  public static List<Long> integers(JsonNode parent, String field) {
    List<Long> values = new ArrayList<>();
    for (JsonNode element : array(parent, field)) {
      values.add(wholeNumber(element, field));
    }
    return values;
  }

  /** A required time that the Admin API sends as epoch milliseconds, in the output form. */
  public static String timeOfEpochMillis(JsonNode parent, String field) {
    return outputTime(Instant.ofEpochMilli(integer(parent, field)), field);
  }

  /** A time in epoch milliseconds that may be missing or JSON null, in the output form. */
  public static String optionalTimeOfEpochMillis(JsonNode parent, String field) {
    Long value = optionalInteger(parent, field);
    return value == null ? null : outputTime(Instant.ofEpochMilli(value), field);
  }

  /** A required time that the Admin API sends as an ISO text, in the output form. */
  public static String timeOfIso(JsonNode parent, String field) {
    String value = text(parent, field);
    try {
      return outputTime(Times.parseIso(value), field);
    } catch (DateTimeException malformed) {
      throw unexpected(field);
    }
  }

  // A year with more than four digits has no place in the output form.
  private static String outputTime(Instant instant, String field) {
    if (instant.isBefore(EARLIEST_TIME) || instant.isAfter(LATEST_TIME)) {
      throw unexpected(field);
    }
    return Times.iso(instant);
  }
}
