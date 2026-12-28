package org.fluxgate.studio.mcp.tool;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.text.TextSanitizer;

/**
 * The declaration of one argument of a tool. The published schema of the argument and the check of
 * a value both come from this one declaration, so they cannot drift apart. Instances are immutable,
 * and every method that sets something returns a new declaration.
 */
public final class ArgumentSpec {

  /** The kinds of arguments a tool can take. */
  public enum Kind {
    STRING,
    INTEGER,
    BOOLEAN,
    CHOICE,
    TIMESTAMP
  }

  static final int TIMESTAMP_MAX_LENGTH = 40;
  private static final String TIMESTAMP_RULE =
      "must be an ISO 8601 time in UTC that ends with Z or +00:00, such as 2026-12-25T01:00:00Z.";
  private static final Instant EARLIEST = Instant.parse("1970-01-01T00:00:00Z");
  private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59.999999999Z");
  private static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,39}");

  private final String name;
  private final Kind kind;
  private final String description;
  private final boolean required;
  private final Object defaultValue;
  private final int maxLength;
  private final Pattern pattern;
  private final String patternRule;
  private final int minimum;
  private final int maximum;
  private final List<String> choices;

  private ArgumentSpec(
      String name,
      Kind kind,
      String description,
      boolean required,
      Object defaultValue,
      int maxLength,
      Pattern pattern,
      String patternRule,
      int minimum,
      int maximum,
      List<String> choices) {
    this.name = name;
    this.kind = kind;
    this.description = description;
    this.required = required;
    this.defaultValue = defaultValue;
    this.maxLength = maxLength;
    this.pattern = pattern;
    this.patternRule = patternRule;
    this.minimum = minimum;
    this.maximum = maximum;
    this.choices = choices;
  }

  private static ArgumentSpec create(
      String name, Kind kind, int maxLength, int minimum, int maximum, List<String> choices) {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("An argument name must be a short camel case word");
    }
    return new ArgumentSpec(
        name, kind, null, false, null, maxLength, null, null, minimum, maximum, choices);
  }

  /**
   * Free text of one to the given number of characters. A text that is blank or that the cleaning
   * of this server would change is refused, so no tool works with a character that nobody sees.
   */
  public static ArgumentSpec string(String name, int maxLength) {
    if (maxLength < 1) {
      throw new IllegalArgumentException("The maximum length must be 1 or more");
    }
    return create(name, Kind.STRING, maxLength, 0, 0, List.of());
  }

  /** A whole number inside the two bounds, both included. */
  public static ArgumentSpec integer(String name, int minimum, int maximum) {
    if (minimum > maximum) {
      throw new IllegalArgumentException("The minimum must not be above the maximum");
    }
    return create(name, Kind.INTEGER, 0, minimum, maximum, List.of());
  }

  public static ArgumentSpec bool(String name) {
    return create(name, Kind.BOOLEAN, 0, 0, 0, List.of());
  }

  /** One of the listed values, spelled exactly. */
  public static ArgumentSpec choice(String name, String... values) {
    if (values.length == 0) {
      throw new IllegalArgumentException("A choice needs at least one value");
    }
    return create(name, Kind.CHOICE, 0, 0, 0, List.of(values));
  }

  /** A point in time, written as an ISO 8601 text in UTC. */
  public static ArgumentSpec timestamp(String name) {
    return create(name, Kind.TIMESTAMP, TIMESTAMP_MAX_LENGTH, 0, 0, List.of());
  }

  private ArgumentSpec copy(
      String description,
      boolean required,
      Object defaultValue,
      Pattern pattern,
      String patternRule) {
    return new ArgumentSpec(
        name,
        kind,
        description,
        required,
        defaultValue,
        maxLength,
        pattern,
        patternRule,
        minimum,
        maximum,
        choices);
  }

  /** The text that tells a model what the argument means. Every argument needs one. */
  public ArgumentSpec description(String text) {
    return copy(text, required, defaultValue, pattern, patternRule);
  }

  /** Marks the argument as required. A required argument has no default. */
  public ArgumentSpec required() {
    return copy(description, true, null, pattern, patternRule);
  }

  /** The value that this server uses when the caller sends none. */
  public ArgumentSpec defaultValue(Object value) {
    if (kind == Kind.TIMESTAMP) {
      throw new IllegalArgumentException("A timestamp argument has no default");
    }
    ArgumentSpec changed = copy(description, false, value, pattern, patternRule);
    try {
      changed.read(value);
    } catch (ToolFailure invalid) {
      throw new IllegalArgumentException("The default of " + name + " breaks its own rules");
    }
    return changed;
  }

  /**
   * Narrows a string argument to texts that match the expression as a whole. The rule is the end of
   * the sentence that a caller reads when a value does not match, after the argument name.
   */
  public ArgumentSpec pattern(String expression, String rule) {
    if (kind != Kind.STRING) {
      throw new IllegalArgumentException("Only a string argument can have a pattern");
    }
    return copy(description, required, defaultValue, Pattern.compile(expression), rule);
  }

  public String name() {
    return name;
  }

  public Kind kind() {
    return kind;
  }

  public String description() {
    return description;
  }

  public boolean isRequired() {
    return required;
  }

  /** The default, or null when the argument has none. */
  public Object defaultValue() {
    return defaultValue;
  }

  /** The schema of this argument as it is published in the list of tools. */
  public Map<String, Object> schema() {
    Map<String, Object> schema = new LinkedHashMap<>();
    switch (kind) {
      case STRING -> {
        schema.put("type", "string");
        schema.put("minLength", 1);
        schema.put("maxLength", maxLength);
        if (pattern != null) {
          schema.put("pattern", pattern.pattern());
        }
      }
      case INTEGER -> {
        schema.put("type", "integer");
        schema.put("minimum", minimum);
        schema.put("maximum", maximum);
      }
      case BOOLEAN -> schema.put("type", "boolean");
      case CHOICE -> {
        schema.put("type", "string");
        schema.put("enum", new ArrayList<>(choices));
      }
      case TIMESTAMP -> {
        schema.put("type", "string");
        schema.put("format", "date-time");
        schema.put("maxLength", maxLength);
      }
    }
    if (defaultValue != null) {
      schema.put("default", defaultValue);
    }
    schema.put("description", description);
    return schema;
  }

  /**
   * Checks a value that a caller sent and returns it in the type the tool works with. A string, a
   * choice, an Integer, a Boolean or an Instant comes back. Every violation is a tool failure that
   * names this argument.
   */
  Object read(Object raw) {
    return switch (kind) {
      case STRING -> readString(raw);
      case INTEGER -> readInteger(raw);
      case BOOLEAN -> readBoolean(raw);
      case CHOICE -> readChoice(raw);
      case TIMESTAMP -> readTimestamp(raw);
    };
  }

  private String readString(Object raw) {
    if (!(raw instanceof String text)) {
      throw ToolFailure.invalidArgument(name, "must be a string.");
    }
    if (text.isEmpty()) {
      throw ToolFailure.invalidArgument(name, "must not be empty.");
    }
    if (text.codePointCount(0, text.length()) > maxLength) {
      throw ToolFailure.invalidArgument(name, "must be at most " + maxLength + " characters long.");
    }
    if (text.isBlank()) {
      throw ToolFailure.invalidArgument(name, "must not be blank.");
    }
    if (!text.equals(text.strip())) {
      throw ToolFailure.invalidArgument(name, "must not start or end with white space.");
    }
    if (!text.equals(TextSanitizer.clean(text, maxLength))) {
      throw ToolFailure.invalidArgument(name, "must not contain control or invisible characters.");
    }
    if (pattern != null && !pattern.matcher(text).matches()) {
      throw ToolFailure.invalidArgument(name, patternRule);
    }
    return text;
  }

  // No conversion that could wrap or round comes before the comparison. The JSON reader gives a
  // number with a fraction as a double, so a fraction too small for a double is already gone.
  private Integer readInteger(Object raw) {
    String rule = "must be an integer between " + minimum + " and " + maximum + ".";
    BigDecimal exact = exactNumber(raw);
    if (exact == null) {
      throw ToolFailure.invalidArgument(name, rule);
    }
    boolean integral = exact.signum() == 0 || exact.stripTrailingZeros().scale() <= 0;
    boolean inside =
        exact.compareTo(BigDecimal.valueOf(minimum)) >= 0
            && exact.compareTo(BigDecimal.valueOf(maximum)) <= 0;
    if (!integral || !inside) {
      throw ToolFailure.invalidArgument(name, rule);
    }
    return exact.intValueExact();
  }

  private static BigDecimal exactNumber(Object raw) {
    if (raw instanceof BigDecimal decimal) {
      return decimal;
    }
    if (raw instanceof BigInteger integer) {
      return new BigDecimal(integer);
    }
    if (raw instanceof Integer || raw instanceof Long || raw instanceof Short) {
      return BigDecimal.valueOf(((Number) raw).longValue());
    }
    if (raw instanceof Double || raw instanceof Float) {
      double value = ((Number) raw).doubleValue();
      return Double.isNaN(value) || Double.isInfinite(value) ? null : new BigDecimal(value);
    }
    return null;
  }

  private Boolean readBoolean(Object raw) {
    if (raw instanceof Boolean flag) {
      return flag;
    }
    throw ToolFailure.invalidArgument(name, "must be true or false.");
  }

  private String readChoice(Object raw) {
    if (raw instanceof String text && choices.contains(text)) {
      return text;
    }
    throw ToolFailure.invalidArgument(name, "must be one of: " + String.join(", ", choices) + ".");
  }

  private Instant readTimestamp(Object raw) {
    if (!(raw instanceof String text) || text.length() > TIMESTAMP_MAX_LENGTH || !endsInUtc(text)) {
      throw ToolFailure.invalidArgument(name, TIMESTAMP_RULE);
    }
    Instant instant;
    try {
      instant = Instant.parse(text);
    } catch (DateTimeException malformed) {
      throw ToolFailure.invalidArgument(name, TIMESTAMP_RULE);
    }
    if (instant.isBefore(EARLIEST) || instant.isAfter(LATEST)) {
      throw ToolFailure.invalidArgument(name, "must lie between the years 1970 and 9999.");
    }
    return instant;
  }

  private static boolean endsInUtc(String text) {
    return text.endsWith("Z") || text.endsWith("z") || text.endsWith("+00:00");
  }
}
