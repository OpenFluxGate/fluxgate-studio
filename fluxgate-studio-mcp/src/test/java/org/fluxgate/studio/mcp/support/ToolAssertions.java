package org.fluxgate.studio.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * Checks that every test of a tool needs. A success must carry the payload twice, as structured
 * content and as the same JSON in one text block, and must follow the output schema that the list
 * of tools declares. An error must carry one text block with the error object and no structured
 * content.
 */
public final class ToolAssertions {

  private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

  private ToolAssertions() {}

  /** The definition of a tool as the list of tools shows it to the caller with this token. */
  public static JsonNode definition(McpTestClient client, String bearer, String tool) {
    for (JsonNode definition : client.listTools(bearer).result().path("tools")) {
      if (tool.equals(definition.path("name").asString())) {
        return definition;
      }
    }
    throw new AssertionError("The list of tools has no tool " + tool);
  }

  /**
   * Asserts a successful result and returns its payload. The text block must hold exactly the JSON
   * of the structured content, and the payload must follow the declared output schema.
   */
  public static JsonNode assertSuccess(
      McpTestClient client, String bearer, String tool, Reply reply) {
    assertThat(reply.status())
        .as("HTTP status, with the answer headers %s", reply.headers().map())
        .isEqualTo(200);
    assertThat(reply.error().isMissingNode()).as("no protocol error").isTrue();
    assertThat(reply.toolError()).as("no tool error, text %s", reply.text()).isFalse();
    JsonNode content = reply.result().path("content");
    assertThat(content).as("one content block").hasSize(1);
    assertThat(content.path(0).path("type").asString()).isEqualTo("text");
    JsonNode structured = reply.structured();
    assertThat(structured.isObject()).as("structured content is an object").isTrue();
    assertThat(reply.text()).as("the text block is the same JSON").isEqualTo(structured.toString());
    assertConforms(definition(client, bearer, tool).path("outputSchema"), structured);
    return structured;
  }

  /** Asserts that a value follows a schema, with the validator that the MCP library uses. */
  public static void assertConforms(JsonNode schema, JsonNode value) {
    assertThat(schema.isObject()).as("an output schema is declared").isTrue();
    Map<String, Object> schemaMap = McpTestClient.JSON.convertValue(schema, MAP);
    ValidationResponse check = McpJsonDefaults.getSchemaValidator().validate(schemaMap, value);
    assertThat(check.valid()).as("output schema, %s", check.errorMessage()).isTrue();
  }

  /**
   * Asserts a tool error with the given code and returns the error object. An error has exactly one
   * text block, no structured content, and only the members that belong to its code.
   */
  public static JsonNode assertToolError(Reply reply, String code) {
    assertThat(reply.status())
        .as("HTTP status, with the answer headers %s", reply.headers().map())
        .isEqualTo(200);
    assertThat(reply.error().isMissingNode()).as("no protocol error").isTrue();
    assertThat(reply.toolError()).as("tool error").isTrue();
    assertThat(reply.result().has("structuredContent")).as("no structured content").isFalse();
    JsonNode content = reply.result().path("content");
    assertThat(content).as("one content block").hasSize(1);
    assertThat(content.path(0).path("type").asString()).isEqualTo("text");
    JsonNode root = McpTestClient.JSON.readTree(reply.text());
    assertThat(root.propertyNames()).containsExactly("error");
    JsonNode error = root.path("error");
    assertThat(error.path("code").asString())
        .as("code, message %s", error.path("message"))
        .isEqualTo(code);
    assertThat(error.path("message").asString()).isNotBlank();
    List<String> allowed =
        switch (code) {
          case "invalid_argument" -> List.of("code", "message", "argument");
          case "rate_limited" -> List.of("code", "message", "retryAfterSeconds");
          default -> List.of("code", "message");
        };
    assertThat(allowed).containsAll(error.propertyNames());
    return error;
  }

  /** Asserts that an answer gives away nothing from inside the server or from an upstream body. */
  public static void assertNoLeak(Reply reply, String... forbidden) {
    String everything = reply.body() + reply.headers().map();
    assertThat(everything)
        .doesNotContain(
            "Exception",
            "java.",
            "org.fluxgate",
            "org.springframework",
            "tools.jackson",
            "\\tat ",
            "stackTrace",
            StubAdminApi.BODY_MARKER,
            TestToolsConfiguration.FAILURE_MARKER);
    if (forbidden.length > 0) {
      assertThat(everything).doesNotContain(forbidden);
    }
  }
}
