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
    TIMESTAMP,
    INTEGERS,
    OBJECTS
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
  private final long minimum;
  private final long maximum;
  private final List<String> choices;
  private final int maxCount;
  private final List<ArgumentSpec> members;

  private ArgumentSpec(
      String name,
      Kind kind,
      String description,
      boolean required,
      Object defaultValue,
      int maxLength,
      Pattern pattern,
      String patternRule,
      long minimum,
      long maximum,
      List<String> choices,
      int maxCount,
      List<ArgumentSpec> members) {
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
    this.maxCount = maxCount;
    this.members = members;
  }

  private static ArgumentSpec create(
      String name, Kind kind, int maxLength, long minimum, long maximum, List<String> choices) {
    return create(name, kind, maxLength, minimum, maximum, choices, 0, List.of());
  }

  private static ArgumentSpec create(
      String name,
      Kind kind,
      int maxLength,
      long minimum,
      long maximum,
      List<String> choices,
      int maxCount,
      List<ArgumentSpec> members) {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("An argument name must be a short camel case word");
    }
    return new ArgumentSpec(
        name, kind, null, false, null, maxLength, null, null, minimum, maximum, choices, maxCount,
        members);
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
  public static ArgumentSpec integer(String name, long minimum, long maximum) {
    requireOrder(minimum, maximum);
    return create(name, Kind.INTEGER, 0, minimum, maximum, List.of());
  }

  private static void requireOrder(long minimum, long maximum) {
    if (minimum > maximum) {
      throw new IllegalArgumentException("The minimum must not be above the maximum");
    }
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

  /** One to the given number of different whole numbers, each inside the two bounds. */
  public static ArgumentSpec integers(String name, int maxCount, long minimum, long maximum) {
    requireOrder(minimum, maximum);
    return create(name, Kind.INTEGERS, 0, minimum, maximum, List.of(), maxCount, List.of());
  }

  /** One to the given number of objects. Each of them has the declared members and no other. */
  public static ArgumentSpec objects(String name, int maxCount, ArgumentSpec... members) {
    return create(name, Kind.OBJECTS, 0, 0, 0, List.of(), maxCount, List.of(members));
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
        choices,
        maxCount,
        members);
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
    if (kind == Kind.TIMESTAMP || kind == Kind.INTEGERS || kind == Kind.OBJECTS) {
      throw new IllegalArgumentException("A timestamp or a list has no default");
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

  /** The members of each object of the list. Empty for every other kind. */
  List<ArgumentSpec> members() {
    return members;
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
      case INTEGER -> putInteger(schema);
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
      case INTEGERS -> {
        Map<String, Object> items = new LinkedHashMap<>();
        putInteger(items);
        putList(schema, items);
      }
      case OBJECTS -> putList(schema, ToolSpec.objectSchema(members));
    }
    if (defaultValue != null) {
      schema.put("default", defaultValue);
    }
    schema.put("description", description);
    return schema;
  }

  private void putInteger(Map<String, Object> schema) {
    schema.put("type", "integer");
    schema.put("minimum", minimum);
    schema.put("maximum", maximum);
  }

  private void putList(Map<String, Object> schema, Map<String, Object> items) {
    schema.put("type", "array");
    schema.put("minItems", 1);
    schema.put("maxItems", maxCount);
    schema.put("items", items);
  }

  /**
   * Checks a value that a caller sent and returns it in the type the tool works with. A string, a
   * choice, a Long, a Boolean, an Instant, a list of Longs or a list of checked arguments comes
   * back. Every violation is a tool failure that names this argument.
   */
  Object read(Object raw) {
    return switch (kind) {
      case STRING -> readString(raw);
      case INTEGER -> readInteger(name, raw);
      case BOOLEAN -> readBoolean(raw);
      case CHOICE -> readChoice(raw);
      case TIMESTAMP -> readTimestamp(raw);
      case INTEGERS -> readIntegers(raw);
      case OBJECTS -> readObjects(raw);
    };
  }

  private List<?> readList(Object raw) {
    if (raw instanceof List<?> list && !list.isEmpty() && list.size() <= maxCount) {
      return list;
    }
    throw ToolFailure.invalidArgument(name, "must be a list of 1 to " + maxCount + " entries.");
  }

  private List<Long> readIntegers(Object raw) {
    List<Long> integers = new ArrayList<>();
    for (Object element : readList(raw)) {
      Long integer = readInteger(name + "[" + integers.size() + "]", element);
      if (integers.contains(integer)) {
        throw ToolFailure.invalidArgument(name, "must not hold the same number twice.");
      }
      integers.add(integer);
    }
    return List.copyOf(integers);
  }

  private List<ToolArguments> readObjects(Object raw) {
    List<String> names = members.stream().map(ArgumentSpec::name).toList();
    List<ToolArguments> objects = new ArrayList<>();
    for (Object element : readList(raw)) {
      String place = name + "[" + objects.size() + "]";
      if (!(element instanceof Map<?, ?> object) || !names.containsAll(object.keySet())) {
        throw ToolFailure.invalidArgument(
            place,
            "must be an object with no other members than " + String.join(", ", names) + ".");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      object.forEach((member, value) -> values.put((String) member, value));
      try {
        objects.add(ToolArguments.validate(members, values));
      } catch (ToolFailure invalid) {
        throw invalid.inside(place);
      }
    }
    return List.copyOf(objects);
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
  private Long readInteger(String place, Object raw) {
    String rule = "must be an integer between " + minimum + " and " + maximum + ".";
    BigDecimal exact = exactNumber(raw);
    if (exact == null) {
      throw ToolFailure.invalidArgument(place, rule);
    }
    boolean integral = exact.signum() == 0 || exact.stripTrailingZeros().scale() <= 0;
    boolean inside =
        exact.compareTo(BigDecimal.valueOf(minimum)) >= 0
            && exact.compareTo(BigDecimal.valueOf(maximum)) <= 0;
    if (!integral || !inside) {
      throw ToolFailure.invalidArgument(place, rule);
    }
    return exact.longValueExact();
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
