package org.fluxgate.studio.mcp.text;

import static org.fluxgate.studio.mcp.text.InvisibleCharacters.NONE;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.text.InvisibleCharacters.Fate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The one treatment for text that operators or services wrote. Every run of control characters,
 * format characters, line and paragraph separators and lone surrogates becomes one space, other
 * characters that show nothing are dropped, the text is trimmed and cut to a number of code points,
 * and a cut text ends with the cut mark. Such text leaves this server only as a JSON value and only
 * after this treatment.
 */
public final class TextSanitizer {

  public static final int NAME_LIMIT = 200;
  public static final int LABEL_LIMIT = 100;
  public static final int KEY_STRATEGY_ID_LIMIT = 100;
  public static final int TAG_LIMIT = 64;
  public static final int MAX_TAGS = 32;

  /**
   * Longest id that is shown whole, and longest one that a tool takes. Both have to stay the same,
   * so that an id without the mark idSanitized can be used as an input.
   */
  public static final int ID_LIMIT = 128;

  public static final int UPSTREAM_MESSAGE_LIMIT = 200;
  public static final int ATTRIBUTE_KEY_LIMIT = 64;
  public static final int ATTRIBUTE_VALUE_LIMIT = 200;
  public static final int MAX_ATTRIBUTE_DEPTH = 4;
  public static final int MAX_ATTRIBUTE_ENTRIES = 64;

  /** The single character that ends a text that was cut. */
  public static final String CUT_MARK = "\u2026";

  /** The key under which the Admin API repeats the tags inside the attributes. */
  private static final String TAGS_COPY = "tags";

  private TextSanitizer() {}

  /** Cleans a text and cuts it to the given number of code points. Null stays null. */
  public static String clean(String text, int maxCodePoints) {
    if (text == null) {
      return null;
    }
    StringBuilder kept = new StringBuilder(text.length());
    boolean inRun = false;
    int index = 0;
    while (index < text.length()) {
      int codePoint = text.codePointAt(index);
      index += Character.charCount(codePoint);
      int before = kept.isEmpty() ? NONE : kept.codePointBefore(kept.length());
      int after = index < text.length() ? text.codePointAt(index) : NONE;
      Fate fate = InvisibleCharacters.fate(before, codePoint, after);
      if (fate == Fate.KEPT) {
        kept.appendCodePoint(codePoint);
        inRun = false;
      } else if (fate == Fate.SPACE && !inRun) {
        kept.append(' ');
        inRun = true;
      }
    }
    String stripped = kept.toString().strip();
    if (stripped.codePointCount(0, stripped.length()) <= maxCodePoints) {
      return stripped;
    }
    int end = stripped.offsetByCodePoints(0, Math.max(0, maxCodePoints));
    // Once more, because a joiner in front of the cut joins nothing any more.
    return clean(stripped.substring(0, end), maxCodePoints) + CUT_MARK;
  }

  /** A rule name or another display name. */
  public static String name(String text) {
    return clean(text, NAME_LIMIT);
  }

  /** A band label. */
  public static String label(String text) {
    return clean(text, LABEL_LIMIT);
  }

  public static String keyStrategyId(String text) {
    return clean(text, KEY_STRATEGY_ID_LIMIT);
  }

  public static String tag(String text) {
    return clean(text, TAG_LIMIT);
  }

  /** A message that the Admin API wrote into an error answer. */
  public static String upstreamMessage(String text) {
    return clean(text, UPSTREAM_MESSAGE_LIMIT);
  }

  /** At most the allowed number of tags, each one cleaned. Null entries are left out. */
  public static List<String> tags(List<String> tags) {
    return labels(tags, TAG_LIMIT, MAX_TAGS);
  }

  /** At most the given number of short texts, each one cleaned and cut to the given length. */
  public static List<String> labels(List<String> texts, int maxCodePoints, int maxCount) {
    List<String> cleaned = new ArrayList<>();
    if (texts == null) {
      return cleaned;
    }
    for (String text : texts) {
      if (cleaned.size() >= maxCount) {
        break;
      }
      if (text != null) {
        cleaned.add(clean(text, maxCodePoints));
      }
    }
    return cleaned;
  }

  /**
   * A rule id or a rule set id after cleaning. When the shown text differs from what the Admin API
   * sent, it cannot be used as an input, and the flag says so.
   */
  public record Identifier(String value, boolean changed) {}

  public static Identifier identifier(String raw) {
    String cleaned = clean(raw, ID_LIMIT);
    return new Identifier(cleaned, raw != null && !raw.equals(cleaned));
  }

  /**
   * Writes an identifier into an element of a result. When cleaning changed it, the element also
   * gets the member idSanitized with the value true. A null identifier is written as JSON null.
   */
  public static void putIdentifier(ObjectNode element, String field, String raw) {
    Identifier identifier = identifier(raw);
    if (identifier.value() == null) {
      element.putNull(field);
    } else {
      element.put(field, identifier.value());
    }
    if (identifier.changed()) {
      element.put("idSanitized", true);
    }
  }

  /** The attributes of a rule after cleaning, and whether something had to be left out. */
  public record Attributes(ObjectNode value, boolean truncated) {}

  /**
   * Copies the free form attributes of a rule. The copy of the tags is left out, keys and string
   * values are cleaned, and nothing below the fourth level and nothing after the allowed number of
   * entries is kept.
   */
  public static Attributes attributes(JsonNode raw) {
    ObjectNode copy = JsonNodeFactory.instance.objectNode();
    Budget budget = new Budget();
    if (raw != null && raw.isObject()) {
      copyMembers(raw, copy, 1, budget);
    }
    return new Attributes(copy, budget.truncated);
  }

  /**
   * Writes the cleaned attributes into an element of a result. When something was left out, the
   * element also gets the member attributesTruncated with the value true.
   */
  public static void putAttributes(ObjectNode element, JsonNode raw) {
    Attributes attributes = attributes(raw);
    element.set("attributes", attributes.value());
    if (attributes.truncated()) {
      element.put("attributesTruncated", true);
    }
  }

  private static final class Budget {
    private int entries = MAX_ATTRIBUTE_ENTRIES;
    private boolean truncated;
  }

  private static void copyMembers(JsonNode source, ObjectNode target, int level, Budget budget) {
    for (Map.Entry<String, JsonNode> member : source.properties()) {
      if (level == 1 && isCopyOfTheTags(member.getKey(), member.getValue())) {
        continue;
      }
      if (budget.entries <= 0) {
        budget.truncated = true;
        return;
      }
      String key = clean(member.getKey(), ATTRIBUTE_KEY_LIMIT);
      if (key.isEmpty() || target.has(key)) {
        budget.truncated = true;
        continue;
      }
      JsonNode value = copyValue(member.getValue(), level, budget);
      if (value != null) {
        target.set(key, value);
      }
    }
  }

  // The copy is a list of texts. Any other value was written by an operator and has to be shown.
  private static boolean isCopyOfTheTags(String key, JsonNode value) {
    return TAGS_COPY.equals(key)
        && value.isArray()
        && value.valueStream().allMatch(JsonNode::isString);
  }

  private static void copyElements(JsonNode source, ArrayNode target, int level, Budget budget) {
    for (JsonNode element : source) {
      if (budget.entries <= 0) {
        budget.truncated = true;
        return;
      }
      JsonNode value = copyValue(element, level, budget);
      if (value != null) {
        target.add(value);
      }
    }
  }

  // The level is the one of the container that holds the value. Null means the value is dropped.
  private static JsonNode copyValue(JsonNode value, int level, Budget budget) {
    if (value.isObject() || value.isArray()) {
      if (level >= MAX_ATTRIBUTE_DEPTH) {
        budget.truncated = true;
        return null;
      }
      budget.entries--;
      if (value.isObject()) {
        ObjectNode copy = JsonNodeFactory.instance.objectNode();
        copyMembers(value, copy, level + 1, budget);
        return copy;
      }
      ArrayNode copy = JsonNodeFactory.instance.arrayNode();
      copyElements(value, copy, level + 1, budget);
      return copy;
    }
    budget.entries--;
    if (value.isString()) {
      return JsonNodeFactory.instance.stringNode(clean(value.stringValue(), ATTRIBUTE_VALUE_LIMIT));
    }
    return value;
  }
}
