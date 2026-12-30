package org.fluxgate.studio.mcp.tool;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.fluxgate.studio.mcp.text.TextSanitizer;

/**
 * The arguments of one call after they passed the check against the declarations of the tool.
 * Defaults are already applied, so a tool reads values and never raw input. An argument that was
 * sent as JSON null counts as not sent.
 */
public final class ToolArguments {

  private static final int SHOWN_NAME_LIMIT = 64;

  private final Map<String, ArgumentSpec> declared;
  private final Map<String, Object> values;
  private final Set<String> provided;

  private ToolArguments(
      Map<String, ArgumentSpec> declared, Map<String, Object> values, Set<String> provided) {
    this.declared = declared;
    this.values = values;
    this.provided = provided;
  }

  /**
   * Checks what a caller sent. The first violation ends the check with a tool failure that carries
   * the code for an invalid argument and the name of the argument. Unknown names are reported
   * first, then the declared arguments in the order of their declaration.
   */
  public static ToolArguments validate(List<ArgumentSpec> declarations, Map<String, Object> raw) {
    Map<String, ArgumentSpec> declared = new LinkedHashMap<>();
    for (ArgumentSpec declaration : declarations) {
      declared.put(declaration.name(), declaration);
    }
    Map<String, Object> sent = raw == null ? Map.of() : raw;
    for (String name : new TreeSet<>(sent.keySet())) {
      if (!declared.containsKey(name)) {
        throw ToolFailure.unknownArgument(
            TextSanitizer.clean(name, SHOWN_NAME_LIMIT),
            declared.keySet().stream().collect(Collectors.joining(", ")));
      }
    }
    Map<String, Object> values = new LinkedHashMap<>();
    Set<String> provided = new LinkedHashSet<>();
    for (ArgumentSpec declaration : declarations) {
      Object value = sent.get(declaration.name());
      if (value != null) {
        values.put(declaration.name(), declaration.read(value));
        provided.add(declaration.name());
      } else if (declaration.isRequired()) {
        throw ToolFailure.invalidArgument(declaration.name(), "is required.");
      } else if (declaration.defaultValue() != null) {
        values.put(declaration.name(), declaration.defaultValue());
      }
    }
    return new ToolArguments(declared, values, provided);
  }

  private Object value(String name, ArgumentSpec.Kind... kinds) {
    ArgumentSpec declaration = declared.get(name);
    if (declaration == null || !List.of(kinds).contains(declaration.kind())) {
      throw new IllegalArgumentException("The tool declares no such argument: " + name);
    }
    return values.get(name);
  }

  /** True when the caller sent a value for the argument. A default does not count. */
  public boolean provided(String name) {
    value(name, ArgumentSpec.Kind.values());
    return provided.contains(name);
  }

  /** A string or a choice. Null when the caller sent none and there is no default. */
  public String text(String name) {
    return (String) value(name, ArgumentSpec.Kind.STRING, ArgumentSpec.Kind.CHOICE);
  }

  /** An integer. Integer arguments are required or have a default, so a value is always there. */
  public int integer(String name) {
    return Math.toIntExact(number(name));
  }

  /** The same for an argument whose bounds do not fit into an int. */
  public long number(String name) {
    return ((Number) value(name, ArgumentSpec.Kind.INTEGER)).longValue();
  }

  /** Different whole numbers in the order of the caller. Empty when the caller sent none. */
  @SuppressWarnings("unchecked")
  public List<Long> integers(String name) {
    Object integers = value(name, ArgumentSpec.Kind.INTEGERS);
    return integers == null ? List.of() : (List<Long>) integers;
  }

  /** Objects with checked members, in the order of the caller. Empty when the caller sent none. */
  @SuppressWarnings("unchecked")
  public List<ToolArguments> objects(String name) {
    Object objects = value(name, ArgumentSpec.Kind.OBJECTS);
    return objects == null ? List.of() : (List<ToolArguments>) objects;
  }

  /** A boolean. Boolean arguments are required or have a default, so a value is always there. */
  public boolean flag(String name) {
    return (Boolean) value(name, ArgumentSpec.Kind.BOOLEAN);
  }

  /** A point in time. Null when the caller sent none. */
  public Instant timestamp(String name) {
    return (Instant) value(name, ArgumentSpec.Kind.TIMESTAMP);
  }
}
