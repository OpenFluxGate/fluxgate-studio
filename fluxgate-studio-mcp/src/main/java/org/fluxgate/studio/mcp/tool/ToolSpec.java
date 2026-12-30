package org.fluxgate.studio.mcp.tool;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Everything a client sees of one tool plus the function that does the work. A spec knows nothing
 * about a protocol revision, so the same spec is served to current and to older clients. Every bean
 * of this type in the application becomes a tool. All tools are read only, which the servers state
 * with the same two annotations for every spec.
 */
public record ToolSpec(
    String name,
    String title,
    String description,
    List<ArgumentSpec> arguments,
    Map<String, Object> outputSchema,
    String mainList,
    String tooLargeHint,
    Body body) {

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{2,63}");

  /** The work of one tool. It returns the payload with its origin or throws a tool failure. */
  @FunctionalInterface
  public interface Body {
    ToolResult run(ToolCall call);
  }

  public ToolSpec {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("A tool name is lower case with digits and underscores");
    }
    if (title == null || title.isBlank() || description == null || description.isBlank()) {
      throw new IllegalArgumentException("Tool " + name + " needs a title and a description");
    }
    if (body == null) {
      throw new IllegalArgumentException("Tool " + name + " needs a body");
    }
    arguments = List.copyOf(arguments == null ? List.of() : arguments);
    requireComplete(name, arguments);
    if (outputSchema == null
        || !"object".equals(outputSchema.get("type"))
        || !(outputSchema.get("properties") instanceof Map<?, ?> properties)
        || !properties.containsKey("meta")) {
      throw new IllegalArgumentException(
          "The output schema of tool " + name + " must be an object with the member meta");
    }
    if (mainList != null
        && !(properties.get(mainList) instanceof Map<?, ?> list
            && "array".equals(list.get("type")))) {
      throw new IllegalArgumentException(
          "The main list of tool " + name + " must be an array member of its output schema");
    }
  }

  private static void requireComplete(String tool, List<ArgumentSpec> arguments) {
    Set<String> names = new HashSet<>();
    for (ArgumentSpec argument : arguments) {
      if (!names.add(argument.name())) {
        throw new IllegalArgumentException("Tool " + tool + " declares an argument twice");
      }
      if (argument.description() == null || argument.description().isBlank()) {
        throw new IllegalArgumentException("Every argument of tool " + tool + " needs a text");
      }
      boolean alwaysThere = argument.isRequired() || argument.defaultValue() != null;
      boolean primitive =
          argument.kind() == ArgumentSpec.Kind.INTEGER
              || argument.kind() == ArgumentSpec.Kind.BOOLEAN;
      if (primitive && !alwaysThere) {
        throw new IllegalArgumentException(
            "An integer or boolean argument of tool " + tool + " needs a default or is required");
      }
      requireComplete(tool, argument.members());
    }
  }

  /** The schema for the arguments, derived from the declarations. Nothing else is accepted. */
  public Map<String, Object> inputSchema() {
    return objectSchema(arguments);
  }

  /** The schema of an object whose members are declared like the arguments of a tool. */
  static Map<String, Object> objectSchema(List<ArgumentSpec> arguments) {
    Map<String, Object> properties = new LinkedHashMap<>();
    List<String> required = new ArrayList<>();
    for (ArgumentSpec argument : arguments) {
      properties.put(argument.name(), argument.schema());
      if (argument.isRequired()) {
        required.add(argument.name());
      }
    }
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", "object");
    schema.put("properties", properties);
    if (!required.isEmpty()) {
      schema.put("required", required);
    }
    schema.put("additionalProperties", false);
    return schema;
  }

  /**
   * The output schema as clients see it, in which every object may have more members than it names.
   * Clients keep the list of tools for a while. With the closed schema they would refuse a result
   * that has a member of a later version of this server.
   */
  public Map<String, Object> publishedOutputSchema() {
    return Schemas.open(outputSchema);
  }

  /**
   * The schema a server hands to its protocol library for the call itself. It accepts any object,
   * because the runner checks the arguments and answers a violation in the error shape of this
   * server. The strict schema is the one that clients see in the list of tools.
   */
  public static Map<String, Object> openInputSchema() {
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", "object");
    return schema;
  }

  public static Builder builder(String name) {
    return new Builder(name);
  }

  /** Collects the parts of a spec. */
  public static final class Builder {

    private final String name;
    private String title;
    private String description;
    private final List<ArgumentSpec> arguments = new ArrayList<>();
    private Map<String, Object> outputSchema;
    private String mainList;
    private String tooLargeHint;
    private Body body;

    private Builder(String name) {
      this.name = name;
    }

    /** A short human readable name of the tool. */
    public Builder title(String value) {
      this.title = value;
      return this;
    }

    /** Static text for the model. Never put text here that an operator or a service wrote. */
    public Builder description(String value) {
      this.description = value;
      return this;
    }

    public Builder argument(ArgumentSpec argument) {
      this.arguments.add(argument);
      return this;
    }

    /** The schema of the payload, built with the helpers of the class Schemas. */
    public Builder outputSchema(Map<String, Object> schema) {
      this.outputSchema = schema;
      return this;
    }

    /**
     * Names the array member of the payload that may lose elements from its end when the result is
     * larger than the configured limit. A tool without one fails when its result is too large.
     */
    public Builder mainList(String member) {
      this.mainList = member;
      return this;
    }

    /**
     * What a caller can do when the result is too large and cannot be cut. It is added to the
     * sentence of the error. Leave it out when nothing helps.
     */
    public Builder tooLargeHint(String sentence) {
      this.tooLargeHint = sentence;
      return this;
    }

    public Builder body(Body value) {
      this.body = value;
      return this;
    }

    public ToolSpec build() {
      return new ToolSpec(
          name, title, description, arguments, outputSchema, mainList, tooLargeHint, body);
    }
  }
}
