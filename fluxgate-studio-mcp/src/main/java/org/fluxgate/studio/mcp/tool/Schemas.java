package org.fluxgate.studio.mcp.tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small helpers that build the output schema of a tool as ordered maps. Every payload is checked
 * against them before it leaves the server. An object made here is closed, so a member that the
 * schema does not list fails the check. Clients get the same schema with open objects.
 */
public final class Schemas {

  private static final String CLOSED = "additionalProperties";

  private Schemas() {}

  /** An ordered map of member names and their schemas, from alternating names and schemas. */
  public static Map<String, Object> properties(Object... namesAndSchemas) {
    if (namesAndSchemas.length % 2 != 0) {
      throw new IllegalArgumentException("Names and schemas must come in pairs");
    }
    Map<String, Object> properties = new LinkedHashMap<>();
    for (int i = 0; i < namesAndSchemas.length; i += 2) {
      properties.put((String) namesAndSchemas[i], namesAndSchemas[i + 1]);
    }
    return properties;
  }

  /** A closed object. Members that are not listed as required may be left out of a payload. */
  public static Map<String, Object> object(Map<String, Object> properties, String... required) {
    return object(null, properties, required);
  }

  /** A closed object like the one above, with a text that tells what it is about. */
  public static Map<String, Object> object(
      String description, Map<String, Object> properties, String... required) {
    Map<String, Object> schema = described("object", description);
    schema.put("properties", properties);
    if (required.length > 0) {
      schema.put("required", List.of(required));
    }
    schema.put(CLOSED, false);
    return schema;
  }

  /** A copy of a schema in which no object is closed. */
  static Map<String, Object> open(Map<?, ?> schema) {
    Map<String, Object> open = new LinkedHashMap<>();
    schema.forEach(
        (name, value) -> {
          if (!CLOSED.equals(name)) {
            open.put((String) name, value instanceof Map<?, ?> inner ? open(inner) : value);
          }
        });
    return open;
  }

  /** An object whose members are not known in advance, such as cleaned attributes. */
  public static Map<String, Object> freeObject(String description) {
    return described("object", description);
  }

  public static Map<String, Object> string(String description) {
    return described("string", description);
  }

  /** A whole number. */
  public static Map<String, Object> integer(String description) {
    return described("integer", description);
  }

  /** A number that may have a fraction. */
  public static Map<String, Object> number(String description) {
    return described("number", description);
  }

  public static Map<String, Object> bool(String description) {
    return described("boolean", description);
  }

  /** A time as an ISO 8601 text in UTC with milliseconds. */
  public static Map<String, Object> timestamp(String description) {
    Map<String, Object> schema = described("string", description);
    schema.put("format", "date-time");
    return schema;
  }

  /** A string that is one of the listed values. */
  public static Map<String, Object> choice(String description, String... values) {
    Map<String, Object> schema = described("string", description);
    schema.put("enum", new ArrayList<>(List.of(values)));
    return schema;
  }

  public static Map<String, Object> array(String description, Map<String, Object> items) {
    Map<String, Object> schema = described("array", description);
    schema.put("items", items);
    return schema;
  }

  /** The same schema, which also accepts JSON null. Use it for members that are sent as null. */
  public static Map<String, Object> nullable(Map<String, Object> schema) {
    Map<String, Object> changed = new LinkedHashMap<>(schema);
    Object type = changed.get("type");
    if (!(type instanceof String name)) {
      throw new IllegalArgumentException("Only a schema with one type can be made nullable");
    }
    changed.put("type", List.of(name, "null"));
    if (changed.get("enum") instanceof List<?> values) {
      List<Object> withNull = new ArrayList<>(values);
      withNull.add(null);
      changed.put("enum", withNull);
    }
    return changed;
  }

  private static Map<String, Object> described(String type, String description) {
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", type);
    if (description != null) {
      schema.put("description", description);
    }
    return schema;
  }
}
