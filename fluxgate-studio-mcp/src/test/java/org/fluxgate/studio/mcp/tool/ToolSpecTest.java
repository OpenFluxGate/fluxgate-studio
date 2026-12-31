package org.fluxgate.studio.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The declaration of a tool and the helpers for its output schema and its origin block. A mistake
 * in a declaration fails when the spec is built, which is when the application starts.
 */
class ToolSpecTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The value as a client reads it, so a number is the same whatever type it has in here. */
  private static JsonNode tree(Object value) {
    return JSON.readTree(JSON.writeValueAsString(value));
  }

  private static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(
            "items", Schemas.array("Some items.", Schemas.string(null)),
            "note", Schemas.string(null),
            "meta", ResultMeta.schema()),
        "items",
        "meta");
  }

  private static ToolSpec.Builder valid(String name) {
    return ToolSpec.builder(name)
        .title("Unit tool")
        .description("Does nothing.")
        .outputSchema(outputSchema())
        .body(call -> null);
  }

  private static void assertRefused(ToolSpec.Builder builder, String message) {
    assertThatThrownBy(builder::build)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(message);
  }

  @Test
  void aCompleteSpecKeepsWhatWasDeclared() {
    ToolSpec spec =
        valid("unit_tool")
            .argument(ArgumentSpec.string("ruleId", 128).required().description("The rule."))
            .argument(
                ArgumentSpec.integer("limit", 1, 50).defaultValue(10).description("How many."))
            .mainList("items")
            .build();

    assertThat(spec.name()).isEqualTo("unit_tool");
    assertThat(spec.title()).isEqualTo("Unit tool");
    assertThat(spec.description()).isEqualTo("Does nothing.");
    assertThat(spec.mainList()).isEqualTo("items");
    assertThat(spec.arguments()).extracting(ArgumentSpec::name).containsExactly("ruleId", "limit");
    assertThat(tree(spec.inputSchema()))
        .isEqualTo(
            JSON.readTree(
                "{\"type\":\"object\",\"properties\":{"
                    + "\"ruleId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
                    + "\"description\":\"The rule.\"},"
                    + "\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50,\"default\":10,"
                    + "\"description\":\"How many.\"}},"
                    + "\"required\":[\"ruleId\"],\"additionalProperties\":false}"));
    assertThatThrownBy(() -> spec.arguments().add(ArgumentSpec.bool("late")))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void aSpecWithoutArgumentsPublishesAClosedEmptyObject() {
    ToolSpec spec = valid("unit_tool").build();

    assertThat(spec.arguments()).isEmpty();
    assertThat(spec.mainList()).isNull();
    assertThat(tree(spec.inputSchema()))
        .isEqualTo(
            JSON.readTree(
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));
    assertThat(tree(ToolSpec.openInputSchema())).isEqualTo(JSON.readTree("{\"type\":\"object\"}"));
  }

  @Test
  void clientsSeeAnOutputSchemaThatAllowsMembersOfALaterVersion() {
    ToolSpec spec = valid("unit_tool").build();
    String withoutTheRule =
        tree(spec.outputSchema()).toString().replace(",\"additionalProperties\":false", "");

    assertThat(tree(spec.publishedOutputSchema())).isEqualTo(JSON.readTree(withoutTheRule));
    assertThat(tree(spec.outputSchema()).findValues("additionalProperties"))
        .as("the payload and its origin stay closed for the check of the server itself")
        .hasSize(2);
    assertThat(withoutTheRule).doesNotContain("additionalProperties").contains("\"meta\"");
  }

  @Test
  void aNameMustBeLowerCaseWithDigitsAndUnderscores() {
    for (String name : new String[] {"ab", "Unit_tool", "unit-tool", "1tool", "unit tool", ""}) {
      assertRefused(valid(name), "A tool name is lower case");
    }
    assertRefused(valid(null), "A tool name is lower case");
    assertRefused(valid("u".repeat(65)), "A tool name is lower case");
    assertThat(valid("u".repeat(64)).build().name()).hasSize(64);
  }

  @Test
  void titleDescriptionAndBodyAreRequired() {
    assertRefused(valid("unit_tool").title(null), "needs a title and a description");
    assertRefused(valid("unit_tool").title(" "), "needs a title and a description");
    assertRefused(valid("unit_tool").description(null), "needs a title and a description");
    assertRefused(valid("unit_tool").description(""), "needs a title and a description");
    assertRefused(valid("unit_tool").body(null), "needs a body");
  }

  @Test
  void theOutputSchemaMustBeAnObjectWithTheMemberMeta() {
    assertRefused(valid("unit_tool").outputSchema(null), "must be an object with the member meta");
    assertRefused(
        valid("unit_tool").outputSchema(Schemas.string(null)),
        "must be an object with the member meta");
    assertRefused(
        valid("unit_tool")
            .outputSchema(Schemas.object(Schemas.properties("items", Schemas.string(null)))),
        "must be an object with the member meta");
    assertRefused(
        valid("unit_tool").outputSchema(Map.of("type", "object")),
        "must be an object with the member meta");
  }

  @Test
  void theMainListMustBeAnArrayMemberOfTheOutputSchema() {
    assertRefused(valid("unit_tool").mainList("absent"), "must be an array member");
    assertRefused(valid("unit_tool").mainList("note"), "must be an array member");
    assertRefused(valid("unit_tool").mainList("meta"), "must be an array member");
    assertThat(valid("unit_tool").mainList("items").build().mainList()).isEqualTo("items");
  }

  @Test
  void everyArgumentNeedsATextAndAnUnusedNameAndPrimitivesNeedAValue() {
    assertRefused(valid("unit_tool").argument(ArgumentSpec.string("a", 5)), "needs a text");
    assertRefused(
        valid("unit_tool").argument(ArgumentSpec.string("a", 5).description(" ")), "needs a text");
    assertRefused(
        valid("unit_tool")
            .argument(ArgumentSpec.string("a", 5).description("One."))
            .argument(ArgumentSpec.bool("a").defaultValue(true).description("Two.")),
        "declares an argument twice");
    assertRefused(
        valid("unit_tool").argument(ArgumentSpec.integer("n", 1, 5).description("A number.")),
        "needs a default or is required");
    assertRefused(
        valid("unit_tool").argument(ArgumentSpec.bool("flag").description("A switch.")),
        "needs a default or is required");
    assertRefused(
        valid("unit_tool")
            .argument(
                ArgumentSpec.objects("list", 3, ArgumentSpec.string("a", 5))
                    .description("A list.")),
        "needs a text");
    assertRefused(
        valid("unit_tool")
            .argument(
                ArgumentSpec.objects(
                        "list", 3, ArgumentSpec.integer("n", 1, 5).description("A number."))
                    .description("A list.")),
        "needs a default or is required");
    assertThat(
            valid("unit_tool")
                .argument(ArgumentSpec.integer("n", 1, 5).required().description("A number."))
                .argument(ArgumentSpec.bool("flag").defaultValue(false).description("A switch."))
                .argument(ArgumentSpec.timestamp("from").description("A time."))
                .argument(ArgumentSpec.choice("window", "5m").description("A window."))
                .build()
                .arguments())
        .hasSize(4);
  }

  @Test
  void theSchemaHelpersBuildClosedObjectsAndNullableMembers() {
    assertThat(tree(outputSchema()).path("additionalProperties").asBoolean(true)).isFalse();
    assertThat(tree(Schemas.object(Schemas.properties())))
        .isEqualTo(
            JSON.readTree(
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));
    assertThat(
            tree(
                Schemas.object(
                    "A pair.", Schemas.properties("left", Schemas.string(null)), "left")))
        .isEqualTo(
            JSON.readTree(
                "{\"type\":\"object\",\"description\":\"A pair.\","
                    + "\"properties\":{\"left\":{\"type\":\"string\"}},"
                    + "\"required\":[\"left\"],\"additionalProperties\":false}"));
    assertThat(tree(Schemas.freeObject("Anything.")))
        .isEqualTo(JSON.readTree("{\"type\":\"object\",\"description\":\"Anything.\"}"));
    assertThat(tree(Schemas.integer(null))).isEqualTo(JSON.readTree("{\"type\":\"integer\"}"));
    assertThat(tree(Schemas.number("A rate.")))
        .isEqualTo(JSON.readTree("{\"type\":\"number\",\"description\":\"A rate.\"}"));
    assertThat(tree(Schemas.bool(null))).isEqualTo(JSON.readTree("{\"type\":\"boolean\"}"));
    assertThat(tree(Schemas.timestamp(null)))
        .isEqualTo(JSON.readTree("{\"type\":\"string\",\"format\":\"date-time\"}"));
    assertThat(tree(Schemas.choice(null, "a", "b")))
        .isEqualTo(JSON.readTree("{\"type\":\"string\",\"enum\":[\"a\",\"b\"]}"));
    assertThat(tree(Schemas.array(null, Schemas.integer(null))))
        .isEqualTo(JSON.readTree("{\"type\":\"array\",\"items\":{\"type\":\"integer\"}}"));

    assertThat(tree(Schemas.nullable(Schemas.timestamp("When."))))
        .isEqualTo(
            JSON.readTree(
                "{\"type\":[\"string\",\"null\"],\"description\":\"When.\","
                    + "\"format\":\"date-time\"}"));
    assertThat(tree(Schemas.nullable(Schemas.choice(null, "a", "b"))))
        .isEqualTo(JSON.readTree("{\"type\":[\"string\",\"null\"],\"enum\":[\"a\",\"b\",null]}"));
    Map<String, Object> original = Schemas.string(null);
    Schemas.nullable(original);
    assertThat(original.get("type")).as("the given schema is not changed").isEqualTo("string");

    assertThatThrownBy(() -> Schemas.nullable(Schemas.nullable(Schemas.string(null))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Schemas.properties("only a name"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theOriginBlockNamesSourceTimeAndWhatWasLeftOut() {
    Instant fetched = Instant.parse("2026-12-25T07:20:47.629123Z");
    ResultMeta plain = ResultMeta.of("GET /api/me", fetched);

    assertThat(plain.toNode())
        .isEqualTo(
            JSON.readTree(
                "{\"source\":\"GET /api/me\",\"fetchedAt\":\"2026-12-25T07:20:47.629Z\","
                    + "\"truncated\":false}"));
    assertThat(plain.withTruncated(true).toNode().path("truncated").asBoolean()).isTrue();
    assertThat(plain.toNode().propertyNames()).containsExactly("source", "fetchedAt", "truncated");

    Instant from = Instant.parse("2026-12-25T06:20:00Z");
    Instant to = Instant.parse("2026-12-25T07:20:00Z");
    assertThat(plain.withRange(from, to, "1h").withTruncated(true).toNode())
        .isEqualTo(
            JSON.readTree(
                "{\"source\":\"GET /api/me\",\"fetchedAt\":\"2026-12-25T07:20:47.629Z\","
                    + "\"truncated\":true,\"range\":{\"from\":\"2026-12-25T06:20:00.000Z\","
                    + "\"to\":\"2026-12-25T07:20:00.000Z\",\"window\":\"1h\"}}"));
    assertThat(plain.withRange(from, to, null).toNode().path("range").propertyNames())
        .containsExactly("from", "to");

    assertThatThrownBy(() -> ResultMeta.of(" ", fetched))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ResultMeta.of(null, fetched))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ResultMeta.of("GET /api/me", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theSchemasOfTheOriginBlockMatchWhatIsWritten() {
    assertThat(tree(ResultMeta.schema()).path("required"))
        .isEqualTo(JSON.readTree("[\"source\",\"fetchedAt\",\"truncated\"]"));
    assertThat(tree(ResultMeta.schema()).path("properties").propertyNames())
        .containsExactly("source", "fetchedAt", "truncated");
    assertThat(tree(ResultMeta.schema()).path("additionalProperties").asBoolean(true)).isFalse();

    ObjectNode withRange = JSON.valueToTree(ResultMeta.schemaWithRange("The range that was used."));
    assertThat(withRange.path("properties").path("range").path("description").asString())
        .isEqualTo("The range that was used.");
    assertThat(withRange.path("required"))
        .isEqualTo(JSON.readTree("[\"source\",\"fetchedAt\",\"truncated\",\"range\"]"));
    assertThat(withRange.path("properties").path("range").path("required"))
        .isEqualTo(JSON.readTree("[\"from\",\"to\"]"));
    assertThat(withRange.path("properties").path("range").path("properties").propertyNames())
        .containsExactly("from", "to", "window");
  }

  @Test
  void aToolResultNeedsItsPayloadAndItsOrigin() {
    ResultMeta meta = ResultMeta.of("GET /api/me", Instant.parse("2026-12-25T07:20:47Z"));
    ObjectNode payload = JSON.createObjectNode();

    ToolResult result = new ToolResult(payload, meta, 200);
    ToolResult changed = result.withMeta(origin -> origin.withTruncated(true));

    assertThat(changed.payload()).isSameAs(payload);
    assertThat(changed.upstreamStatus()).isEqualTo(200);
    assertThat(changed.meta().truncated()).isTrue();
    assertThat(result.meta().truncated()).isFalse();
    assertThatThrownBy(() -> new ToolResult(null, meta, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ToolResult(payload, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(List.of(ToolErrorCode.values()))
        .extracting(ToolErrorCode::wireName)
        .containsExactlyInAnyOrder(
            "invalid_argument",
            "access_denied",
            "not_found",
            "not_published",
            "ambiguous_rule",
            "rate_limited",
            "backend_unavailable",
            "backend_error");
  }
}
